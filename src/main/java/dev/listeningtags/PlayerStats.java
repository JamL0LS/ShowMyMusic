package dev.listeningtags;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;

/**
 * One player's listening stats on this server. Every collection is capped or costs a fixed amount per
 * entry, so the save file can't grow without bound. Rules are in docs/superpowers/specs/2026-12-01-show-all-music-design.md.
 */
public final class PlayerStats {
    static final long DAY_MS = 86_400_000, GAP_CAP_MS = 30_000, FALLBACK_PLAY_MS = 60_000, RECENT_AFTER_MS = 30_000;
    /** No play counts sooner than this, so a modified client can't add several a second by reporting songs of 1 ms. */
    static final long MIN_PLAY_MS = 10_000;
    /** Last.fm's scrobble rule: a play counts after half the song or this long, whichever comes first. */
    static final long LASTFM_PLAY_CAP_MS = 240_000;
    static final int LOG_DAYS = 365, DAILY_DAYS = 366, MAX_ARTISTS = 500, MAX_RECENT = 20;
    // shortcut: drops the oldest plays past 25k (~70 plays/day for a year), raise it if heavy listeners lose a year.
    static final int MAX_LOG = 25_000;

    public record Recent(String title, String artist, String artwork, long started) {}
    public record Summary(long listenedMs, int plays, int songs, String topArtist, int topArtistPlays) {}

    String name = "";
    long totalMs;
    int totalPlays;
    /** All-time distinct songs, as 64-bit hashes. */
    final LongOpenHashSet songs = new LongOpenHashSet();
    /** All-time plays per main artist, capped at {@link #MAX_ARTISTS}. */
    final Object2IntOpenHashMap<String> artistPlays = new Object2IntOpenHashMap<>();
    /** Plays from the last year, oldest first: day (16 bits) | artist index (16 bits) | song hash (32 bits). */
    final LongArrayList log = new LongArrayList();
    /** Artist names the log points at. */
    final List<String> artists = new ArrayList<>();
    /** Listening ms per day (days since epoch, UTC). */
    final Int2IntOpenHashMap dailyMs = new Int2IntOpenHashMap();
    final ArrayDeque<Recent> recent = new ArrayDeque<>();

    // The song being listened to right now. Not saved.
    private Track current;
    private long lastPacket = -1, lastProgress = -1, lastTicks, heard;
    /** An empty-song packet arrived since the last song packet: paused, or the client briefly couldn't reach the service. */
    private boolean stoppedSince;
    private boolean fallbackCounted, inRecent;
    /** Counted plays in a row of the current song, for the "×2" on its card. */
    int inRow;

    /**
     * Called for every active song packet. {@code ticks} is the server's tick count: if it didn't move during
     * the gap, the singleplayer server was paused (Esc menu) while the music kept playing, so the gap counts in full.
     */
    public void heard(Track track, long now, long ticks) {
        boolean sameSong = current != null && key(current).equals(key(track));
        if (lastPacket >= 0) {
            long counted = heardSinceLastPacket(track, sameSong, now, ticks);
            addTime(counted, now);
            // On a song change the old song played until shortly before the new one showed up, so the gap is its time.
            heard += counted;
        }
        if (!sameSong) {
            if (current != null) count(current, now);
            heard = 0;
            fallbackCounted = false;
            inRecent = false;
            inRow = 0;
        }
        current = track;
        lastPacket = now;
        lastProgress = track.progress();
        lastTicks = ticks;
        stoppedSince = false;
        count(track, now);
    }

    /**
     * Time really heard since the last song packet. When the service reports the position (stats.fm), it's how far
     * the song moved, never more than the time that passed: pauses add nothing, a skip ahead adds only real time, and
     * a gap where the client couldn't reach the service still counts. Without a position (Last.fm), it's the gap
     * capped at 30 s, or uncapped while a singleplayer world was paused (no server ticks), and nothing across a stop.
     */
    private long heardSinceLastPacket(Track track, boolean sameSong, long now, long ticks) {
        long gap = Math.max(0, now - lastPacket);
        long capped = Math.min(gap, ticks == lastTicks ? DAY_MS : GAP_CAP_MS);
        if (sameSong) {
            if (track.progress() >= 0 && lastProgress >= 0) return Math.clamp(track.progress() - lastProgress, 0, gap);
            return stoppedSince ? 0 : capped;
        }
        // The old song played out what was left of it, as far as the gap allows.
        if (lastProgress >= 0 && current.duration() > 0) return Math.min(capped, Math.max(0, current.duration() - lastProgress));
        return stoppedSince ? 0 : capped;
    }

    /** Adds the song to recent songs and counts a play once enough of it was heard. */
    private void count(Track track, long now) {
        long duration = track.duration();
        // stats.fm reports the position, so about 90% of the song. Last.fm songs use Last.fm's own scrobble rule: it
        // shows each song as playing 20-30 s late, so their start is never heard and 90% would rarely be reached.
        long needed = Math.max(MIN_PLAY_MS, track.progress() >= 0 ? duration * 9 / 10 : Math.min(duration / 2, LASTFM_PLAY_CAP_MS));
        // Last.fm's length can be missing from one answer and back in the next. If this play was already counted without
        // it, take the song's length off now, or it would count a second time.
        if (duration > 0 && fallbackCounted) {
            heard -= duration;
            fallbackCounted = false;
        }
        boolean fullPlay = duration > 0 ? heard >= needed : !fallbackCounted && heard >= FALLBACK_PLAY_MS;
        // Recent songs show anything heard for 30 s (or fully played, for shorter songs); stats only count full plays.
        if (!inRecent && (fullPlay || heard >= RECENT_AFTER_MS)) {
            inRecent = true;
            addRecent(track, now - heard);
        }
        if (fullPlay) {
            play(track, now);
            // A song on repeat counts again after another full length, and shows up in recent songs again.
            if (duration > 0) {
                heard -= duration;
                inRecent = false;
            } else {
                fallbackCounted = true;
            }
        }
    }

    private static String key(Track track) {
        return (track.title() + '\0' + track.artist()).toLowerCase(Locale.ROOT);
    }

    /** Music stopped or the player left. Only the gap clock resets: resuming the same song keeps what was heard. */
    public void stopped() {
        stoppedSince = true;
    }

    private void addTime(long ms, long now) {
        totalMs += ms;
        dailyMs.addTo((int) (now / DAY_MS), (int) ms);
    }

    /** Bumped whenever recent songs or plays change, so the server knows to tell open stats screens. */
    int changes;

    void addRecent(Track track, long started) {
        changes++;
        recent.addFirst(new Recent(track.title(), track.artist(), track.artwork(), started));
        while (recent.size() > MAX_RECENT) recent.removeLast();
    }

    void play(Track track, long now) {
        changes++;
        inRow++;
        int day = (int) (now / DAY_MS);
        String artist = track.mainArtist();
        long hash = hash(track.title() + '\0' + track.artist());
        totalPlays++;
        songs.add(hash);
        if (!artistPlays.containsKey(artist) && artistPlays.size() >= MAX_ARTISTS) {
            // shortcut: long tail of artists is approximate past 500, raise the cap if top-artist ties matter.
            artistPlays.removeInt(lowest(artistPlays).getKey());
        }
        artistPlays.addTo(artist, 1);
        int index = artists.indexOf(artist);
        if (index < 0) {
            index = artists.size();
            artists.add(artist);
        }
        log.add((long) day << 48 | (long) index << 32 | (hash & 0xffffffffL));
        prune(day);
    }

    /** Drops log entries past a year (or past the cap) and daily times past 366 days. All-time totals keep them. */
    void prune(int today) {
        int cut = 0;
        while (cut < log.size() && (log.size() - cut > MAX_LOG || day(log.getLong(cut)) <= today - LOG_DAYS)) cut++;
        if (cut > 0) {
            log.removeElements(0, cut);
            compactArtists();
        }
        dailyMs.int2IntEntrySet().removeIf(entry -> entry.getIntKey() <= today - DAILY_DAYS);
    }

    /** Rebuilds the name table with only the artists the log still uses, which also keeps indexes in 16 bits. */
    private void compactArtists() {
        List<String> used = new ArrayList<>();
        Object2IntOpenHashMap<String> indexes = new Object2IntOpenHashMap<>();
        indexes.defaultReturnValue(-1);
        for (int i = 0; i < log.size(); i++) {
            long entry = log.getLong(i);
            String artist = artists.get(artist(entry));
            int index = indexes.getInt(artist);
            if (index < 0) {
                index = used.size();
                used.add(artist);
                indexes.put(artist, index);
            }
            log.set(i, entry & ~(0xffffL << 32) | (long) index << 32);
        }
        artists.clear();
        artists.addAll(used);
    }

    /** Totals for the last {@code days} days including today, or all time when {@code days <= 0}. */
    public Summary summary(int days, long now) {
        if (days <= 0) {
            // Ties go to the artist played most recently.
            Object2IntOpenHashMap<String> lastPlayed = new Object2IntOpenHashMap<>();
            lastPlayed.defaultReturnValue(-1);
            for (int i = 0; i < log.size(); i++) lastPlayed.put(artists.get(artist(log.getLong(i))), i);
            Object2IntMap.Entry<String> top = null;
            for (var entry : artistPlays.object2IntEntrySet()) {
                if (top == null || entry.getIntValue() > top.getIntValue()
                        || entry.getIntValue() == top.getIntValue() && lastPlayed.getInt(entry.getKey()) > lastPlayed.getInt(top.getKey())) top = entry;
            }
            return new Summary(totalMs, totalPlays, songs.size(), top == null ? "" : top.getKey(), top == null ? 0 : top.getIntValue());
        }
        int after = (int) (now / DAY_MS) - days;
        long ms = 0;
        for (var entry : dailyMs.int2IntEntrySet()) if (entry.getIntKey() > after) ms += entry.getIntValue();
        int plays = 0;
        IntOpenHashSet distinct = new IntOpenHashSet();
        int[] perArtist = new int[artists.size()], lastPlayed = new int[artists.size()];
        for (int i = 0; i < log.size(); i++) {
            long entry = log.getLong(i);
            if (day(entry) <= after) continue;
            plays++;
            distinct.add((int) entry);
            perArtist[artist(entry)]++;
            lastPlayed[artist(entry)] = i;
        }
        int best = -1;
        for (int i = 0; i < perArtist.length; i++) {
            if (perArtist[i] == 0) continue;
            // Ties go to the artist played most recently.
            if (best < 0 || perArtist[i] > perArtist[best] || perArtist[i] == perArtist[best] && lastPlayed[i] > lastPlayed[best]) best = i;
        }
        return new Summary(ms, plays, distinct.size(), best < 0 ? "" : artists.get(best), best < 0 ? 0 : perArtist[best]);
    }

    private static Object2IntMap.Entry<String> lowest(Object2IntOpenHashMap<String> counts) {
        Object2IntMap.Entry<String> lowest = null;
        for (var entry : counts.object2IntEntrySet()) if (lowest == null || entry.getIntValue() < lowest.getIntValue()) lowest = entry;
        return lowest;
    }

    private static int day(long entry) {
        return (int) (entry >>> 48);
    }

    private static int artist(long entry) {
        return (int) (entry >>> 32) & 0xffff;
    }

    /** 64-bit FNV-1a of the lowercased text. */
    public static long hash(String text) {
        long hash = 0xcbf29ce484222325L;
        for (char c : text.toLowerCase(Locale.ROOT).toCharArray()) hash = (hash ^ c) * 0x100000001b3L;
        return hash;
    }

    CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putString("name", name);
        tag.putLong("ms", totalMs);
        tag.putInt("plays", totalPlays);
        tag.putLongArray("songs", songs.toLongArray());
        ListTag artistNames = new ListTag();
        int[] artistCounts = new int[artistPlays.size()];
        for (var entry : artistPlays.object2IntEntrySet()) {
            artistCounts[artistNames.size()] = entry.getIntValue();
            artistNames.add(StringTag.valueOf(entry.getKey()));
        }
        tag.put("artistNames", artistNames);
        tag.putIntArray("artistCounts", artistCounts);
        tag.putLongArray("log", log.toLongArray());
        ListTag table = new ListTag();
        for (String artist : artists) table.add(StringTag.valueOf(artist));
        tag.put("logArtists", table);
        tag.putIntArray("days", dailyMs.keySet().toIntArray());
        tag.putIntArray("dayMs", dailyMs.values().toIntArray());
        ListTag recentTag = new ListTag();
        for (Recent song : recent) {
            CompoundTag entry = new CompoundTag();
            entry.putString("title", song.title());
            entry.putString("artist", song.artist());
            entry.putString("artwork", song.artwork());
            entry.putLong("started", song.started());
            recentTag.add(entry);
        }
        tag.put("recent", recentTag);
        return tag;
    }

    /** Reads a saved player. Tolerates a hand-edited file: mismatched arrays and bad indexes are dropped. */
    static PlayerStats load(CompoundTag tag, long now) {
        PlayerStats stats = new PlayerStats();
        stats.name = Compat.getString(tag, "name");
        stats.totalMs = Compat.getLong(tag, "ms");
        stats.totalPlays = Compat.getInt(tag, "plays");
        stats.songs.addAll(LongArrayList.wrap(Compat.getLongArray(tag, "songs")));
        ListTag artistNames = Compat.getStringList(tag, "artistNames");
        int[] artistCounts = Compat.getIntArray(tag, "artistCounts");
        for (int i = 0; i < Math.min(artistNames.size(), artistCounts.length) && stats.artistPlays.size() < MAX_ARTISTS; i++) {
            stats.artistPlays.put(Compat.getString(artistNames, i), artistCounts[i]);
        }
        ListTag table = Compat.getStringList(tag, "logArtists");
        for (int i = 0; i < table.size(); i++) stats.artists.add(Compat.getString(table, i));
        for (long entry : Compat.getLongArray(tag, "log")) if (artist(entry) < stats.artists.size()) stats.log.add(entry);
        int[] days = Compat.getIntArray(tag, "days"), dayMs = Compat.getIntArray(tag, "dayMs");
        for (int i = 0; i < Math.min(days.length, dayMs.length); i++) stats.dailyMs.put(days[i], dayMs[i]);
        ListTag recentTag = Compat.getCompoundList(tag, "recent");
        for (int i = 0; i < Math.min(recentTag.size(), MAX_RECENT); i++) {
            CompoundTag entry = Compat.getCompound(recentTag, i);
            stats.recent.add(new Recent(Compat.getString(entry, "title"), Compat.getString(entry, "artist"), Compat.getString(entry, "artwork"), Compat.getLong(entry, "started")));
        }
        stats.prune((int) (now / DAY_MS));
        stats.compactArtists();
        return stats;
    }
}
