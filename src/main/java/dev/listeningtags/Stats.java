package dev.listeningtags;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

/** Everyone's listening stats, saved with the world as data/listeningtags_stats.dat (gzip NBT). */
public final class Stats extends SavedData {
    final Map<UUID, PlayerStats> players = new HashMap<>();

    public static Stats get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(Stats::new, Stats::load, null), "listeningtags_stats");
    }

    public PlayerStats of(UUID player, String name) {
        PlayerStats stats = players.computeIfAbsent(player, id -> new PlayerStats());
        stats.name = name;
        return stats;
    }

    /** Everyone who listened during the range, most listening time first, capped at what one packet allows. */
    public List<StatsPackets.Entry> summary(int days, long now, Predicate<UUID> online) {
        return players.entrySet().stream()
                .map(entry -> {
                    PlayerStats.Summary sum = entry.getValue().summary(days, now);
                    return new StatsPackets.Entry(entry.getKey(), entry.getValue().name, sum.listenedMs(), sum.plays(), sum.songs(),
                            sum.topArtist(), sum.topArtistPlays(), online.test(entry.getKey()));
                })
                .filter(entry -> entry.listenedMs() > 0 || entry.plays() > 0)
                .sorted(Comparator.comparingLong(StatsPackets.Entry::listenedMs).reversed())
                .limit(StatsPackets.MAX_PLAYERS)
                .toList();
    }

    public List<PlayerStats.Recent> history(UUID player) {
        PlayerStats stats = players.get(player);
        return stats == null ? List.of() : List.copyOf(stats.recent);
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        players.forEach((id, stats) -> tag.put(id.toString(), stats.save()));
        return tag;
    }

    static Stats load(CompoundTag tag, HolderLookup.Provider registries) {
        Stats stats = new Stats();
        long now = System.currentTimeMillis();
        for (String key : tag.getAllKeys()) {
            try {
                stats.players.put(UUID.fromString(key), PlayerStats.load(tag.getCompound(key), now));
            } catch (IllegalArgumentException ignored) {
                // Not a player UUID: skip it rather than losing everyone else's stats.
            }
        }
        return stats;
    }
}
