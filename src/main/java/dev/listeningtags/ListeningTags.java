package dev.listeningtags;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Server side: relays each player's current song to everyone else who has the mod.
 * The server only ever sees song metadata, never profile names or API keys.
 * Loader-neutral: the Fabric and NeoForge entry points call these handlers and fill in the hooks below.
 */
public final class ListeningTags {
    public static final ListeningTags SERVER = new ListeningTags();
    /** Network hooks, set by the loader entry point. */
    public static BiConsumer<ServerPlayer, CustomPacketPayload> sendToPlayer = (player, packet) -> {};
    public static BiPredicate<ServerPlayer, CustomPacketPayload.Type<?>> playerHasChannel = (player, type) -> false;

    public static final String ID = "listeningtags";
    /** Songs not refreshed for this long are treated as stopped. */
    public static final long STALE_AFTER_MS = 45_000;
    private static final long MIN_UPDATE_GAP_MS = 1000;

    /** Set by the client half of the mod; does nothing on a dedicated server. */
    public static Consumer<SongPacket> clientReceiver = packet -> {};
    public static Consumer<StatsPackets.Summary> clientStatsSummary = packet -> {};
    public static Consumer<StatsPackets.History> clientStatsHistory = packet -> {};
    public static Runnable clientStatsChanged = () -> {};
    public static Consumer<RepeatPacket> clientRepeat = packet -> {};
    private static final long STATS_WINDOW_MS = 5000;
    private static final int STATS_REQUESTS_PER_WINDOW = 5;

    private record TimedTrack(Track track, long received) {}

    private final Map<UUID, TimedTrack> tracks = new HashMap<>();
    private final Map<UUID, Long> lastUpdate = new HashMap<>();
    /** Server ticks so far. Stats use it to spot a paused singleplayer world. */
    private long ticks;
    /** Per player: start of the current rate-limit window and requests in it. */
    private final Map<UUID, long[]> statsRequests = new HashMap<>();

    public void onStatsRequest(StatsPackets.Request request, ServerPlayer player) {
        long now = System.currentTimeMillis();
        // Allows a short burst (open the screen, expand a row) but about one request a second on average.
        long[] window = statsRequests.computeIfAbsent(player.getUUID(), id -> new long[2]);
        if (now - window[0] > STATS_WINDOW_MS) {
            window[0] = now;
            window[1] = 0;
        }
        if (++window[1] > STATS_REQUESTS_PER_WINDOW) return;

        Stats stats = Stats.get(Compat.server(player));
        if (request.historyOf() != null) {
            sendToPlayer.accept(player, new StatsPackets.History(request.historyOf(), stats.history(request.historyOf())));
        } else {
            int days = Math.clamp(request.days(), 0, PlayerStats.LOG_DAYS);
            var online = Compat.server(player).getPlayerList();
            sendToPlayer.accept(player, new StatsPackets.Summary(days, stats.summary(days, now, id -> online.getPlayer(id) != null)));
        }
    }

    public void onSongFromPlayer(SongPacket packet, ServerPlayer player) {
        UUID id = player.getUUID();
        Track track = packet.track().sanitized();

        if (!track.active()) {
            PlayerStats stats = Stats.get(Compat.server(player)).players.get(id);
            if (stats != null) stats.stopped();
            if (tracks.remove(id) != null) broadcast(Compat.server(player), SongPacket.clear(id));
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastUpdate.getOrDefault(id, 0L) < MIN_UPDATE_GAP_MS) return;
        lastUpdate.put(id, now);
        // Clients forget the repeat count when a song stops, so it's sent again when the song comes back.
        boolean resumed = tracks.put(id, new TimedTrack(track, now)) == null;
        Stats stats = Stats.get(Compat.server(player));
        PlayerStats playerStats = stats.of(id, Compat.name(player));
        int changes = playerStats.changes, inRow = playerStats.inRow;
        playerStats.heard(track, now, ticks);
        stats.setDirty();
        if (playerStats.changes != changes) {
            for (ServerPlayer other : Compat.server(player).getPlayerList().getPlayers()) {
                if (playerHasChannel.test(other, StatsPackets.Changed.TYPE)) sendToPlayer.accept(other, StatsPackets.Changed.INSTANCE);
            }
        }
        broadcast(Compat.server(player), new SongPacket(id, track));
        if (playerStats.inRow >= 2 && (resumed || playerStats.inRow != inRow)) {
            RepeatPacket repeat = RepeatPacket.of(id, track, playerStats.inRow);
            for (ServerPlayer other : Compat.server(player).getPlayerList().getPlayers()) send(other, repeat);
        }
    }

    /** Catches a newly joined player up on what everyone else is playing. */
    public void onLogin(ServerPlayer player) {
        long now = System.currentTimeMillis();
        tracks.forEach((id, entry) -> {
            long age = now - entry.received();
            if (age >= STALE_AFTER_MS) return;
            Track track = entry.track();
            long progress = track.progress() < 0 ? -1 : Math.min(track.duration(), track.progress() + age);
            send(player, new SongPacket(id, track.withProgress(progress)));
            PlayerStats stats = Stats.get(Compat.server(player)).players.get(id);
            if (stats != null && stats.inRow >= 2) send(player, RepeatPacket.of(id, track, stats.inRow));
        });
    }

    public void onLogout(ServerPlayer player) {
        UUID id = player.getUUID();
        tracks.remove(id);
        lastUpdate.remove(id);
        statsRequests.remove(id);
        PlayerStats stats = Stats.get(Compat.server(player)).players.get(id);
        if (stats != null) stats.stopped();
        broadcast(Compat.server(player), SongPacket.clear(id));
    }

    public void onTick(MinecraftServer server) {
        ticks++;
        long now = System.currentTimeMillis();
        tracks.entrySet().removeIf(entry -> {
            if (now - entry.getValue().received() < STALE_AFTER_MS) return false;
            broadcast(server, SongPacket.clear(entry.getKey()));
            return true;
        });
    }

    public void onServerStopped() {
        tracks.clear();
        lastUpdate.clear();
        statsRequests.clear();
    }

    private static void send(ServerPlayer player, SongPacket packet) {
        if (playerHasChannel.test(player, SongPacket.TYPE)) sendToPlayer.accept(player, packet);
    }

    private static void send(ServerPlayer player, RepeatPacket packet) {
        if (playerHasChannel.test(player, RepeatPacket.TYPE)) sendToPlayer.accept(player, packet);
    }

    private static void broadcast(MinecraftServer server, SongPacket packet) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) send(player, packet);
    }

    public record SongPacket(UUID player, Track track) implements CustomPacketPayload {
        public static final Type<SongPacket> TYPE = new Type<>(Compat.id("song"));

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

    /**
     * How often someone has played their current song in a row. Its own packet because {@link SongPacket}'s wire format
     * is fixed. {@code song} says which song the count is for.
     */
    public record RepeatPacket(UUID player, long song, int plays) implements CustomPacketPayload {
        public static final Type<RepeatPacket> TYPE = new Type<>(Compat.id("repeat"));
        static final int MAX_PLAYS = 9999;

        public static final StreamCodec<RegistryFriendlyByteBuf, RepeatPacket> CODEC = StreamCodec.of(
                (buf, packet) -> {
                    buf.writeUUID(packet.player());
                    buf.writeLong(packet.song());
                    buf.writeVarInt(packet.plays());
                },
                buf -> new RepeatPacket(buf.readUUID(), buf.readLong(), Math.clamp(buf.readVarInt(), 0, MAX_PLAYS)));

        static RepeatPacket of(UUID player, Track track, int plays) {
            return new RepeatPacket(player, PlayerStats.hash(track.title() + '\0' + track.artist()), plays);
        }

        @Override
        public Type<RepeatPacket> type() {
            return TYPE;
        }
    }
}
