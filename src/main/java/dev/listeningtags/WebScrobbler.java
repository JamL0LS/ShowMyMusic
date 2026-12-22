package dev.listeningtags;

import static dev.listeningtags.MusicApi.number;
import static dev.listeningtags.MusicApi.object;
import static dev.listeningtags.MusicApi.text;
import static dev.listeningtags.Track.WEB_SCROBBLER;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Listens on this computer for the Web Scrobbler browser extension's webhook, which posts every song it sees.
 * Any website the player visits can reach the port too, so only extensions (and local programs) are let in.
 */
public final class WebScrobbler {
    private static final int PORT = Integer.getInteger("showmymusic.testPort", 27177);
    public static final String ADDRESS = "http://localhost:" + PORT;
    private static final int MAX_BODY_BYTES = 1024 * 1024; // a scrobble from the offline cache holds dozens of songs
    /** The extension says nothing when a tab is closed or the music runs out, so songs expire on their own. */
    private static final long AFTER_END_MS = 5000, UNKNOWN_LENGTH_MS = 10 * 60_000;
    private static final ExecutorService HANDLERS = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "ListeningTags-webhook");
        thread.setDaemon(true);
        return thread;
    });

    /** Run when an event may have changed what's playing. Called on a listener thread. */
    public static volatile Runnable onChange = () -> {};

    private static HttpServer server;
    /** The last song; its progress is the position when it arrived. */
    private static Track song = Track.EMPTY;
    private static long receivedAt, newestTime;
    /** The browser tab the last song came from, or 0 if unknown. */
    private static long songTab;
    private static boolean playing;

    /** Opens the port if it isn't open yet. */
    public static void listen() throws IOException {
        try {
            listen(PORT);
        } catch (IOException e) {
            throw new IOException("Port " + PORT + " is taken by another program", e);
        }
    }

    /** Returns the port listened on, which differs from {@code port} when that is 0. */
    static synchronized int listen(int port) throws IOException {
        if (server == null) {
            // Seconds a client gets to send its whole request. The JDK reads this once, before its first server.
            System.setProperty("sun.net.httpserver.maxReqTime", "5");
            // IPv4 only: browsers that try ::1 for localhost first fall back to this, and Java in Minecraft may lack IPv6.
            HttpServer opened = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
            opened.createContext("/", WebScrobbler::handle);
            opened.setExecutor(HANDLERS);
            // The server's own thread is a daemon only if a daemon starts it.
            Thread starter = new Thread(opened::start);
            starter.setDaemon(true);
            starter.start();
            try {
                starter.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            song = Track.EMPTY;
            playing = false;
            newestTime = 0;
            songTab = 0;
            server = opened;
        }
        return server.getAddress().getPort();
    }

    public static synchronized void close() {
        if (server != null) server.stop(0);
        server = null;
    }

    private static void handle(HttpExchange exchange) throws IOException {
        boolean changed = false;
        try (exchange) {
            String origin = exchange.getRequestHeaders().getFirst("Origin");
            if (origin != null) {
                // Websites send their address or "null"; only extensions get in.
                if (!origin.matches("(chrome|moz|safari-web)-extension://.+")) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                exchange.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
                exchange.getResponseHeaders().set("Access-Control-Allow-Methods", "POST");
                exchange.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
            }
            if (exchange.getRequestMethod().equals("POST")) {
                byte[] body = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
                if (body.length > MAX_BODY_BYTES) {
                    exchange.sendResponseHeaders(413, -1);
                    return;
                }
                changed = receive(new String(body, StandardCharsets.UTF_8), System.currentTimeMillis());
            }
            // The extension reports an error for anything but 200.
            exchange.sendResponseHeaders(200, -1);
        }
        if (changed) onChange.run();
    }

    /** Takes in one webhook request. Returns false if it changes nothing. */
    static synchronized boolean receive(String body, long now) {
        try {
            JsonObject root = JsonParser.parseString(body).getAsJsonObject();
            String event = text(root, "eventName");
            boolean play = event.equals("nowplaying") || event.equals("resumedplaying");
            // "scrobble" can come from the extension's offline cache and "loved" isn't about playback.
            if (!play && !event.equals("paused")) return false;
            // Requests can arrive out of order. Versions before 3.3.0 send no time.
            long time = number(root, "time", 0);
            if (time > 0 && time < newestTime) return false;
            JsonObject json = object(object(root, "data"), "song");
            long tab = json == null ? 0 : number(json, "controllerTabId", 0);
            // "nowplaying" can arrive for a song paused while the extension was still looking it up.
            JsonObject parsed = object(json, "parsed");
            boolean starts = play && !(event.equals("nowplaying") && parsed != null && "false".equals(text(parsed, "isPlaying")));
            // Pausing something in another tab leaves the song that is playing alone.
            if (!starts && playing && tab != 0 && songTab != 0 && tab != songTab) return false;
            if (play) {
                Track track = track(json).sanitized();
                if (!track.active()) return false;
                song = track;
                songTab = tab;
                receivedAt = now;
            }
            newestTime = Math.max(newestTime, time);
            playing = starts;
            return true;
        } catch (RuntimeException | StackOverflowError broken) {
            return false;
        }
    }

    private static Track track(JsonObject json) {
        JsonObject parsed = object(json, "parsed"), processed = object(json, "processed"), metadata = object(json, "metadata");
        String artwork = Track.safeArtwork(MusicApi.lastfmImage(text(metadata, "trackArtUrl")));
        if (artwork.isEmpty()) artwork = text(parsed, "trackArt");
        String title = text(processed, "track"), artist = text(processed, "artist");
        long duration = millis(processed, "duration");
        return new Track(title.isEmpty() ? text(parsed, "track") : title, artist.isEmpty() ? text(parsed, "artist") : artist,
                artwork, WEB_SCROBBLER, millis(parsed, "currentTime"), duration > 0 ? duration : Math.max(0, millis(parsed, "duration")));
    }

    /** A time the extension gives in seconds, or -1 if it's missing. */
    private static long millis(JsonObject json, String key) {
        return json != null && json.has(key) && json.get(key).isJsonPrimitive() ? (long) (json.get(key).getAsDouble() * 1000) : -1;
    }

    static synchronized String rememberedTitle() {
        return song.title();
    }

    /** What's playing at {@code now}, with the position moved on since the last event. */
    static synchronized Track current(long now) {
        if (!playing || !song.active()) return Track.EMPTY;
        long passed = now - receivedAt, position = song.progress() + passed;
        if (song.duration() == 0) return passed > UNKNOWN_LENGTH_MS ? Track.EMPTY : song.withProgress(-1);
        // Without a position, count the song's length from when it arrived.
        if ((song.progress() < 0 ? passed : position) > song.duration() + AFTER_END_MS) return Track.EMPTY;
        return song.withProgress(song.progress() < 0 ? -1 : Math.min(song.duration(), position));
    }
}
