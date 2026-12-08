package dev.listeningtags.client;

import dev.listeningtags.ListeningTags;
import dev.listeningtags.ListeningTags.SongPacket;
import dev.listeningtags.MusicApi;
import dev.listeningtags.Track;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.Entity;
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
    /** The last Last.fm song we saw playing and when we first saw it, to bridge Last.fm dropping it early. */
    private static Track lastfmSong = Track.EMPTY;
    private static long lastfmSongSeenAt;
    private static boolean openRequested, openStatsRequested;

    // First-person popup state.
    private static long popupStartedAt = -1;
    private static boolean popupCrossfade;

    // Test hook for automated launch checks: -Dshowmymusic.debugSong=true plays a sample song without a music account
    // and switches to third person after 20 seconds in a world, so both the popup and the overhead card get drawn.
    private static final boolean DEBUG_SONG = Boolean.getBoolean("showmymusic.debugSong");
    private static long debugJoinedAt = -1;

    private record VisibleCard(CardTransition state, Matrix4f pose, Vec3 center) {}

    /** Called once by the loader entry point, which also registers the keys, commands and events. */
    public static void init() {
        ListeningTags.clientReceiver = ClientMod::onSongPacket;
        ListeningTags.clientStatsSummary = packet -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onSummary(packet); };
        ListeningTags.clientStatsHistory = packet -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onHistory(packet); };
        ListeningTags.clientStatsChanged = () -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onStatsChanged(); };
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

    public static void onJoin() {
        nextPoll = 0;
    }

    public static void onLeave() {
        // Fabric reports a disconnect on the network thread, but textures can only be freed on the render thread.
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread()) {
            mc.execute(ClientMod::onLeave);
            return;
        }
        generation++;
        emptyPolls = 0;
        lastfmSong = Track.EMPTY;
        nextPoll = 0;
        failures = 0;
        clearPopup();
        TRACKS.clear();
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
        lastfmSong = Track.EMPTY;
        nextPoll = System.currentTimeMillis() + 1100;
        failures = 0;
        publish(Track.EMPTY);
        status = !settings.enabled ? "Sharing is off."
                : settings.profile.isBlank() ? "Add your profile link to start sharing." : "Checking your profile…";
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
        if (DEBUG_SONG) debugTick(mc, now);
        for (CardTransition state : TRACKS.values()) {
            if (state.current.active() && now - state.received > ListeningTags.STALE_AFTER_MS) state.update(Track.EMPTY, now);
        }
        TRACKS.values().removeIf(state -> !state.visible(now));

        // Also poll from the settings screens so the status updates on the main menu.
        boolean wanted = mc.player != null || ModScreen.isOpen(mc.screen);
        if (wanted && settings.enabled && !settings.profile.isBlank() && !pollInFlight && now >= nextPoll) {
            startPoll(mc);
        }
    }

    private static boolean debugWorldRequested;

    private static void debugTick(Minecraft mc, long now) {
        if (mc.player == null) {
            debugJoinedAt = -1;
            // Make a fresh superflat world from the title screen, then press its Create button.
            if (mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen && !debugWorldRequested) {
                debugWorldRequested = true;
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
            return;
        }
        if (debugJoinedAt < 0) debugJoinedAt = now;
        // Re-send like a real poll would, or the card counts as stopped after 45 seconds.
        if (now >= nextPoll) {
            nextPoll = now + 5_000;
            // Two songs taking turns every 20 seconds, so song changes and their crossfade get drawn too.
            boolean second = (now - debugJoinedAt) / 20_000 % 2 == 1;
            // Each song is 20 s long and plays to the end, so it should show up as a play in /showallmusic.
            publish(new Track(second ? "Second Debug Song" : "Debug Song With A Long Title That Scrolls", "Show My Music", "", Track.STATS_FM,
                    (now - debugJoinedAt) % 20_000, 20_000));
        }
        if (now - debugJoinedAt > 30_000 && mc.options.getCameraType().isFirstPerson()) {
            mc.options.setCameraType(net.minecraft.client.CameraType.THIRD_PERSON_FRONT);
        }
    }

    private static void startPoll(Minecraft mc) {
        if (MusicApi.needsApiKey(settings.service) && settings.lastfmApiKey.isBlank()) {
            status = "Last.fm needs an API key. Add it on the Music Account tab.";
            return;
        }
        pollInFlight = true;
        long token = generation;
        String service = settings.service, profile = settings.profile, key = settings.lastfmApiKey;

        POLLER.execute(() -> {
            try {
                Track track = MusicApi.fetch(service, profile, key);
                mc.execute(() -> onPollSuccess(token, service, track));
            } catch (Exception e) {
                String message = e instanceof IOException ? e.getMessage() : "Could not read the service response.";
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
            lastfmSongSeenAt = MusicApi.lastfmPlayStart(lastfmSong, lastfmSongSeenAt, track, now);
            lastfmSong = Track.LAST_FM.equals(track.service()) ? track : Track.EMPTY;
        } else if (MusicApi.stillPlaying(lastfmSong, lastfmSongSeenAt, now)) {
            track = lastfmSong;
        }
        // Services report nothing playing for a moment between songs. Clearing the card then would fade it out and the
        // next song back in from nothing, so wait for a second empty answer and let a song change crossfade instead.
        if (track.active()) emptyPolls = 0;
        else if (ownCard() != null && ++emptyPolls < 2) return;
        status = track.active()
                ? "Playing: " + track.title() + " — " + track.artist()
                : "Nothing playing right now. If you are listening, check your profile's privacy settings.";
        publish(track);
    }

    private static void onPollFailure(long token, String message, long retryAfter) {
        if (!finishPoll(token)) return;
        // Back off 20s, 40s, 80s, then 2 minutes, unless the service asked us to wait longer.
        failures = Math.min(failures + 1, 5);
        long backoff = Math.min(MAX_BACKOFF_MS, 10_000L << failures);
        long now = System.currentTimeMillis();
        nextPoll = now + Math.max(retryAfter, backoff);
        status = message + ". Trying again soon.";
        // One failed lookup doesn't mean the music stopped, so keep the card through a couple of them, or for as long
        // as a Last.fm song would still be playing.
        if (ownCard() != null && (failures < 3 || MusicApi.stillPlaying(lastfmSong, lastfmSongSeenAt, now))) return;
        publish(Track.EMPTY);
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
        if (player.isInvisible() || player.isSpectator()) return null;
        boolean self = player == mc.player;
        if (self && (!settings.showOwn || mc.options.getCameraType().isFirstPerson())) return null;
        if (!self && (!settings.showOthers || hiddenByTeam(player, mc.player))) return null;
        int distance = settings.cardDistance;
        if (!self && distance > 0 && player.getPosition(partialTick).distanceToSqr(camera) > (double) distance * distance) return null;

        CardTransition state = TRACKS.get(player.getUUID());
        if (state == null || !state.visible(now)) return null;

        Vec3 feet = player.getPosition(partialTick).subtract(camera);
        float height = state.smoothHeight(player.getBbHeight() + 0.85f, now);
        Matrix4f pose = new Matrix4f()
                .translate((float) feet.x, (float) feet.y + height, (float) feet.z)
                .rotate(ClientCompat.cameraOrientation(mc))
                .scale(0.004f, -0.004f, 0.004f);
        Vector3f center = pose.transformPosition(new Vector3f(0, -CardPainter.HEIGHT / 2f, 0));
        return new VisibleCard(state, pose, new Vec3(center.x, center.y, center.z));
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
            if (card != null) visibleCards.add(card);
        }
        if (visibleCards.isEmpty()) return;

        // Draw far cards first so nearer ones end up on top.
        visibleCards.sort(Comparator.comparingDouble((VisibleCard card) -> card.center().lengthSqr()).reversed());
        MusicCardRenderer.beginWorld(modelViewMatrix);
        try {
            for (VisibleCard card : visibleCards) {
                // Cards ignore depth so they draw over player models. Check terrain separately so walls still hide them.
                // shortcut: only loaded chunks block the view, so terrain drawn only by Voxy LODs never hides a card; fine while the server only sends players in loaded chunks.
                var sightline = new ClipContext(camera, camera.add(card.center()), ClipContext.Block.VISUAL,
                        ClipContext.Fluid.NONE, cameraEntity);
                if (level.clip(sightline).getType() == HitResult.Type.MISS) {
                    MusicCardRenderer.draw(card.state(), card.pose(), now);
                }
            }
        } finally {
            MusicCardRenderer.endWorld();
        }
    }
}
