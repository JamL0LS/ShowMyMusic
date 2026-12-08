package dev.listeningtags;

import static dev.listeningtags.Track.LAST_FM;
import static dev.listeningtags.Track.STATS_FM;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** Fetches the current song from stats.fm or Last.fm. */
public final class MusicApi {
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private static final String USER_AGENT = "ShowMyMusic (Minecraft mod)";
    private static final int MAX_JSON_BYTES = 256 * 1024;
    private static final long MAX_RETRY_AFTER_MS = 10 * 60 * 1000;

    /** Base URL of the Cloudflare Worker that holds the Last.fm API key, or "" if none was packaged. */
    private static final String LASTFM_GATEWAY = loadGatewayUrl();

    public static final class ServiceException extends IOException {
        public final int status;
        public final long retryAfterMillis;

        public ServiceException(int status, long retryAfterMillis) {
            super("Service returned HTTP " + status);
            this.status = status;
            this.retryAfterMillis = retryAfterMillis;
        }
    }

    public static boolean usesLastfmGateway() {
        return !LASTFM_GATEWAY.isEmpty();
    }

    /** True when Last.fm is selected and there's no gateway, so the player has to supply their own key. */
    public static boolean needsApiKey(String service) {
        return LAST_FM.equals(service) && !usesLastfmGateway();
    }

    /**
     * Last.fm stops reporting "now playing" partway through long songs when the music app doesn't send their length.
     * True while {@code last}, a Last.fm song first seen at {@code seenAt}, should still be playing by its length.
     */
    public static boolean stillPlaying(Track last, long seenAt, long now) {
        if (!last.active() || !LAST_FM.equals(last.service())) return false;
        // Unknown length: lastfmPlayStart moves seenAt to every poll that still reports the song, so this counts from
        // when Last.fm last reported it.
        return now - seenAt < (last.duration() > 0 ? last.duration() : LASTFM_UNKNOWN_HOLD_MS);
    }

    /** How long a Last.fm song whose length Last.fm doesn't know stays up after Last.fm stops reporting it. */
    public static final long LASTFM_UNKNOWN_HOLD_MS = 180_000;

    /**
     * When the current play of {@code track} started, given the last Last.fm song we saw and when its play started.
     * Still reported after a full length means it's on repeat, so a new play starts now.
     */
    public static long lastfmPlayStart(Track last, long start, Track track, long now) {
        boolean samePlay = dev.listeningtags.client.CardTransition.sameSong(last, track) && now - start < last.duration();
        return samePlay ? start : now;
    }

    public static long pollInterval(String service) {
        return STATS_FM.equals(service) ? 3000 : 10000;
    }

    public static Track fetch(String service, String profile, String apiKey) throws IOException, InterruptedException {
        if (!STATS_FM.equals(service) && usesLastfmGateway()) {
            return gateway(fetchJson(LASTFM_GATEWAY + "/v1/lastfm/" + encode(profile))).sanitized();
        }
        String url = STATS_FM.equals(service)
                ? "https://api.stats.fm/api/v1/users/" + encode(profile) + "/streams/current"
                : "https://ws.audioscrobbler.com/2.0/?method=user.getrecenttracks&limit=1&format=json"
                        + "&user=" + encode(profile) + "&api_key=" + encode(apiKey);
        JsonObject json = fetchJson(url);
        if (json.has("error")) throw new IOException(service + ": " + text(json, "message"));
        return (STATS_FM.equals(service) ? stats(json) : lastfm(json)).sanitized();
    }

    public static Track gateway(JsonObject root) {
        if (!flag(root, "active")) return Track.EMPTY;
        return new Track(text(root, "title"), text(root, "artist"), lastfmImage(text(root, "artwork")), LAST_FM, -1, number(root, "duration", 0));
    }

    public static Track stats(JsonObject root) {
        JsonObject item = object(root, "item");
        if (item == null || !flag(item, "isPlaying")) return Track.EMPTY;
        JsonObject track = object(item, "track");
        if (track == null) return Track.EMPTY;

        List<String> artists = new ArrayList<>();
        for (JsonElement artist : array(track, "artists")) artists.add(text(artist.getAsJsonObject(), "name"));
        JsonArray albums = array(track, "albums");
        String image = albums.isEmpty() ? "" : text(albums.get(0).getAsJsonObject(), "image");

        return new Track(text(track, "name"), String.join(", ", artists), image, STATS_FM,
                number(item, "progressMs", -1), number(track, "durationMs", 0), artists.isEmpty() ? "" : artists.get(0));
    }

    public static Track lastfm(JsonObject root) {
        JsonObject recent = object(root, "recenttracks");
        if (recent == null) return Track.EMPTY;

        // Last.fm returns a single object instead of an array when there is only one track.
        JsonElement tracks = recent.get("track");
        JsonObject track = null;
        if (tracks != null && tracks.isJsonObject()) track = tracks.getAsJsonObject();
        if (tracks != null && tracks.isJsonArray() && !tracks.getAsJsonArray().isEmpty()) {
            track = tracks.getAsJsonArray().get(0).getAsJsonObject();
        }
        if (track == null) return Track.EMPTY;

        // Without the nowplaying marker this is an old scrobble, not live activity.
        if (!"true".equals(text(object(track, "@attr"), "nowplaying"))) return Track.EMPTY;

        // Images are listed smallest to largest; keep the largest one that exists.
        String image = "";
        for (JsonElement entry : array(track, "image")) {
            String candidate = text(entry.getAsJsonObject(), "#text");
            if (!candidate.isBlank()) image = lastfmImage(candidate);
        }

        JsonElement artist = track.get("artist");
        String artistName = "";
        if (artist != null) artistName = artist.isJsonObject() ? text(artist.getAsJsonObject(), "#text") : artist.getAsString();

        return new Track(text(track, "name"), artistName, image, LAST_FM, -1, 0);
    }

    /** Downloads at most {@code limit} bytes, failing on non-200 responses or anything larger. */
    public static byte[] download(String url, int limit) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(12))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        HttpResponse<InputStream> response = HTTP.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                String retryAfter = response.headers().firstValue("Retry-After").orElse(null);
                throw new ServiceException(response.statusCode(), retryAfterMillis(retryAfter, System.currentTimeMillis()));
            }
            byte[] bytes = body.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("Response exceeds size limit");
            return bytes;
        }
    }

    /** Parses a Retry-After header (seconds or an HTTP date), capped at ten minutes. */
    public static long retryAfterMillis(String value, long now) {
        if (value == null || value.length() > 128) return 0;
        try {
            return Math.clamp(Long.parseLong(value.strip()), 0, MAX_RETRY_AFTER_MS / 1000) * 1000;
        } catch (NumberFormatException notSeconds) {
            try {
                long date = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
                return Math.clamp(date - now, 0, MAX_RETRY_AFTER_MS);
            } catch (Exception invalid) {
                return 0;
            }
        }
    }

    private static String loadGatewayUrl() {
        try (InputStream input = MusicApi.class.getResourceAsStream("/showmymusic-service.properties")) {
            if (input == null) return "";
            Properties properties = new Properties();
            properties.load(input);
            String url = properties.getProperty("lastfmGatewayUrl", "").strip().replaceAll("/+$", "");
            if (url.isEmpty()) return "";

            URI uri = URI.create(url);
            boolean plainHttpsUrl = "https".equals(uri.getScheme()) && uri.getHost() != null
                    && uri.getUserInfo() == null && uri.getQuery() == null && uri.getFragment() == null;
            return plainHttpsUrl ? url : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    private static JsonObject fetchJson(String url) throws IOException, InterruptedException {
        String body = new String(download(url, MAX_JSON_BYTES), StandardCharsets.UTF_8);
        return JsonParser.parseString(body).getAsJsonObject();
    }

    /** Last.fm's grey star, sent instead of a cover when it has none for the track. */
    private static final String LASTFM_NO_COVER = "2a96cbd8b46e442fc41c2b86b821562f";

    /**
     * Last.fm sometimes links covers on lastfm-img.freetls.fastly.net, which 404s; the same path works on
     * lastfm.freetls.fastly.net. Its "no cover" star becomes no artwork, so the card shows its own placeholder.
     */
    static String lastfmImage(String url) {
        if (url.contains(LASTFM_NO_COVER)) return "";
        return url.replace("://lastfm-img.freetls.fastly.net/", "://lastfm.freetls.fastly.net/");
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static JsonObject object(JsonObject json, String key) {
        return json.has(key) && json.get(key).isJsonObject() ? json.getAsJsonObject(key) : null;
    }

    private static JsonArray array(JsonObject json, String key) {
        return json.has(key) && json.get(key).isJsonArray() ? json.getAsJsonArray(key) : new JsonArray();
    }

    private static boolean flag(JsonObject json, String key) {
        return json.has(key) && json.get(key).getAsBoolean();
    }

    private static String text(JsonObject json, String key) {
        return json != null && json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : "";
    }

    private static long number(JsonObject json, String key, long fallback) {
        return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsLong() : fallback;
    }
}
