package dev.listeningtags.client;

import dev.listeningtags.ListeningTags;
import dev.listeningtags.ListeningTags.RepeatPacket;
import dev.listeningtags.ListeningTags.SongPacket;
import dev.listeningtags.MusicApi;
import dev.listeningtags.Track;
import dev.listeningtags.WebScrobbler;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Parrot;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Client side: polls the music service, shares the result with the server,
 * and draws cards above players plus the first-person popup.
 */
public final class ClientMod {
    /** Network hooks, set by the loader entry point. */
    public static Consumer<CustomPacketPayload> sendToServer = packet -> {};
    public static Predicate<CustomPacketPayload.Type<?>> serverHasChannel = type -> false;

    private static final long MAX_BACKOFF_MS = 120_000;
    /** How near a parrot has to be to dance, the same as to a jukebox. */
    private static final double DANCE_DISTANCE = 3.46;

    public static Settings settings = Settings.load();
    public static String status = "Add your profile link to start sharing.";

    /** Album art downloads. A small bounded queue so a crowded server can't pile up requests. */
    public static final ExecutorService WORKER = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), daemonThreads("ListeningTags-art"));
    private static final ExecutorService POLLER = Executors.newSingleThreadExecutor(daemonThreads("ListeningTags-poll"));
    // Both keys are unbound by default to keep big modpacks free of key conflicts; players can bind them in Controls.
    public static final KeyMapping OPEN_SETTINGS = ClientCompat.unboundKey("key.listeningtags.settings");
    public static final KeyMapping OPEN_STATS = ClientCompat.unboundKey("key.listeningtags.stats");

    /** Card state for every player we know about, including ourselves. */
    private static final Map<UUID, CardTransition> TRACKS = new HashMap<>();

    // Polling state. All of it is only touched on the client thread.
    private static long nextPoll;
    /** Bumped whenever settings change or we disconnect, so stale poll results are ignored. */
    private static long generation;
    private static boolean pollInFlight;
    private static int failures;
    /** Polls in a row that found nothing playing while our card still showed a song. */
    private static int emptyPolls;
    /** The last Last.fm or ListenBrainz song we saw playing and since when, to bridge failed lookups and Last.fm dropping it early. */
    private static Track heldSong = Track.EMPTY;
    private static long heldSongSeenAt;
    private static boolean openRequested, openStatsRequested;
    private static volatile boolean left;

    // First-person popup state.
    private static long popupStartedAt = -1;
    private static boolean popupCrossfade;

    // Test hook for tools/test.py: -Dshowmymusic.testWorld=true makes a superflat creative world from the title screen.
    private static final boolean TEST_WORLD = Boolean.getBoolean("showmymusic.testWorld");

    // "You and Ada are both listening to…": said once per player and song or artist, until leaving the world.
    private static final Set<String> announced = new HashSet<>();
    private static long announcedAt;
    private static int announcedLevel;

    private record VisibleCard(CardTransition state, Matrix4f pose, Vec3 center, CardPainter.Look look, Player player) {}

    /** Called once by the loader entry point, which also registers the keys, commands and events. */
    public static void init() {
        ListeningTags.clientReceiver = ClientMod::onSongPacket;
        ListeningTags.clientRepeat = ClientMod::onRepeatPacket;
        ListeningTags.clientStatsSummary = packet -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onSummary(packet); };
        ListeningTags.clientStatsHistory = packet -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onHistory(packet); };
        ListeningTags.clientStatsChanged = () -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onStatsChanged(); };
        WebScrobbler.onChange = () -> Minecraft.getInstance().execute(() -> nextPoll = 0);
        openWebScrobbler(); // already at startup, so a song started on the main menu isn't missed
    }

    private static boolean wantsWebScrobbler() {
        return settings.enabled && Track.WEB_SCROBBLER.equals(settings.service);
    }

    private static void openWebScrobbler() {
        if (!wantsWebScrobbler()) return;
        try {
            WebScrobbler.listen();
        } catch (IOException ignored) {
            // The next poll tries again and shows why.
        }
    }

    public static net.minecraft.client.gui.screens.Screen settingsScreen(net.minecraft.client.gui.screens.Screen parent) {
        return new ConfigScreen(parent);
    }

    private static ThreadFactory daemonThreads(String name) {
        return task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static CardTransition cardFor(UUID player) {
        return TRACKS.computeIfAbsent(player, id -> new CardTransition());
    }

    /** Another player's song, relayed by the server. Our own card is driven locally instead. */
    private static void onSongPacket(SongPacket packet) {
        var self = Minecraft.getInstance().player;
        if (self != null && self.getUUID().equals(packet.player())) return;
        cardFor(packet.player()).update(packet.track().sanitized(), System.currentTimeMillis());
    }

    /** How often someone has played their song in a row. Comes after that song, for our own card too. */
    private static void onRepeatPacket(RepeatPacket packet) {
        CardTransition state = TRACKS.get(packet.player());
        if (state != null) state.repeat(packet.song(), packet.plays(), System.currentTimeMillis());
    }

    // /showmymusic and /showallmusic. Opening a screen straight from a command gets overridden when chat closes,
    // so these only set a flag and the screen opens on the next tick.
    public static int requestSettings() {
        openRequested = true;
        return 1;
    }

    public static int requestStats() {
        openStatsRequested = true;
        return 1;
    }

    /** Decorative motion follows the game's View Bobbing setting. */
    static boolean moves() {
        return Minecraft.getInstance().options.bobView().get();
    }

    public static void onJoin() {
        cleanUpIfLeft(); // a quick server switch can join before the next tick
        nextPoll = 0;
    }

    public static void onLeave() {
        // Fabric reports a disconnect on the network thread, and a task queued from there can be dropped by the very
        // disconnect (Minecraft.disconnect drops all tasks). So only save here, and leave the cleanup to the next tick.
        WalkedPast.saveIfUsed();
        left = true;
    }

    private static void cleanUpIfLeft() {
        if (left) {
            left = false;
            cleanUp();
        }
    }

    /** Forgets everything about the world we left. On the render thread, since it frees textures. */
    private static void cleanUp() {
        generation++;
        emptyPolls = 0;
        heldSong = Track.EMPTY;
        nextPoll = 0;
        failures = 0;
        clearPopup();
        TRACKS.clear();
        announced.clear();
        announcedAt = 0;
        CardAssets.clear();
    }

    /** True when the server has the mod installed and will relay our song to other players. */
    public static boolean relayAvailable() {
        return Minecraft.getInstance().getConnection() != null && serverHasChannel.test(SongPacket.TYPE);
    }

    /** Called after settings are saved: drops the current card and polls again shortly. */
    public static void changed() {
        generation++;
        emptyPolls = 0;
        heldSong = Track.EMPTY;
        nextPoll = System.currentTimeMillis() + 1100;
        failures = 0;
        publish(Track.EMPTY);
        openWebScrobbler();
        status = !settings.enabled ? "Sharing is off."
                : !settings.ready() ? "Add your profile link to start sharing."
                : wantsWebScrobbler() ? "Waiting for Web Scrobbler…" : "Checking your profile…";
    }

    /** Saves a settings change right away. Returns false if the file couldn't be written. */
    static boolean update(Consumer<Settings> change) {
        Settings next = new Settings(settings);
        change.accept(next);
        try {
            next.save();
        } catch (IOException e) {
            return false;
        }
        settings = next;
        return true;
    }

    /** Our own card while a song is playing, or null. */
    static CardTransition ownCard() {
        var player = Minecraft.getInstance().player;
        CardTransition state = player == null ? null : TRACKS.get(player.getUUID());
        return state != null && state.current.active() ? state : null;
    }

    /** The card whose song to show next to a name in the player list, or null. */
    static CardTransition listCard(UUID player) {
        var self = Minecraft.getInstance().player;
        boolean own = self != null && self.getUUID().equals(player);
        CardTransition state = TRACKS.get(player);
        return state != null && state.current.active() && (own ? settings.showOwn : settings.showOthers) ? state : null;
    }

    /** A card is being drawn: if it's another player's, remember the song for the "Walked past" tab. */
    private static void walkedPast(VisibleCard card, long now) {
        Player player = card.player();
        Track track = card.state().current;
        if (player == Minecraft.getInstance().player || !track.active()) return;
        WalkedPast.get().add(player.getUUID(), player.getScoreboardName(), track, now);
    }

    /** Updates our own card and sends the song to the server. */
    private static void publish(Track track) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        UUID self = mc.player.getUUID();
        long now = System.currentTimeMillis();
        CardTransition state = cardFor(self);

        if (!track.active()) {
            clearPopup();
        } else if (settings.showOwn && mc.options.getCameraType().isFirstPerson() && !CardTransition.sameSong(state.current, track)) {
            // If the popup is already showing, crossfade to the new song instead of sliding in again.
            popupCrossfade = state.current.active() && popupSlide(now) > 0f;
            popupStartedAt = popupCrossfade ? now - CardPainter.POPUP_SLIDE_MS : now;
        }
        state.update(track, now);

        if (relayAvailable()) {
            // Send the card's track rather than the raw sample: it keeps the cover if this update left it out, and our
            // running clock, since services often repeat the same timestamp.
            sendToServer.accept(new SongPacket(self, state.current.withProgress(state.positionAt(now))));
        }
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        cleanUpIfLeft();
        if (!mc.options.getCameraType().isFirstPerson() || !settings.showOwn) clearPopup();
        if (openRequested) {
            openRequested = false;
            mc.setScreen(new ConfigScreen(null));
        }
        if (openStatsRequested) {
            openStatsRequested = false;
            mc.setScreen(new StatsScreen());
        }
        while (OPEN_SETTINGS.consumeClick()) mc.setScreen(new ConfigScreen(mc.screen));
        while (OPEN_STATS.consumeClick()) mc.setScreen(new StatsScreen());

        long now = System.currentTimeMillis();
        if (TEST_WORLD) createTestWorld(mc);
        // Checked every tick, since a lookup that was already running can reopen the port after a settings change.
        if (!wantsWebScrobbler()) WebScrobbler.close();
        for (CardTransition state : TRACKS.values()) {
            if (state.current.active() && now - state.received > ListeningTags.STALE_AFTER_MS) state.update(Track.EMPTY, now);
        }
        TRACKS.values().removeIf(state -> !state.visible(now));

        // Also poll from the settings screens so the status updates on the main menu.
        boolean wanted = mc.player != null || ModScreen.isOpen(mc.screen);
        if (wanted && settings.enabled && settings.ready() && !pollInFlight && now >= nextPoll) {
            startPoll(mc);
        }
        dance(mc);
    }

    /** Parrots next to a player with music on dance, as by a jukebox. The game stops them again on their next tick. */
    private static void dance(Minecraft mc) {
        if (mc.level == null || mc.player == null) return;
        for (Player player : mc.level.players()) {
            CardTransition state = TRACKS.get(player.getUUID());
            if (state == null || !state.current.active() || !showsCard(player, mc)) continue;
            for (Parrot parrot : mc.level.getEntitiesOfClass(Parrot.class, player.getBoundingBox().inflate(DANCE_DISTANCE))) {
                // A parrot that is already dancing keeps what it dances to, such as a real jukebox.
                if (!parrot.isPartyParrot() && parrot.distanceToSqr(player) <= DANCE_DISTANCE * DANCE_DISTANCE) {
                    parrot.setRecordPlayingNearby(player.blockPosition(), true);
                }
            }
        }
    }

    private static boolean testWorldRequested;

    private static void createTestWorld(Minecraft mc) {
        if (mc.player == null) {
            // Make a fresh superflat world from the title screen, then press its Create button.
            if (mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen && !testWorldRequested) {
                testWorldRequested = true;
                var title = mc.screen;
                //#if MC >= 1.21.9
                net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(mc, () -> mc.setScreen(title));
                //#else
                net.minecraft.client.gui.screens.worldselection.CreateWorldScreen.openFresh(mc, title);
                //#endif
            } else if (mc.screen instanceof net.minecraft.client.gui.screens.worldselection.CreateWorldScreen screen) {
                // Superflat creative: open sky, no trees in the way of the camera, and slimes can't kill the test player.
                var ui = screen.getUiState();
                ui.setGameMode(net.minecraft.client.gui.screens.worldselection.WorldCreationUiState.SelectedGameMode.CREATIVE);
                for (var type : ui.getNormalPresetList()) {
                    if (type.preset().is(net.minecraft.world.level.levelgen.presets.WorldPresets.FLAT)) ui.setWorldType(type);
                }
                for (var child : screen.children()) {
                    if (child instanceof net.minecraft.client.gui.components.Button button
                            && button.getMessage().getString().equals("Create New World")) ClientCompat.press(button);
                }
            }
        }
    }

    private static void startPoll(Minecraft mc) {
        pollInFlight = true;
        long token = generation;
        String service = settings.service, profile = settings.profile;

        POLLER.execute(() -> {
            try {
                Track track = MusicApi.fetch(service, profile);
                mc.execute(() -> onPollSuccess(token, service, track));
            } catch (Exception e) {
                String message = e instanceof IOException ? e.getMessage() : "Could not read the service response";
                long retryAfter = e instanceof MusicApi.ServiceException serviceError ? serviceError.retryAfterMillis : 0;
                mc.execute(() -> onPollFailure(token, message, retryAfter));
            }
        });
    }

    /** Clears the in-flight flag and reports whether this result is still wanted. */
    private static boolean finishPoll(long token) {
        pollInFlight = false;
        return token == generation;
    }

    private static void onPollSuccess(long token, String service, Track track) {
        if (!finishPoll(token)) return;
        failures = 0;
        long now = System.currentTimeMillis();
        nextPoll = now + MusicApi.pollInterval(service);
        // Last.fm stops reporting "now playing" partway through long songs when the music app doesn't send their length,
        // so keep a Last.fm song we've seen until its length has passed. A different song still replaces it at once.
        if (track.active()) {
            heldSongSeenAt = MusicApi.lastfmPlayStart(heldSong, heldSongSeenAt, track, now);
            // Only Last.fm and ListenBrainz songs are held through gaps; the others say when the music stops.
            heldSong = Track.STATS_FM.equals(track.service()) || Track.WEB_SCROBBLER.equals(track.service()) ? Track.EMPTY : track;
        } else if (MusicApi.stillPlaying(heldSong, heldSongSeenAt, now)) {
            track = heldSong;
        }
        // Services report nothing playing for a moment between songs. Clearing the card then would fade it out and the
        // next song back in from nothing, so wait for a second empty answer and let a song change crossfade instead.
        if (track.active()) emptyPolls = 0;
        else if (ownCard() != null && ++emptyPolls < 2) return;
        status = track.active()
                ? "Playing: " + track.title() + " — " + track.artist()
                : Track.WEB_SCROBBLER.equals(service) ? "Nothing playing yet. Start a song, or pause and play it again."
                : "Nothing playing right now. If you are listening, check your profile's privacy settings.";
        publish(track);
    }

    private static void onPollFailure(long token, String message, long retryAfter) {
        if (!finishPoll(token)) return;
        // Back off 20s, 40s, 80s, then 2 minutes, unless the service asked us to wait longer.
        failures = Math.min(failures + 1, 5);
        long backoff = Math.min(MAX_BACKOFF_MS, 10_000L << failures);
        long now = System.currentTimeMillis();
        CardTransition own = ownCard();
        boolean keep = own != null && MusicApi.keepThroughFailure(failures, heldSong, heldSongSeenAt, now);
        // While a song is kept, try again before it goes stale.
        if (keep) backoff = Math.min(backoff, ListeningTags.STALE_AFTER_MS - 5_000);
        nextPoll = now + Math.max(retryAfter, backoff);
        status = message + ". Trying again soon.";
        // Re-send the kept song, or our card and everyone's copy of it count as stopped after 45 s without an update.
        publish(keep ? own.current : Track.EMPTY);
    }

    private static void clearPopup() {
        popupStartedAt = -1;
        popupCrossfade = false;
    }

    private static float popupSlide(long now) {
        if (popupStartedAt < 0) return settings.alwaysShowPopup ? 1f : 0f;
        return CardPainter.popupSlide(now - popupStartedAt, settings.alwaysShowPopup);
    }

    /** In first person you can't see your own overhead card, so show it as a popup on the left of the screen. */
    public static void renderHud(GuiGraphics graphics) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || ModScreen.isOpen(mc.screen)
                || !settings.showOwn || !mc.options.getCameraType().isFirstPerson()) return;
        CardTransition state = TRACKS.get(mc.player.getUUID());
        if (state == null || !state.current.active()) return;
        long now = System.currentTimeMillis();
        float slide = popupSlide(now);
        if (slide == 0) return;

        drawPopup(graphics, state, now, slide, popupCrossfade, settings.popupY, settings.popupSize);
    }

    /** Draws the popup on the left edge. Shared by the HUD and the popup position screen. */
    static void drawPopup(GuiGraphics graphics, CardTransition state, long now, float slide, boolean crossfade, float position, int size) {
        float cardWidth = CardPainter.popupWidth(graphics.guiWidth(), size);
        float scale = cardWidth / CardPainter.WIDTH;
        float x = -cardWidth * (1 - slide);
        float y = CardPainter.popupTop(graphics.guiHeight(), CardPainter.HEIGHT * scale, position);
        MusicCardRenderer.drawPopup(graphics, state, x, y, scale, now, crossfade);
    }

    /**
     * Where to draw a player's card this frame, or null if it shouldn't show. Works from the player's
     * position rather than their name tag, so cards still show when the player's model isn't drawn
     * (too far away, culled by Sodium/EntityCulling, or out past vanilla terrain with Voxy).
     */
    private static VisibleCard placeCard(Player player, Minecraft mc, Vec3 camera, float partialTick, long now) {
        if (!showsCard(player, mc)) return null;
        boolean self = player == mc.player;
        if (self && mc.options.getCameraType().isFirstPerson()) return null;
        int distance = settings.cardDistance;
        if (!self && distance > 0 && player.getPosition(partialTick).distanceToSqr(camera) > (double) distance * distance) return null;

        CardTransition state = TRACKS.get(player.getUUID());
        if (state == null || !state.visible(now)) return null;

        Vec3 feet = player.getPosition(partialTick).subtract(camera);
        float height = state.smoothHeight(player.getBbHeight() + 0.85f, now);
        CardPainter.Look look = CardPainter.look(feet.add(0, height, 0).length());
        float scale = 0.004f * look.scale();
        Matrix4f pose = new Matrix4f()
                .translate((float) feet.x, (float) feet.y + height, (float) feet.z)
                .rotate(ClientCompat.cameraOrientation(mc))
                .scale(scale, -scale, scale);
        Vector3f center = pose.transformPosition(new Vector3f(0, -CardPainter.HEIGHT / 2f, 0));
        return new VisibleCard(state, pose, new Vec3(center.x, center.y, center.z), look, player);
    }

    /** Whether anything may show that this player is listening, so a hidden player is never given away. */
    private static boolean showsCard(Player player, Minecraft mc) {
        if (player.isInvisible() || player.isSpectator()) return false;
        return player == mc.player ? settings.showOwn : settings.showOthers && !hiddenByTeam(player, mc.player);
    }

    /** Follows the scoreboard team's name tag visibility rule. */
    private static boolean hiddenByTeam(Player player, Player viewer) {
        Team team = player.getTeam();
        if (team == null) return false;
        boolean allied = team.isAlliedTo(viewer.getTeam());
        return switch (team.getNameTagVisibility()) {
            case NEVER -> true;
            case HIDE_FOR_OTHER_TEAMS -> !allied;
            case HIDE_FOR_OWN_TEAM -> allied;
            case ALWAYS -> false;
        };
    }

    /**
     * Draws everyone's cards after the world, working out the camera itself. Used where the loader's render event
     * doesn't hand over a model-view matrix: it's the inverse of the camera rotation, as Minecraft builds it.
     */
    public static void renderWorld() {
        Minecraft mc = Minecraft.getInstance();
        net.minecraft.client.Camera camera = mc.gameRenderer.getMainCamera();
        Matrix4f modelView = new Matrix4f().rotation(camera.rotation().conjugate(new org.joml.Quaternionf()));
        //#if MC >= 1.21.2
        float partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        //#else
        float partialTick = mc.getTimer().getGameTimeDeltaPartialTick(true);
        //#endif
        renderWorld(ClientCompat.cameraPosition(camera), ClientCompat.cameraEntity(camera), partialTick, modelView);
    }

    /**
     * Draws everyone's cards after the world. Called by the loader entry point with the camera position,
     * the camera's entity (for the line-of-sight check) and the frame's model-view matrix.
     */
    public static void renderWorld(Vec3 camera, Entity cameraEntity, float partialTick, Matrix4f modelViewMatrix) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null || mc.player == null || mc.options.hideGui) return;

        // Every player the server has sent us, which is as far as the server's view distance reaches.
        long now = System.currentTimeMillis();
        List<VisibleCard> visibleCards = new ArrayList<>();
        for (Player player : level.players()) {
            VisibleCard card = placeCard(player, mc, camera, partialTick, now);
            if (card == null) continue;
            // Cards ignore depth so they draw over player models. Check terrain separately so walls still hide them.
            // shortcut: only loaded chunks block the view, so terrain drawn only by Voxy LODs never hides a card; fine while the server only sends players in loaded chunks.
            var sightline = new ClipContext(camera, camera.add(card.center()), ClipContext.Block.VISUAL,
                    ClipContext.Fluid.NONE, cameraEntity);
            if (level.clip(sightline).getType() == HitResult.Type.MISS) visibleCards.add(card);
        }
        matchSongs(visibleCards, mc, now);
        if (visibleCards.isEmpty()) return;

        // Draw far cards first so nearer ones end up on top, and the one being looked at over all of them.
        visibleCards.sort(Comparator.comparingDouble((VisibleCard card) -> card.center().lengthSqr()));
        VisibleCard lookedAt = unstack(visibleCards, mc, now);
        MusicCardRenderer.beginWorld(modelViewMatrix);
        try {
            for (int i = visibleCards.size() - 1; i >= 0; i--) {
                VisibleCard card = visibleCards.get(i);
                if (card != lookedAt) draw(card, mc, partialTick, now);
                walkedPast(card, now); // the looked-at card too, which is drawn after the loop
            }
            if (lookedAt != null) draw(lookedAt, mc, partialTick, now);
        } finally {
            MusicCardRenderer.endWorld();
        }
    }

    /** Sways the card as it's drawn; unstacking and the sight check have used its still place. */
    private static void draw(VisibleCard card, Minecraft mc, float partialTick, long now) {
        CardSway sway = card.state().sway;
        Vec3 position = card.player().getPosition(partialTick);
        sway.follow(card.player(), position.x, position.y, position.z, now, settings.cardWeight);
        sway.apply(card.pose(), ClientCompat.cameraOrientation(mc), 0.004f * card.look().scale(), settings.cardWeight);
        MusicCardRenderer.draw(card.state(), card.pose(), card.look(), now);
    }

    /**
     * Lifts cards that would cover a nearer one straight up, as seen from the camera.
     * Takes the cards nearest first and returns the one in the middle of the view, if any.
     */
    private static VisibleCard unstack(List<VisibleCard> cards, Minecraft mc, long now) {
        var toCamera = ClientCompat.cameraOrientation(mc).conjugate(new org.joml.Quaternionf());
        List<VisibleCard> ahead = new ArrayList<>(cards.size());
        List<float[]> rects = new ArrayList<>(cards.size());
        for (VisibleCard card : cards) {
            // The bottom middle of the card in camera space, where x is right, y is up and -z is ahead.
            Vector3f anchor = toCamera.transform(card.pose().getTranslation(new Vector3f()));
            float depth = -anchor.z;
            if (depth < 0.1f) continue;
            float unit = 0.004f * card.look().scale() / depth;
            float x = anchor.x / depth, y = anchor.y / depth, half = card.look().width() / 2 * unit;
            ahead.add(card);
            rects.add(new float[] {x - half, y, x + half, y + CardPainter.HEIGHT * unit});
        }
        float[] lifts = CardPainter.stack(rects.toArray(float[][]::new));
        VisibleCard lookedAt = null;
        for (int i = 0; i < ahead.size(); i++) {
            float[] r = rects.get(i);
            float height = r[3] - r[1];
            float lift = ahead.get(i).state().smoothLift(lifts[i] / height, now);
            ahead.get(i).pose().translate(0, -lift * CardPainter.HEIGHT, 0);
            if (lookedAt == null && r[0] <= 0 && r[2] >= 0 && r[1] + lift * height <= 0 && r[3] + lift * height >= 0) lookedAt = ahead.get(i);
        }
        return lookedAt;
    }

    /**
     * Marks the cards of people on the same song or artist, and says so when that includes us. Only cards this client
     * can see take part, so this never gives away a hidden player.
     */
    private static void matchSongs(List<VisibleCard> visible, Minecraft mc, long now) {
        List<CardTransition> states = new ArrayList<>(visible.size() + 1);
        List<Player> players = new ArrayList<>(visible.size() + 1);
        CardTransition own = ownCard();
        if (own != null) {
            states.add(own); // also in first person
            players.add(mc.player);
        }
        for (VisibleCard card : visible) {
            if (card.player() != mc.player && card.state().current.active()) {
                states.add(card.state());
                players.add(card.player());
            }
        }
        Map<CardTransition, Integer> levels = new HashMap<>();
        for (int i = 0; i < states.size(); i++) {
            for (int j = i + 1; j < states.size(); j++) {
                int level = CardTransition.match(states.get(i).current, states.get(j).current);
                if (level == 0) continue;
                levels.merge(states.get(i), level, Math::max);
                levels.merge(states.get(j), level, Math::max);
            }
        }
        TRACKS.values().forEach(state -> state.matched(levels.getOrDefault(state, 0), now, moves()));
        if (own != null) announce(own.current, states, players, mc, now);
    }

    /** One line above the hotbar for a new shared song or artist. {@code states} starts with our own. */
    private static void announce(Track own, List<CardTransition> states, List<Player> players, Minecraft mc, long now) {
        int best = 0;
        String bestKey = null, name = "";
        for (int i = 1; i < states.size(); i++) {
            int level = CardTransition.match(own, states.get(i).current);
            if (level <= best) continue;
            String key = announceKey(players.get(i), own, level);
            if (announced.contains(key)) continue;
            best = level;
            bestKey = key;
            name = players.get(i).getName().getString();
        }
        // Let the last line be read before the next one, unless a shared song beats a shared artist.
        if (best == 0 || now - announcedAt < 3000 && best <= announcedLevel) return;
        announced.add(bestKey);
        // Moving on to other songs by that artist is nothing new.
        if (best == 2) for (int i = 1; i < states.size(); i++) {
            if (players.get(i).getName().getString().equals(name)) announced.add(announceKey(players.get(i), own, 1));
        }
        announcedAt = now;
        announcedLevel = best;
        String what = best == 2 ? own.title() : own.mainArtist();
        if (what.length() > 40) what = what.substring(0, 39).strip() + "\u2026";
        Component line = Component.literal("You and " + name + " are both listening to " + what);
        //#if MC >= 26.1
        mc.player.sendOverlayMessage(line);
        //#else
        mc.player.displayClientMessage(line, true);
        //#endif
    }

    private static String announceKey(Player other, Track own, int level) {
        String what = level == 2 ? own.title() + '\0' + own.mainArtist() : own.mainArtist();
        return other.getUUID() + " " + level + " " + what.toLowerCase(Locale.ROOT);
    }
}
