package dev.listeningtags;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** The /showallmusic messages. Field order and size limits are the wire format. */
public final class StatsPackets {
    static final int MAX_PLAYERS = 10_000;

    private StatsPackets() {}

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> id(String name) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(ListeningTags.ID, name));
    }

    /** Client asks for everyone's totals over the last {@code days} days (0 = all time), or for one player's recent songs. */
    public record Request(int days, UUID historyOf) implements CustomPacketPayload {
        public static final Type<Request> TYPE = id("stats_request");
        public static final StreamCodec<RegistryFriendlyByteBuf, Request> CODEC = StreamCodec.of(
                (buf, packet) -> {
                    buf.writeVarInt(packet.days());
                    buf.writeBoolean(packet.historyOf() != null);
                    if (packet.historyOf() != null) buf.writeUUID(packet.historyOf());
                },
                buf -> new Request(buf.readVarInt(), buf.readBoolean() ? buf.readUUID() : null));

        public static Request summary(int days) {
            return new Request(days, null);
        }

        public static Request history(UUID player) {
            return new Request(0, player);
        }

        @Override
        public Type<Request> type() {
            return TYPE;
        }
    }

    /** Server tells clients that someone's recent songs or plays changed, so an open stats screen can reload. */
    public record Changed() implements CustomPacketPayload {
        public static final Changed INSTANCE = new Changed();
        public static final Type<Changed> TYPE = id("stats_changed");
        public static final StreamCodec<RegistryFriendlyByteBuf, Changed> CODEC = StreamCodec.unit(INSTANCE);

        @Override
        public Type<Changed> type() {
            return TYPE;
        }
    }

    public record Entry(UUID player, String name, long listenedMs, int plays, int songs, String topArtist, int topArtistPlays, boolean online) {}

    public record Summary(int days, List<Entry> players) implements CustomPacketPayload {
        public static final Type<Summary> TYPE = id("stats_summary");
        public static final StreamCodec<RegistryFriendlyByteBuf, Summary> CODEC = StreamCodec.of(
                (buf, packet) -> {
                    buf.writeVarInt(packet.days());
                    buf.writeVarInt(packet.players().size());
                    for (Entry entry : packet.players()) {
                        buf.writeUUID(entry.player());
                        buf.writeUtf(entry.name(), 64);
                        buf.writeVarLong(entry.listenedMs());
                        buf.writeVarInt(entry.plays());
                        buf.writeVarInt(entry.songs());
                        buf.writeUtf(entry.topArtist(), 256);
                        buf.writeVarInt(entry.topArtistPlays());
                        buf.writeBoolean(entry.online());
                    }
                },
                buf -> {
                    int days = buf.readVarInt();
                    int count = buf.readVarInt();
                    if (count < 0 || count > MAX_PLAYERS) throw new IllegalArgumentException("Too many players in stats summary");
                    List<Entry> players = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        players.add(new Entry(buf.readUUID(), Track.clean(buf.readUtf(64), 64), buf.readVarLong(), buf.readVarInt(),
                                buf.readVarInt(), Track.clean(buf.readUtf(256), 256), buf.readVarInt(), buf.readBoolean()));
                    }
                    return new Summary(days, players);
                });

        @Override
        public Type<Summary> type() {
            return TYPE;
        }
    }

    public record History(UUID player, List<PlayerStats.Recent> songs) implements CustomPacketPayload {
        public static final Type<History> TYPE = id("stats_history");
        public static final StreamCodec<RegistryFriendlyByteBuf, History> CODEC = StreamCodec.of(
                (buf, packet) -> {
                    buf.writeUUID(packet.player());
                    buf.writeVarInt(packet.songs().size());
                    for (PlayerStats.Recent song : packet.songs()) {
                        buf.writeUtf(song.title(), 256);
                        buf.writeUtf(song.artist(), 256);
                        buf.writeUtf(song.artwork(), 2048);
                        buf.writeLong(song.started());
                    }
                },
                buf -> {
                    UUID player = buf.readUUID();
                    int count = buf.readVarInt();
                    if (count < 0 || count > PlayerStats.MAX_RECENT) throw new IllegalArgumentException("Too many songs in stats history");
                    List<PlayerStats.Recent> songs = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        // Same cleanup as song cards: the artwork URL is only ever fetched from known music CDNs.
                        songs.add(new PlayerStats.Recent(Track.clean(buf.readUtf(256), 256), Track.clean(buf.readUtf(256), 256),
                                Track.safeArtwork(buf.readUtf(2048)), buf.readLong()));
                    }
                    return new History(player, songs);
                });

        @Override
        public Type<History> type() {
            return TYPE;
        }
    }
}
