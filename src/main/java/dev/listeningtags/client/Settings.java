package dev.listeningtags.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.listeningtags.MusicApi;
import dev.listeningtags.Track;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

/** Client settings, stored as JSON in config/listeningtags.json. */
public final class Settings {
    static final String SAVE_ERROR = "Could not save config/listeningtags.json.";
    private static final String PROFILE_HINT = "Enter your profile username or full profile URL.";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public String service = Track.STATS_FM;
    public String profile = "";
    public boolean enabled = true;
    public boolean showOwn = true;
    public boolean alwaysShowPopup;
    public int popupY = 0;
    /** Index into {@link CardPainter#POPUP_SIZES}: small, normal, large. */
    public int popupSize = 1;
    public boolean showOthers = true;
    /** Blocks; 0 draws other players' cards as far as the server sends players. */
    public int cardDistance = 0;
    /** How much cards above players lean and swing: a {@link CardSway} weight. */
    public int cardWeight = CardSway.NORMAL;

    public Settings() {}

    Settings(Settings other) {
        service = other.service;
        profile = other.profile;
        enabled = other.enabled;
        showOwn = other.showOwn;
        alwaysShowPopup = other.alwaysShowPopup;
        popupY = other.popupY;
        popupSize = other.popupSize;
        showOthers = other.showOthers;
        cardDistance = other.cardDistance;
        cardWeight = other.cardWeight;
    }

    /** Whether there is enough to look up a song: Web Scrobbler needs no profile, the others do. */
    boolean ready() {
        return service.equals(Track.WEB_SCROBBLER) || !profile.isBlank();
    }

    public static Settings load() {
        try {
            Settings loaded = GSON.fromJson(Files.readString(file()), Settings.class);
            if (loaded != null && loaded.service != null && loaded.profile != null) {
                loaded.popupY = Math.clamp(loaded.popupY, 0, 100);
                loaded.popupSize = Math.clamp(loaded.popupSize, 0, CardPainter.POPUP_SIZES.length - 1);
                loaded.cardDistance = Math.clamp(loaded.cardDistance, 0, 1024);
                loaded.cardWeight = Math.clamp(loaded.cardWeight, CardSway.OFF, CardSway.HEAVY);
                return loaded;
            }
        } catch (Exception ignored) {
            // Missing or broken file: fall back to defaults.
        }
        return new Settings();
    }

    /** Writes to a temp file first so a crash mid-save can't leave a half-written config. */
    public void save() throws IOException {
        Path file = file();
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling("listeningtags.json.tmp");
        Files.writeString(temp, GSON.toJson(this));
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Accepts a bare username or a profile link, with or without https:// (stats.fm/name, stats.fm/user/name,
     * last.fm/user/name, last.fm/de/user/name or listenbrainz.org/user/name), and returns just the username.
     */
    public static String profileName(String input, String service) {
        String value = input.strip();
        boolean stats = service.equals(Track.STATS_FM);
        if (value.contains("/")) {
            URI uri;
            try {
                uri = new URI((value.contains("://") ? value : "https://" + value).replace(" ", "%20"));
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(PROFILE_HINT);
            }
            String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
            String expected = site(service);
            if (host == null || !(host.equals(expected) || host.equals("www." + expected))) {
                throw new IllegalArgumentException("Use a " + expected + " profile URL.");
            }
            List<String> parts = List.of(uri.getRawPath().split("/"));
            int name = parts.indexOf("user") + 1;
            if (name > 0 && name < parts.size()) value = URLDecoder.decode(parts.get(name).replace("+", "%2B"), StandardCharsets.UTF_8);
            else value = stats && parts.size() > 1 ? parts.get(1) : "";
        }
        // ListenBrainz usernames can have spaces, slashes and any letters in them.
        if (!value.matches(service.equals(Track.LISTENBRAINZ) ? "\\P{Cntrl}{1,100}" : "[A-Za-z0-9_.-]{1,100}")) {
            throw new IllegalArgumentException(PROFILE_HINT);
        }
        return value;
    }

    /** Turns a saved username back into its full profile link. */
    public static String profileLink(String name, String service) {
        // Web Scrobbler has no profiles: the saved name stays as it is for switching back.
        if (name.isBlank() || name.contains("://") || service.equals(Track.WEB_SCROBBLER)) return name;
        if (service.equals(Track.STATS_FM)) return "https://stats.fm/" + name;
        return "https://" + (service.equals(Track.LAST_FM) ? "www." : "") + site(service) + "/user/" + MusicApi.encode(name);
    }

    private static String site(String service) {
        return service.equals(Track.LISTENBRAINZ) ? "listenbrainz.org" : service.toLowerCase(Locale.ROOT);
    }

    private static Path file() {
        //#if FABRIC
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("listeningtags.json");
        //#else
        return net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("listeningtags.json");
        //#endif
    }
}
