package dev.listeningtags.client;

import dev.listeningtags.PlayerStats.Recent;
import dev.listeningtags.StatsPackets;
import dev.listeningtags.StatsPackets.Entry;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;

/**
 * /showallmusic: everyone's listening stats on this server, as an expandable player list or a leaderboard, and the
 * songs this player walked past.
 */
public final class StatsScreen extends ModScreen {
    private static final int ROW = 20, LINE = 12, SONG = 14, GAP = 2, SCROLLBAR = 6;
    private static final int MUTED = 0xFF8A90A0, ONLINE = 0xFF55FF55, GOLD = 0xFFFFD700, SILVER = 0xFFC0C0C0, BRONZE = 0xFFCD7F32;
    private static final int WALKED_ROW = 28, COPY_WIDTH = 50;
    private static final long COPIED_MS = 1500, GLIDE_MS = 300;
    private static final int[] RANGE_DAYS = {7, 30, 182, 365, 0};
    private static final String[] RANGE_NAMES = {"1 week", "1 month", "6 months", "1 year", "All time"};
    private static final String[] SORT_NAMES = {"Listening time", "Different songs", "Top artist"};
    /** The server drops requests past its rate limit, so ask again if nothing came back. */
    private static final long RETRY_MS = 2000;
    /** Automatic reloads wait at least this long after the last one, so a busy server can't flood requests. */
    private static final long AUTO_REFRESH_GAP_MS = 2000;
    /** Offline players' skins, looked up once per game session. */
    private static final Map<UUID, PlayerSkin> FACES = new ConcurrentHashMap<>();
    private static final Set<UUID> FACE_LOOKUPS = ConcurrentHashMap.newKeySet();

    private boolean leaderboard, walked;
    private List<WalkedPast.Song> walkedSongs = List.of(); // taken when the tab opens, so rows don't move under the mouse
    private final List<Button> copyButtons = new ArrayList<>();
    private Button copied;
    private long copiedAt;
    private boolean keyUsed;
    private int range, sort;
    /** Leaderboard rows on their way to a new place. */
    private final Map<UUID, Glide> glides = new HashMap<>();
    private List<Entry> players; // null while loading
    private final Map<UUID, List<Recent>> histories = new HashMap<>();
    private UUID expanded;
    private long summaryAskedAt, historyAskedAt, refreshedAt;
    private boolean refreshWanted;
    private double scroll;
    private boolean dragging;
    private Button refreshButton;
    private int left, rowRight, panelRight, listTop, listBottom;

    public StatsScreen() {
        super("Show All Music", null);
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(420, width - 24);
        left = (width - panelWidth) / 2;
        panelRight = left + panelWidth;
        rowRight = panelRight - SCROLLBAR;
        int half = (panelWidth - 6) / 2;
        // Three tabs and room for the refresh button, also on the tab without one so they don't jump around.
        int tab = (panelWidth - 20 - 3 * 4) / 3;
        // The selected tab is the disabled one, like vanilla's tabbed screens.
        button("Players", b -> showTab(false, null), left, 22, tab).active = leaderboard || walked;
        button("Leaderboard", b -> showTab(true, null), left + tab + 4, 22, tab).active = !leaderboard;
        button("Walked past", b -> showWalked(), left + 2 * (tab + 4), 22, tab).active = !walked;
        listBottom = height - 8;
        copyButtons.clear();
        copied = null;
        if (walked) {
            listTop = 46;
            listBottom -= (listBottom - listTop + GAP) % (WALKED_ROW + GAP); // whole rows, so every one has its button
            for (WalkedPast.Song song : walkedSongs) {
                Button copy = Button.builder(Component.literal("Copy"), b -> copy(b, song))
                        .bounds(rowRight - 4 - COPY_WIDTH, listTop, COPY_WIDTH, 20).build();
                // Drawn by drawWalked, between the row backgrounds and the edges of the list.
                copyButtons.add(addWidget(copy));
            }
            clampScroll();
            placeCopyButtons();
            return;
        }
        refreshButton = button("", b -> refresh(), panelRight - 20, 22, 20);
        refreshButton.setTooltip(Tooltip.create(Component.literal("Refresh")));
        button("Range: " + RANGE_NAMES[range], b -> {
            range = (range + 1) % RANGE_DAYS.length;
            players = null;
            summaryAskedAt = 0;
            rebuildWidgets();
        }, left, 46, half);
        if (leaderboard) button("Sort: " + SORT_NAMES[sort], b -> {
            sort = (sort + 1) % SORT_NAMES.length;
            scroll = 0;
            rebuildWidgets();
        }, left + half + 6, 46, half);
        listTop = 72;
        clampScroll();
    }

    private void showWalked() {
        glides.clear();
        walked = true;
        leaderboard = false;
        expanded = null;
        scroll = 0;
        walkedSongs = WalkedPast.get().songs();
        rebuildWidgets();
    }

    private void copy(Button button, WalkedPast.Song song) {
        minecraft.keyboardHandler.setClipboard(song.artist() + " - " + song.title());
        if (copied != null) copied.setMessage(Component.literal("Copy"));
        copied = button;
        copiedAt = System.currentTimeMillis();
        button.setMessage(Component.literal("Copied!"));
    }

    /** Buttons of rows outside the list are hidden, so they can't be clicked through the tabs above it. */
    private void placeCopyButtons() {
        for (int i = 0; i < copyButtons.size(); i++) {
            Button copy = copyButtons.get(i);
            int y = listTop + i * (WALKED_ROW + GAP) - (int) scroll + (WALKED_ROW - 20) / 2;
            copy.setY(y);
            boolean inside = y >= listTop && y + 20 <= listBottom;
            //#if MC >= 26.4
            copy.setVisible(inside);
            //#else
            copy.visible = inside;
            //#endif
        }
    }

    @Override
    protected boolean onKey(int key) {
        // Hidden widgets can't take focus, so show them all while the key moves it; render then scrolls to the focused one.
        for (Button copy : copyButtons) {
            //#if MC >= 26.4
            copy.setVisible(true);
            //#else
            copy.visible = true;
            //#endif
        }
        keyUsed = true;
        return false;
    }

    private boolean available() {
        var connection = minecraft.getConnection();
        return connection != null && ClientMod.serverHasChannel.test(StatsPackets.Request.TYPE);
    }

    @Override
    public void tick() {
        if (walked || !available()) return;
        long now = System.currentTimeMillis();
        if (players == null && now - summaryAskedAt > RETRY_MS) {
            summaryAskedAt = now;
            ClientMod.sendToServer.accept(StatsPackets.Request.summary(RANGE_DAYS[range]));
        }
        if (refreshWanted && now - refreshedAt >= AUTO_REFRESH_GAP_MS) {
            refreshWanted = false;
            refresh();
        }
        if (expanded != null && !histories.containsKey(expanded) && now - historyAskedAt > RETRY_MS) {
            historyAskedAt = now;
            ClientMod.sendToServer.accept(StatsPackets.Request.history(expanded));
        }
    }

    /** Asks again for the list and the open player's songs. The current list stays up until the answer arrives. */
    private void refresh() {
        if (!available()) return;
        long now = System.currentTimeMillis();
        refreshedAt = summaryAskedAt = now;
        ClientMod.sendToServer.accept(StatsPackets.Request.summary(RANGE_DAYS[range]));
        // Keep showing the open player's songs until the new list arrives; other cached lists are reloaded when opened.
        histories.keySet().removeIf(id -> !id.equals(expanded));
        if (expanded != null) {
            historyAskedAt = now;
            ClientMod.sendToServer.accept(StatsPackets.Request.history(expanded));
        }
    }

    /** Someone's songs or plays changed on the server. */
    void onStatsChanged() {
        refreshWanted = true;
    }

    void onSummary(StatsPackets.Summary summary) {
        if (summary.days() != RANGE_DAYS[range]) return; // an answer for a range we already left
        players = summary.players();
        clampScroll();
    }

    void onHistory(StatsPackets.History history) {
        histories.put(history.player(), history.songs());
        clampScroll();
    }

    private void showTab(boolean leaderboardTab, UUID expand) {
        glides.clear(); // opening a tab doesn't glide
        walked = false;
        leaderboard = leaderboardTab;
        expanded = expand;
        historyAskedAt = 0;
        scroll = 0;
        rebuildWidgets();
        if (expand != null) {
            List<Entry> rows = rows();
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).player().equals(expand)) scroll = tops(rows)[i];
            clampScroll();
        }
    }

    // --- Layout -------------------------------------------------------------------------------------------------

    private List<Entry> rows() {
        return order(players, leaderboard, sort);
    }

    /** Players tab: online first, then most listening. Leaderboard: by the chosen sort, listening time breaking ties. */
    public static List<Entry> order(List<Entry> players, boolean leaderboard, int sort) {
        Comparator<Entry> order = leaderboard
                ? Comparator.<Entry>comparingLong(entry -> value(entry, sort)).thenComparingLong(Entry::listenedMs)
                : Comparator.comparing(Entry::online).thenComparingLong(Entry::listenedMs);
        return players.stream().sorted(order.reversed()).toList();
    }

    private static long value(Entry entry, int sort) {
        return switch (sort) {
            case 1 -> entry.songs();
            case 2 -> entry.topArtistPlays();
            default -> entry.listenedMs();
        };
    }

    /** Where a row is drawn while it glides to a new place. */
    public static final class Glide {
        private int from, to;
        private long since;

        public Glide(int top) {
            from = to = top;
        }

        public int at(int top, long now) {
            if (top != to) {
                from = at(to, now);
                to = top;
                since = now;
            }
            return Math.round(to + (from - to) * (1 - CardPainter.ease((now - since) / (double) GLIDE_MS)));
        }
    }

    private int rowHeight(Entry entry) {
        if (leaderboard || !entry.player().equals(expanded)) return ROW;
        List<Recent> songs = histories.get(entry.player());
        return ROW + 4 + 2 * LINE + (songs == null || songs.isEmpty() ? LINE : songs.size() * SONG) + 4;
    }

    /** Top of each row inside the list, with the total content height as the last element. */
    private int[] tops(List<Entry> rows) {
        int[] tops = new int[rows.size() + 1];
        for (int i = 0; i < rows.size(); i++) tops[i + 1] = tops[i] + rowHeight(rows.get(i)) + GAP;
        return tops;
    }

    private int maxScroll() {
        if (walked) return Math.max(0, walkedSongs.size() * (WALKED_ROW + GAP) - GAP - (listBottom - listTop));
        if (players == null) return 0;
        int[] tops = tops(rows());
        return Math.max(0, tops[tops.length - 1] - (listBottom - listTop));
    }

    private void clampScroll() {
        scroll = Math.clamp(scroll, 0, maxScroll());
    }

    // --- Drawing ------------------------------------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        //#if MC >= 26.4
        int mouseX = graphics.mouseX(), mouseY = graphics.mouseY();
        float partialTick = 0; // 26.4 doesn't pass it any more, and nothing there takes it
        //#endif
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 8, TITLE_COLOR);
        if (walked) {
            drawWalked(graphics, mouseX, mouseY, partialTick);
            return;
        }
        drawRefreshIcon(graphics);
        String message = !available() ? "This server isn't recording stats."
                : players == null ? "Loading…"
                : players.isEmpty() ? "No one has listened here in this range yet." : null;
        if (message != null) {
            graphics.drawCenteredString(font, message, width / 2, listTop + 16, LABEL_COLOR);
            return;
        }

        List<Entry> rows = rows();
        int[] tops = tops(rows);
        UUID self = minecraft.player == null ? null : minecraft.player.getUUID();
        boolean inList = mouseY >= listTop && mouseY < listBottom;
        graphics.enableScissor(left, listTop, panelRight, listBottom);
        long now = System.currentTimeMillis();
        boolean glide = leaderboard && ClientMod.moves();
        // Forgets rows that left the list, so they just appear if they come back.
        glides.keySet().retainAll(glide ? rows.stream().map(Entry::player).toList() : List.of());
        for (int i = 0; i < rows.size(); i++) {
            int y = listTop + tops[i] - (int) scroll;
            // The mouse goes by the row's final place.
            boolean hover = inList && mouseX >= left && mouseX < rowRight && mouseY >= y && mouseY < y + ROW;
            if (glide) {
                int top = tops[i];
                y += glides.computeIfAbsent(rows.get(i).player(), id -> new Glide(top)).at(top, now) - top;
            }
            if (y + rowHeight(rows.get(i)) < listTop || y > listBottom) continue;
            drawRow(graphics, rows.get(i), i, y, hover, rows.get(i).player().equals(self));
        }
        graphics.disableScissor();
        drawScrollbar(graphics, tops[tops.length - 1]);
    }

    private void drawScrollbar(GuiGraphics graphics, int content) {
        int view = listBottom - listTop;
        if (content > view) {
            int thumb = Math.max(16, view * view / content);
            int thumbY = listTop + (int) ((view - thumb) * scroll / (content - view));
            graphics.fill(rowRight + 2, listTop, panelRight, listBottom, 0x40000000);
            graphics.fill(rowRight + 2, thumbY, panelRight, thumbY + thumb, dragging ? 0xFFDDDDDD : 0xFFA0A0A0);
        }
    }

    private void drawWalked(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (walkedSongs.isEmpty()) {
            String[] lines = {"Nothing yet.", "When you see a card above another player,", "the song shows up here."};
            for (int i = 0; i < lines.length; i++) graphics.drawCenteredString(font, lines[i], width / 2, listTop + 16 + i * LINE, LABEL_COLOR);
            return;
        }
        if (keyUsed) {
            keyUsed = false;
            int focused = copyButtons.indexOf(getFocused());
            if (focused >= 0) {
                int top = focused * (WALKED_ROW + GAP);
                scroll = Math.clamp(scroll, top + WALKED_ROW - (listBottom - listTop), top);
                clampScroll();
            }
        }
        long now = System.currentTimeMillis();
        if (copied != null && now - copiedAt > COPIED_MS) {
            copied.setMessage(Component.literal("Copy"));
            copied = null;
        }
        placeCopyButtons();
        graphics.enableScissor(left, listTop, panelRight, listBottom);
        for (int i = 0; i < walkedSongs.size(); i++) {
            int y = listTop + i * (WALKED_ROW + GAP) - (int) scroll;
            if (y + WALKED_ROW < listTop || y > listBottom) continue;
            WalkedPast.Song song = walkedSongs.get(i);
            graphics.fill(left, y, rowRight, y + WALKED_ROW, 0x80000000);
            CardAssets.Art art = CardAssets.shown(song.artwork(), song.title(), song.artist());
            if (art.texture != null) {
                ClientCompat.blitArt(graphics, art.texture, left + 4, y + 3, 22);
            } else {
                graphics.fill(left + 4, y + 3, left + 26, y + 25, 0xFF2A2E38);
            }
            int x = left + 32, space = rowRight - 4 - COPY_WIDTH - 6 - x;
            graphics.drawString(font, clip(song.title() + " — " + song.artist(), space), x, y + 5, TITLE_COLOR);
            graphics.drawString(font, clip(song.name() + " · " + ago(now - song.seen()), space), x, y + 16, MUTED);
            //#if MC >= 26.4
            copyButtons.get(i).extractRenderState(graphics);
            //#elseif MC >= 26.1
            copyButtons.get(i).extractRenderState(graphics, mouseX, mouseY, partialTick);
            //#else
            copyButtons.get(i).render(graphics, mouseX, mouseY, partialTick);
            //#endif
        }
        graphics.disableScissor();
        drawScrollbar(graphics, walkedSongs.size() * (WALKED_ROW + GAP) - GAP);
    }

    private void drawRow(GuiGraphics graphics, Entry entry, int index, int y, boolean hover, boolean self) {
        graphics.fill(left, y, rowRight, y + ROW, hover ? 0xA0303644 : 0x80000000);
        if (self) graphics.fill(left, y, rowRight, y + ROW, 0x18FFFFFF);
        int textY = y + 6, x = left + 4;

        if (leaderboard) {
            int color = index == 0 ? GOLD : index == 1 ? SILVER : index == 2 ? BRONZE : LABEL_COLOR;
            graphics.drawString(font, String.valueOf(index + 1), x, textY, color);
            x += 18;
        }
        PlayerFaceRenderer.draw(graphics, skin(entry.player()), x, y + 2, 16);
        x += 20;

        String value = leaderboard ? leaderboardValue(entry) : duration(entry.listenedMs());
        int valueRight = rowRight - (leaderboard ? 4 : 16);
        graphics.drawString(font, value, valueRight - font.width(value), textY, LABEL_COLOR);
        if (!leaderboard) graphics.drawString(font, entry.player().equals(expanded) ? "▾" : "▸", rowRight - 11, textY, LABEL_COLOR);

        String online = !leaderboard && entry.online() ? "● online" : "";
        int nameSpace = valueRight - font.width(value) - 8 - x - (online.isEmpty() ? 0 : font.width(online) + 8);
        String name = clip(entry.name(), nameSpace);
        graphics.drawString(font, name, x, textY, TITLE_COLOR);
        if (!online.isEmpty()) graphics.drawString(font, online, x + font.width(name) + 8, textY, ONLINE);

        if (!leaderboard && entry.player().equals(expanded)) drawDetails(graphics, entry, y + ROW);
    }

    private void drawDetails(GuiGraphics graphics, Entry entry, int y) {
        int bottom = y + rowHeight(entry) - ROW;
        graphics.fill(left, y, rowRight, bottom, 0x60000000);
        int x = left + 8, width = rowRight - 4 - x;
        y += 4;
        graphics.drawString(font, clip(duration(entry.listenedMs()) + " listened · " + count(entry.plays(), "play") + " · " + count(entry.songs(), "song"), width), x, y, LABEL_COLOR);
        y += LINE;
        String top = entry.topArtist().isEmpty() ? "Most played: nobody yet" : "Most played: " + entry.topArtist() + " (" + count(entry.topArtistPlays(), "play") + ")";
        graphics.drawString(font, clip(top, width), x, y, MUTED);
        y += LINE;

        List<Recent> songs = histories.get(entry.player());
        if (songs == null || songs.isEmpty()) {
            graphics.drawString(font, songs == null ? "Loading…" : "No songs yet.", x, y, MUTED);
            return;
        }
        long now = System.currentTimeMillis();
        for (Recent song : songs) {
            CardAssets.Art art = CardAssets.shown(song.artwork(), song.title(), song.artist());
            if (art.texture != null) {
                ClientCompat.blitArt(graphics, art.texture, x, y, 12);
            } else {
                graphics.fill(x, y, x + 12, y + 12, 0xFF2A2E38);
            }
            String when = ago(now - song.started());
            int whenX = rowRight - 4 - font.width(when);
            graphics.drawString(font, when, whenX, y + 2, MUTED);
            graphics.drawString(font, clip(song.title() + " — " + song.artist(), whenX - 8 - (x + 16)), x + 16, y + 2, LABEL_COLOR);
            y += SONG;
        }
    }

    private String leaderboardValue(Entry entry) {
        return switch (sort) {
            case 1 -> count(entry.songs(), "song");
            case 2 -> entry.topArtist().isEmpty() ? "—" : entry.topArtist() + " · " + count(entry.topArtistPlays(), "play");
            default -> duration(entry.listenedMs());
        };
    }

    private String clip(String text, int maxWidth) {
        if (font.width(text) <= maxWidth) return text;
        return font.plainSubstrByWidth(text, Math.max(0, maxWidth - font.width("…"))) + "…";
    }

    /** Online players use the tab list skin; offline ones are looked up once, with the default skin meanwhile. */
    private PlayerSkin skin(UUID id) {
        PlayerInfo info = minecraft.getConnection() == null ? null : minecraft.getConnection().getPlayerInfo(id);
        if (info != null) return info.getSkin();
        PlayerSkin known = FACES.get(id);
        if (known != null) return known;
        if (FACE_LOOKUPS.add(id)) {
            //#if MC >= 1.21.9
            var sessions = minecraft.services().sessionService();
            //#else
            var sessions = minecraft.getMinecraftSessionService();
            //#endif
            var skins = minecraft.getSkinManager();
            // A failed lookup (offline-mode server, Mojang down) just keeps the default skin for this session.
            CompletableFuture.supplyAsync(() -> sessions.fetchProfile(id, false), Util.backgroundExecutor())
                    //#if MC >= 1.21.9
                    .thenCompose(result -> result == null ? CompletableFuture.completedFuture(null) : skins.get(result.profile()))
                    //#else
                    .thenCompose(result -> result == null ? CompletableFuture.completedFuture(null) : skins.getOrLoad(result.profile()))
                    //#endif
                    //#if MC >= 1.21.4
                    .thenAccept(skin -> { if (skin != null) skin.ifPresent(found -> FACES.put(id, found)); });
                    //#else
                    .thenAccept(skin -> { if (skin != null) FACES.put(id, skin); });
                    //#endif
        }
        return DefaultPlayerSkin.get(id);
    }

    /** "1 play", "2 plays". */
    public static String count(int n, String word) {
        return n + " " + word + (n == 1 ? "" : "s");
    }

    // A circular arrow drawn in GUI pixels, the same pixel size as button text (the ↻ glyph only exists in a tiny fallback font).
    private static final String[] REFRESH_ICON = {
            "..###.#",
            ".#...##",
            "#...###",
            "#......",
            "#.....#",
            ".#...#.",
            "..###..",
    };

    private void drawRefreshIcon(GuiGraphics graphics) {
        int x = refreshButton.getX() + (refreshButton.getWidth() - REFRESH_ICON[0].length()) / 2;
        int y = refreshButton.getY() + (refreshButton.getHeight() - REFRESH_ICON.length) / 2;
        // Shadow first, one pixel down-right like button text, then the icon on top.
        for (int shadow = 1; shadow >= 0; shadow--) {
            int color = shadow == 1 ? 0xFF3F3F3F : 0xFFFFFFFF;
            for (int row = 0; row < REFRESH_ICON.length; row++) {
                for (int col = 0; col < REFRESH_ICON[row].length(); col++) {
                    int px = x + col + shadow, py = y + row + shadow;
                    if (REFRESH_ICON[row].charAt(col) == '#') graphics.fill(px, py, px + 1, py + 1, color);
                }
            }
        }
    }

    /** "12h 05m", or "48m" under an hour. */
    public static String duration(long ms) {
        long minutes = Math.max(0, ms) / 60_000;
        return minutes >= 60 ? minutes / 60 + "h " + String.format("%02dm", minutes % 60) : minutes + "m";
    }

    public static String ago(long ms) {
        long minutes = ms / 60_000, hours = minutes / 60;
        if (minutes < 1) return "just now";
        if (minutes < 60) return minutes + " min ago";
        return hours < 24 ? hours + " h ago" : hours / 24 + " d ago";
    }

    // --- Input --------------------------------------------------------------------------------------------------

    @Override
    protected boolean onMouseClick(double mouseX, double mouseY, int button) {
        if (button != 0 || mouseY < listTop || mouseY >= listBottom || !walked && (players == null || !available())) return false;
        if (mouseX >= rowRight + 2 && mouseX < panelRight && maxScroll() > 0) {
            dragging = true;
            dragTo(mouseY);
            return true;
        }
        if (walked || mouseX < left || mouseX >= rowRight) return false;
        List<Entry> rows = rows();
        int[] tops = tops(rows);
        for (int i = 0; i < rows.size(); i++) {
            int y = listTop + tops[i] - (int) scroll;
            if (mouseY < y || mouseY >= y + ROW) continue;
            UUID id = rows.get(i).player();
            minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1));
            if (leaderboard) {
                showTab(false, id);
            } else {
                expanded = id.equals(expanded) ? null : id;
                historyAskedAt = 0;
                clampScroll();
            }
            return true;
        }
        return false;
    }

    @Override
    protected boolean onMouseDrag(double mouseX, double mouseY, int button) {
        if (!dragging) return false;
        dragTo(mouseY);
        return true;
    }

    @Override
    protected void onMouseRelease() {
        dragging = false;
    }

    private void dragTo(double mouseY) {
        scroll = (mouseY - listTop) / (listBottom - listTop) * maxScroll();
        clampScroll();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll -= scrollY * (walked ? WALKED_ROW + GAP : ROW);
        clampScroll();
        return true;
    }
}
