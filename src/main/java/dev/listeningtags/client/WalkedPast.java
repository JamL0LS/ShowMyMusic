package dev.listeningtags.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.listeningtags.Track;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Songs seen on other players' cards, newest first, stored as JSON in config/listeningtags-walked-past.json.
 * Synchronized because it is saved from Fabric's network thread while the render thread may still be adding.
 */
public final class WalkedPast {
    public static final int MAX = 50;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static WalkedPast instance;

    public record Song(UUID player, String name, String title, String artist, String artwork, long seen) {}

    private final Path file;
    private final List<Song> songs = new ArrayList<>();
    private boolean changed;

    private WalkedPast(Path file) {
        this.file = file;
    }

    /** The game's list, read from disk the first time it's needed. */
    static synchronized WalkedPast get() {
        if (instance == null) {
            //#if FABRIC
            Path config = net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir();
            //#else
            Path config = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get();
            //#endif
            instance = load(config.resolve("listeningtags-walked-past.json"));
        }
        return instance;
    }

    /** A missing or broken file gives an empty list. */
    public static WalkedPast load(Path file) {
        WalkedPast list = new WalkedPast(file);
        try {
            for (Song song : GSON.fromJson(Files.readString(file), Song[].class)) {
                if (list.songs.size() == MAX) break;
                if (song == null || song.player() == null) continue;
                // Anyone can edit the file, so it gets the same cleaning as network data.
                String title = Track.clean(song.title(), 256);
                if (!title.isEmpty()) list.songs.add(new Song(song.player(), Track.clean(song.name(), 16), title,
                        Track.clean(song.artist(), 256), Track.safeArtwork(song.artwork()), Math.max(0, song.seen())));
            }
        } catch (Exception ignored) {
            list.songs.clear();
        }
        return list;
    }

    public synchronized List<Song> songs() {
        return List.copyOf(songs);
    }

    /** The same player with the same song moves to the top instead of getting a second row. */
    public synchronized void add(UUID player, String name, Track track, long now) {
        // Called for every card on every frame, so a song we noted less than a second ago is left as it is.
        for (Song song : songs) {
            if (same(song, player, track) && Math.abs(now - song.seen()) < 1000) return;
        }
        songs.removeIf(song -> same(song, player, track));
        songs.add(0, new Song(player, name, track.title(), track.artist(), track.artwork(), now));
        if (songs.size() > MAX) songs.remove(MAX);
        changed = true;
    }

    private static boolean same(Song song, UUID player, Track track) {
        return song.player().equals(player) && Objects.equals(song.title(), track.title()) && Objects.equals(song.artist(), track.artist());
    }

    /** Writes only if something changed, through a temp file like {@link Settings#save}. */
    public synchronized void save() throws IOException {
        if (!changed) return;
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, GSON.toJson(songs));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        changed = false;
    }

    static synchronized void saveIfUsed() {
        if (instance == null) return;
        try {
            instance.save();
        } catch (IOException ignored) {
            // Still marked as changed, so the next time we leave a world tries again.
        }
    }
}
