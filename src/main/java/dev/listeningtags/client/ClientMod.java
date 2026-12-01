package dev.listeningtags.client;

import static net.minecraft.commands.Commands.literal;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.brigadier.Command;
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
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

/**
 * Client side: polls the music service, shares the result with the server,
 * and draws cards above players plus the first-person popup.
 */
@Mod(value = ListeningTags.ID, dist = Dist.CLIENT)
public final class ClientMod {
    private static final long MAX_BACKOFF_MS = 120_000;

    public static Settings settings = Settings.load();
    public static String status = "Add your profile link to start sharing.";

    /** Album art downloads. A small bounded queue so a crowded server can't pile up requests. */
    public static final ExecutorService WORKER = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), daemonThreads("ListeningTags-art"));
    private static final ExecutorService POLLER = Executors.newSingleThreadExecutor(daemonThreads("ListeningTags-poll"));
    private static final KeyMapping OPEN_SETTINGS = new KeyMapping("key.listeningtags.settings",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.listeningtags");
    // Both keys are unbound by default to keep big modpacks free of key conflicts; players can bind them in Controls.
    private static final KeyMapping OPEN_STATS = new KeyMapping("key.listeningtags.stats",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.listeningtags");

    /** Card state for every player we know about, including ourselves. */
    private static final Map<UUID, CardTransition> TRACKS = new HashMap<>();

    // Polling state. All of it is only touched on the client thread.
    private static long nextPoll;
    /** Bumped whenever settings change or we disconnect, so stale poll results are ignored. */
    private static long generation;
    private static boolean pollInFlight;
    private static int failures;
    private static boolean openRequested, openStatsRequested;

    // First-person popup state.
    private static long popupStartedAt = -1;
    private static boolean popupCrossfade;

    private record VisibleCard(CardTransition state, Matrix4f pose, Vec3 center) {}

    public ClientMod(IEventBus bus, ModContainer container) {
        bus.addListener((RegisterKeyMappingsEvent event) -> {
            event.register(OPEN_SETTINGS);
            event.register(OPEN_STATS);
        });
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new ConfigScreen(parent));
        ListeningTags.clientReceiver = ClientMod::onSongPacket;
        ListeningTags.clientStatsSummary = packet -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onSummary(packet); };
        ListeningTags.clientStatsHistory = packet -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onHistory(packet); };
        ListeningTags.clientStatsChanged = () -> { if (Minecraft.getInstance().screen instanceof StatsScreen screen) screen.onStatsChanged(); };

        NeoForge.EVENT_BUS.addListener(this::onTick);
        NeoForge.EVENT_BUS.addListener(this::renderCards);
        NeoForge.EVENT_BUS.addListener(this::renderPopup);
        NeoForge.EVENT_BUS.addListener(this::onLogin);
        NeoForge.EVENT_BUS.addListener(this::onLogout);
        NeoForge.EVENT_BUS.addListener(this::registerCommands);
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

    private void registerCommands(RegisterClientCommandsEvent event) {
        Command<CommandSourceStack> openSettings = context -> {
            // Opening a screen straight from a command gets overridden when chat closes, so wait for the next tick.
            openRequested = true;
            return 1;
        };
        event.getDispatcher().register(literal("showmymusic").executes(openSettings));
        event.getDispatcher().register(literal("listeningtags").executes(openSettings));
        event.getDispatcher().register(literal("showallmusic").executes(context -> {
            openStatsRequested = true;
            return 1;
        }));
    }

    private void onLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        nextPoll = 0;
    }

    private void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        generation++;
        nextPoll = 0;
        failures = 0;
        clearPopup();
        TRACKS.clear();
        CardAssets.clear();
    }

    /** True when the server has the mod installed and will relay our song to other players. */
    public static boolean relayAvailable() {
        var connection = Minecraft.getInstance().getConnection();
        return connection != null && connection.hasChannel(SongPacket.TYPE);
    }

    /** Called after settings are saved: drops the current card and polls again shortly. */
    public static void changed() {
        generation++;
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
            // Send our running clock rather than the raw sample, since services often repeat the same timestamp.
            PacketDistributor.sendToServer(new SongPacket(self, track.withProgress(state.positionAt(now))));
        }
    }

    private void onTick(ClientTickEvent.Post event) {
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
        nextPoll = System.currentTimeMillis() + MusicApi.pollInterval(service);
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
        nextPoll = System.currentTimeMillis() + Math.max(retryAfter, backoff);
        status = message + ". Trying again soon.";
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
    private void renderPopup(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || ModScreen.isOpen(mc.screen)
                || !settings.showOwn || !mc.options.getCameraType().isFirstPerson()) return;
        CardTransition state = TRACKS.get(mc.player.getUUID());
        if (state == null || !state.current.active()) return;
        long now = System.currentTimeMillis();
        float slide = popupSlide(now);
        if (slide == 0) return;

        drawPopup(event.getGuiGraphics(), state, now, slide, popupCrossfade, settings.popupY, settings.popupSize);
    }

    /** Draws the popup on the left edge. Shared by the HUD and the popup position screen. */
    static void drawPopup(GuiGraphics graphics, CardTransition state, long now, float slide, boolean crossfade, float position, int size) {
        float cardWidth = CardPainter.popupWidth(graphics.guiWidth(), size);
        float scale = cardWidth / CardPainter.WIDTH;
        float x = -cardWidth * (1 - slide);
        float y = CardPainter.popupTop(graphics.guiHeight(), CardPainter.HEIGHT * scale, position);
        Matrix4f pose = new Matrix4f(graphics.pose().last().pose()).translate(x, y, 0).scale(scale, scale, 1);

        graphics.flush();
        RenderSystem.disableDepthTest();
        try {
            MusicCardRenderer.drawPopup(state, pose, now, crossfade);
        } finally {
            RenderSystem.enableDepthTest();
        }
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
                .rotate(mc.getEntityRenderDispatcher().cameraOrientation())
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

    private void renderCards(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL || level == null || mc.player == null || mc.options.hideGui) return;

        // Every player the server has sent us, which is as far as the server's view distance reaches.
        Vec3 camera = event.getCamera().getPosition();
        float partialTick = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        long now = System.currentTimeMillis();
        List<VisibleCard> visibleCards = new ArrayList<>();
        for (Player player : level.players()) {
            VisibleCard card = placeCard(player, mc, camera, partialTick, now);
            if (card != null) visibleCards.add(card);
        }
        if (visibleCards.isEmpty()) return;

        var modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix().mul(event.getModelViewMatrix());
        RenderSystem.applyModelViewMatrix();
        RenderSystem.disableDepthTest();
        try {
            // Draw far cards first so nearer ones end up on top.
            visibleCards.sort(Comparator.comparingDouble((VisibleCard card) -> card.center().lengthSqr()).reversed());
            for (VisibleCard card : visibleCards) {
                // Cards ignore depth so they draw over player models. Check terrain separately so walls still hide them.
                // shortcut: only loaded chunks block the view, so terrain drawn only by Voxy LODs never hides a card; fine while the server only sends players in loaded chunks.
                var sightline = new ClipContext(camera, camera.add(card.center()), ClipContext.Block.VISUAL,
                        ClipContext.Fluid.NONE, event.getCamera().getEntity());
                if (level.clip(sightline).getType() == HitResult.Type.MISS) {
                    MusicCardRenderer.draw(card.state(), card.pose(), now);
                }
            }
        } finally {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }
}
