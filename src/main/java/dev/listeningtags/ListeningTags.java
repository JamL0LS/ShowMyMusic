package dev.listeningtags;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.DirectionalPayloadHandler;
import net.neoforged.neoforge.network.handling.IPayloadContext;

/**
 * Server side: relays each player's current song to everyone else who has the mod.
 * The server only ever sees song metadata, never profile names or API keys.
 */
@Mod(ListeningTags.ID)
public final class ListeningTags {
    public static final String ID = "listeningtags";
    /** Songs not refreshed for this long are treated as stopped. */
    public static final long STALE_AFTER_MS = 45_000;
    private static final long MIN_UPDATE_GAP_MS = 1000;

    /** Set by the client half of the mod; does nothing on a dedicated server. */
    public static Consumer<SongPacket> clientReceiver = packet -> {};
    public static Consumer<StatsPackets.Summary> clientStatsSummary = packet -> {};
    public static Consumer<StatsPackets.History> clientStatsHistory = packet -> {};
    public static Runnable clientStatsChanged = () -> {};
    private static final long STATS_WINDOW_MS = 5000;
    private static final int STATS_REQUESTS_PER_WINDOW = 5;

    private record TimedTrack(Track track, long received) {}

    private final Map<UUID, TimedTrack> tracks = new HashMap<>();
    private final Map<UUID, Long> lastUpdate = new HashMap<>();
    /** Server ticks so far. Stats use it to spot a paused singleplayer world. */
    private long ticks;
    /** Per player: start of the current rate-limit window and requests in it. */
    private final Map<UUID, long[]> statsRequests = new HashMap<>();

    public ListeningTags(IEventBus bus) {
        bus.addListener(this::registerPayloads);
        NeoForge.EVENT_BUS.addListener(this::onLogin);
        NeoForge.EVENT_BUS.addListener(this::onLogout);
        NeoForge.EVENT_BUS.addListener(this::onTick);
        NeoForge.EVENT_BUS.addListener(this::onServerStopped);
    }

    private void registerPayloads(RegisterPayloadHandlersEvent event) {
        // optional() lets players without the mod still join. "2" added mainArtist to the song packet.
        event.registrar("2").optional().playBidirectional(SongPacket.TYPE, SongPacket.CODEC,
                new DirectionalPayloadHandler<>((packet, context) -> clientReceiver.accept(packet), this::onSongFromPlayer))
                .playToServer(StatsPackets.Request.TYPE, StatsPackets.Request.CODEC, this::onStatsRequest)
                .playToClient(StatsPackets.Summary.TYPE, StatsPackets.Summary.CODEC, (packet, context) -> clientStatsSummary.accept(packet))
                .playToClient(StatsPackets.History.TYPE, StatsPackets.History.CODEC, (packet, context) -> clientStatsHistory.accept(packet))
                .playToClient(StatsPackets.Changed.TYPE, StatsPackets.Changed.CODEC, (packet, context) -> clientStatsChanged.run());
    }

    private void onStatsRequest(StatsPackets.Request request, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        long now = System.currentTimeMillis();
        // Allows a short burst (open the screen, expand a row) but about one request a second on average.
        long[] window = statsRequests.computeIfAbsent(player.getUUID(), id -> new long[2]);
        if (now - window[0] > STATS_WINDOW_MS) {
            window[0] = now;
            window[1] = 0;
        }
        if (++window[1] > STATS_REQUESTS_PER_WINDOW) return;

        Stats stats = Stats.get(player.server);
        if (request.historyOf() != null) {
            PacketDistributor.sendToPlayer(player, new StatsPackets.History(request.historyOf(), stats.history(request.historyOf())));
        } else {
            int days = Math.clamp(request.days(), 0, PlayerStats.LOG_DAYS);
            var online = player.server.getPlayerList();
            PacketDistributor.sendToPlayer(player, new StatsPackets.Summary(days, stats.summary(days, now, id -> online.getPlayer(id) != null)));
        }
    }

    private void onSongFromPlayer(SongPacket packet, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        UUID id = player.getUUID();
        Track track = packet.track().sanitized();

        if (!track.active()) {
            PlayerStats stats = Stats.get(player.server).players.get(id);
            if (stats != null) stats.stopped();
            if (tracks.remove(id) != null) broadcast(player.server, SongPacket.clear(id));
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastUpdate.getOrDefault(id, 0L) < MIN_UPDATE_GAP_MS) return;
        lastUpdate.put(id, now);
        tracks.put(id, new TimedTrack(track, now));
        Stats stats = Stats.get(player.server);
        PlayerStats playerStats = stats.of(id, player.getGameProfile().getName());
        int changes = playerStats.changes;
        playerStats.heard(track, now, ticks);
        stats.setDirty();
        if (playerStats.changes != changes) {
            for (ServerPlayer other : player.server.getPlayerList().getPlayers()) {
                if (other.connection.hasChannel(StatsPackets.Changed.TYPE)) PacketDistributor.sendToPlayer(other, StatsPackets.Changed.INSTANCE);
            }
        }
        broadcast(player.server, new SongPacket(id, track));
    }

    /** Catches a newly joined player up on what everyone else is playing. */
    private void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        long now = System.currentTimeMillis();
        tracks.forEach((id, entry) -> {
            long age = now - entry.received();
            if (age >= STALE_AFTER_MS) return;
            Track track = entry.track();
            long progress = track.progress() < 0 ? -1 : Math.min(track.duration(), track.progress() + age);
            send(player, new SongPacket(id, track.withProgress(progress)));
        });
    }

    private void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID id = event.getEntity().getUUID();
        tracks.remove(id);
        lastUpdate.remove(id);
        statsRequests.remove(id);
        if (event.getEntity() instanceof ServerPlayer player) {
            PlayerStats stats = Stats.get(player.server).players.get(id);
            if (stats != null) stats.stopped();
            broadcast(player.server, SongPacket.clear(id));
        }
    }

    private void onTick(ServerTickEvent.Post event) {
        ticks++;
        long now = System.currentTimeMillis();
        tracks.entrySet().removeIf(entry -> {
            if (now - entry.getValue().received() < STALE_AFTER_MS) return false;
            broadcast(event.getServer(), SongPacket.clear(entry.getKey()));
            return true;
        });
    }

    private void onServerStopped(ServerStoppedEvent event) {
        tracks.clear();
        lastUpdate.clear();
        statsRequests.clear();
    }

    private static void send(ServerPlayer player, SongPacket packet) {
        if (player.connection.hasChannel(SongPacket.TYPE)) PacketDistributor.sendToPlayer(player, packet);
    }

    private static void broadcast(MinecraftServer server, SongPacket packet) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) send(player, packet);
    }

    public record SongPacket(UUID player, Track track) implements CustomPacketPayload {
        public static final Type<SongPacket> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(ID, "song"));

        // Field order and size limits are the wire format. Changing them breaks compatibility with older versions.
        public static final StreamCodec<RegistryFriendlyByteBuf, SongPacket> CODEC = new StreamCodec<>() {
            @Override
            public SongPacket decode(RegistryFriendlyByteBuf buf) {
                UUID player = buf.readUUID();
                Track track = new Track(buf.readUtf(256), buf.readUtf(256), buf.readUtf(2048), buf.readUtf(16),
                        buf.readLong(), buf.readLong(), buf.readUtf(256));
                return new SongPacket(player, track);
            }

            @Override
            public void encode(RegistryFriendlyByteBuf buf, SongPacket packet) {
                Track track = packet.track();
                buf.writeUUID(packet.player());
                buf.writeUtf(track.title(), 256);
                buf.writeUtf(track.artist(), 256);
                buf.writeUtf(track.artwork(), 2048);
                buf.writeUtf(track.service(), 16);
                buf.writeLong(track.progress());
                buf.writeLong(track.duration());
                buf.writeUtf(track.mainArtist(), 256);
            }
        };

        /** Tells clients that this player stopped listening. */
        public static SongPacket clear(UUID player) {
            return new SongPacket(player, Track.EMPTY);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }
}
