package dev.listeningtags;

import java.net.URI;
import java.util.List;

/**
 * A snapshot of what someone is listening to. {@code progress} is -1 when the service doesn't report it.
 * {@code mainArtist} is the first of several artists (stats.fm), used for stats; the card shows {@code artist}.
 */
public record Track(String title, String artist, String artwork, String service, long progress, long duration, String mainArtist) {
    public static final String STATS_FM = "stats.fm";
    public static final String LAST_FM = "Last.fm";
    public static final String LISTENBRAINZ = "ListenBrainz";
    public static final String WEB_SCROBBLER = "Web Scrobbler";
    /** Every supported service. The names are also sent with each song, 16 characters at most. */
    public static final List<String> SERVICES = List.of(STATS_FM, LAST_FM, LISTENBRAINZ, WEB_SCROBBLER);
    public static final Track EMPTY = new Track("", "", "", "", -1, 0);

    private static final long ONE_DAY_MS = 86_400_000;
    private static final List<String> ARTWORK_HOSTS = List.of(
            "lastfm.freetls.fastly.net", "lastfm-img2.akamaized.net",
            "i.scdn.co", "image-cdn-ak.spotifycdn.com", "image-cdn-fa.spotifycdn.com",
            "mzstatic.com", "cdn.stats.fm", "coverartarchive.org", "resources.tidal.com");

    /** For a single artist string (Last.fm), the whole string is the main artist. */
    public Track(String title, String artist, String artwork, String service, long progress, long duration) {
        this(title, artist, artwork, service, progress, duration, artist);
    }

    public boolean active() {
        return !title.isBlank();
    }

    public Track withProgress(long progress) {
        return new Track(title, artist, artwork, service, progress, duration, mainArtist);
    }

    /** Trims everything to safe sizes. Applied to anything that came from the network. */
    public Track sanitized() {
        String cleanArtist = clean(artist, 256), cleanMain = clean(mainArtist, 256);
        return new Track(
                clean(title, 256),
                cleanArtist,
                safeArtwork(artwork),
                SERVICES.contains(service) ? service : LAST_FM,
                Math.clamp(progress, -1L, ONE_DAY_MS),
                Math.clamp(duration, 0L, ONE_DAY_MS),
                cleanMain.isEmpty() ? cleanArtist : cleanMain);
    }

    /** Strips control characters and Minecraft's § formatting codes. */
    public static String clean(String text, int maxLength) {
        String value = text == null ? "" : text.replaceAll("[\\p{Cntrl}§]", " ").strip();
        return value.length() > maxLength ? value.substring(0, maxLength) : value;
    }

    /** Only allows HTTPS images from known music CDNs, so clients never fetch arbitrary URLs. */
    public static String safeArtwork(String url) {
        return safeUrl(url, ARTWORK_HOSTS);
    }

    /** The URL if it's plain HTTPS on one of the hosts or their subdomains, otherwise "". */
    static String safeUrl(String url, List<String> hosts) {
        if (url == null || url.length() > 2048) return "";
        try {
            URI uri = URI.create(url);
            String host = uri.getHost();
            boolean https = "https".equalsIgnoreCase(uri.getScheme());
            boolean defaultPort = uri.getPort() == -1 || uri.getPort() == 443;
            if (!https || host == null || uri.getUserInfo() != null || !defaultPort) return "";

            for (String allowed : hosts) {
                if (host.equals(allowed) || host.endsWith("." + allowed)) return url;
            }
        } catch (IllegalArgumentException ignored) {
        }
        return "";
    }
}
