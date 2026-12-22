package dev.listeningtags;

import com.google.gson.JsonParser;
import dev.listeningtags.client.CardPainter;
import dev.listeningtags.client.CardAssets;
import dev.listeningtags.client.CardSway;
import dev.listeningtags.client.Settings;
import dev.listeningtags.client.CardTransition;
import dev.listeningtags.client.ClippedText;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import javax.imageio.ImageIO;

public final class SelfTest {
    private static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private static boolean samePixels(BufferedImage a, BufferedImage b) {
        return java.util.Arrays.equals(a.getRGB(0, 0, 104, 104, null, 0, 104), b.getRGB(0, 0, 104, 104, null, 0, 104));
    }
    public static void main(String[] args) throws Exception {
        var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), net.minecraft.core.RegistryAccess.EMPTY);
        var original = new ListeningTags.SongPacket(java.util.UUID.randomUUID(), new Track("Wire song", "A, B", "", "stats.fm", 1200, 5000, "A"));
        ListeningTags.SongPacket.CODEC.encode(buffer, original);
        check(ListeningTags.SongPacket.CODEC.decode(buffer).equals(original), "multiplayer packet round trip");
        buffer.release();
        String stats = "{\"item\":{\"isPlaying\":true,\"progressMs\":34395,\"track\":{\"name\":\"Mona Lisa - Maybe Mashup\",\"durationMs\":258102,\"artists\":[{\"name\":\"Porter Robinson\"},{\"name\":\"G Jones\"}],\"albums\":[{\"image\":\"https://i.scdn.co/image/example\"}]}}}";
        Track track = MusicApi.stats(JsonParser.parseString(stats).getAsJsonObject());
        check(track.title().equals("Mona Lisa - Maybe Mashup"), "stats.fm title");
        check(track.artist().equals("Porter Robinson, G Jones") && track.progress() == 34395, "stats.fm artists/timing");
        check(track.mainArtist().equals("Porter Robinson") && track.sanitized().mainArtist().equals("Porter Robinson"), "stats.fm main artist");
        check(!MusicApi.stats(JsonParser.parseString("{\"item\":null}").getAsJsonObject()).active(), "offline profile");
        check(!MusicApi.stats(JsonParser.parseString(stats.replace("true", "false")).getAsJsonObject()).active(), "paused activity");
        Track gateway = MusicApi.gateway(JsonParser.parseString("{\"active\":true,\"title\":\"Shared lookup\",\"artist\":\"Artist\",\"artwork\":\"\"}").getAsJsonObject());
        check(gateway.active() && gateway.title().equals("Shared lookup"), "username-only gateway parsing");
        check(!MusicApi.gateway(JsonParser.parseString("{\"active\":false}").getAsJsonObject()).active(), "gateway offline activity");
        check(MusicApi.gateway(JsonParser.parseString("{\"active\":true,\"title\":\"T\",\"duration\":258000}").getAsJsonObject()).duration() == 258000, "gateway duration");
        Track gatewayArt = MusicApi.gateway(JsonParser.parseString("{\"active\":true,\"title\":\"T\",\"artwork\":\"https://lastfm-img.freetls.fastly.net/i/u/300x300/a.png\"}").getAsJsonObject()).sanitized();
        check(gatewayArt.artwork().equals("https://lastfm.freetls.fastly.net/i/u/300x300/a.png"), "dead Last.fm image host is rewritten");
        Track longSong = new Track("Long", "Artist", "", "Last.fm", -1, 600_000);
        check(MusicApi.stillPlaying(longSong, 0, 300_000) && !MusicApi.stillPlaying(longSong, 0, 600_000),
                "a long Last.fm song is kept until its length has passed when Last.fm drops it early");
        Track repeat = new Track("Loop", "Artist", "", "Last.fm", -1, 240_000);
        long secondPlay = MusicApi.lastfmPlayStart(repeat, 0, repeat, 250_000); // still playing after one full length: it's on repeat
        check(MusicApi.stillPlaying(repeat, secondPlay, 360_000), "a Last.fm song on repeat is kept through its second play");
        Track unknown = new Track("Unknown", "Artist", "", "Last.fm", -1, 0);
        long lastSeen = MusicApi.lastfmPlayStart(unknown, 0, unknown, 400_000); // each poll that still reports it moves this up
        check(lastSeen == 400_000 && MusicApi.stillPlaying(unknown, lastSeen, 400_000 + MusicApi.LASTFM_UNKNOWN_HOLD_MS - 1)
                && !MusicApi.stillPlaying(unknown, lastSeen, 400_000 + MusicApi.LASTFM_UNKNOWN_HOLD_MS),
                "a Last.fm song of unknown length is kept for a while after Last.fm last reported it");
        check(!MusicApi.stillPlaying(new Track("S", "A", "", "stats.fm", 10, 600_000), 0, 1000), "only Last.fm songs are kept");
        check(MusicApi.keepThroughFailure(2, Track.EMPTY, 0, 1000) && !MusicApi.keepThroughFailure(3, Track.EMPTY, 0, 1000)
                && MusicApi.keepThroughFailure(5, longSong, 0, 300_000), "failed lookups keep the card for two failures, or while a Last.fm song still plays");
        check(MusicApi.uncachedRetry("https://lastfm.freetls.fastly.net/i/u/300x300/a.jpg").startsWith("https://lastfm.freetls.fastly.net/i/u/300x300/a.jpg?")
                && MusicApi.uncachedRetry("https://lastfm.freetls.fastly.net/i/u/a.jpg?1").isEmpty()
                && MusicApi.uncachedRetry("https://i.scdn.co/image/a").isEmpty(), "a Last.fm cover 404 is retried once with a query string");
        check(MusicApi.lastfmImage("https://lastfm.freetls.fastly.net/i/u/300x300/2a96cbd8b46e442fc41c2b86b821562f.png").isEmpty(), "Last.fm's no-cover star is treated as no artwork");
        check(Track.safeArtwork("https://i.scdn.co.evil.test/image").isEmpty(), "artwork host boundary");
        check(Track.safeArtwork("https://127.0.0.1/image").isEmpty(), "local address rejected");
        check(Track.safeArtwork("https://i.scdn.co:444/image").isEmpty(), "nonstandard port rejected");
        check(Track.clean("a\nb§c",256).equals("a b c"), "control and formatting removed");
        check(Settings.profileName("https://stats.fm/hosps", "stats.fm").equals("hosps"), "stats profile URL");
        check(Settings.profileName("https://www.last.fm/user/example", "Last.fm").equals("example"), "Last.fm profile URL");
        for (String link : new String[]{"stats.fm/example", "Stats.fm/example/", "https://stats.fm/user/example", "example"})
            check(Settings.profileName(link, "stats.fm").equals("example"), "stats.fm profile link " + link);
        for (String link : new String[]{"last.fm/user/example", "www.last.fm/user/example", "https://www.last.fm/de/user/example/library", "example"})
            check(Settings.profileName(link, "Last.fm").equals("example"), "Last.fm profile link " + link);
        for (String link : new String[]{"last.fm/music/Artist", "stats.fm/example", "https://last.fm.evil.test/user/example", "https://last.fm", "my name/x", "/", "my name"}) {
            String reason = "";
            try { Settings.profileName(link, "Last.fm"); } catch (IllegalArgumentException rejected) { reason = rejected.getMessage(); }
            check(reason.startsWith("Use a ") || reason.startsWith("Enter your "), "not a Last.fm profile, with a readable reason: " + link);
        }
        for (String name : new String[]{"example", "my name", "a/b", "J\u00fcrgen+1", "50%"}) {
            check(Settings.profileName(Settings.profileLink(name, "ListenBrainz"), "ListenBrainz").equals(name), "ListenBrainz link round trip: " + name);
            if (!name.contains("/")) check(Settings.profileName(name, "ListenBrainz").equals(name), "ListenBrainz username: " + name);
        }
        for (String link : new String[]{"listenbrainz.org/user/my name/", "https://listenbrainz.org/user/my%20name/stats"})
            check(Settings.profileName(link, "ListenBrainz").equals("my name"), "ListenBrainz profile link " + link);
        for (String service : Track.SERVICES)
            check(Settings.profileName(Settings.profileLink("example", service), service).equals("example"), "profile link round trip: " + service);
        listenBrainzCheck();
        downloadCheck();
        walkedPastCheck();
        check(CardPainter.scroll(100, 0) == 0 && CardPainter.scroll(100, 3) > 0, "marquee movement and pause");
        BufferedImage cover = new BufferedImage(104,104,BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = cover.createGraphics(); g.setColor(new Color(190,25,65)); g.fillRect(0,0,104,104); g.setColor(Color.WHITE); g.fillRect(0,0,20,20); g.dispose();
        check(CardPainter.dominant(cover) == 0xbe1941, "dominant color is modal, not average");
        // A dark background covering 70% of the cover, with a blue subject in many shades: the card should be blue.
        BufferedImage moody = new BufferedImage(104,104,BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 104; y++) for (int x = 0; x < 104; x++) moody.setRGB(x, y, x < 73 ? 0xff1c1c1c : 0xff000000 | (20 + y / 4) << 16 | (60 + y) << 8 | (200 + y / 3));
        int moodyColor = CardPainter.dominant(moody);
        check((moodyColor & 255) > 150 && (moodyColor >> 16 & 255) < 80, "colorful subject beats a flat dark background");
        BufferedImage grey = new BufferedImage(104,104,BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 104; y++) for (int x = 0; x < 104; x++) grey.setRGB(x, y, x < 101 ? 0xff808080 : 0xffff0000);
        check(CardPainter.dominant(grey) == 0x808080, "mostly grey cover stays grey");
        for (int y = 0; y < 104; y++) for (int x = 95; x < 104; x++) grey.setRGB(x, y, 0xffff0000);
        check(CardPainter.dominant(grey) == 0xff0000, "small bit of color beats a grey cover");
        BufferedImage two = new BufferedImage(104,104,BufferedImage.TYPE_INT_ARGB);
        Graphics2D twoPaint = two.createGraphics();
        twoPaint.setColor(Color.RED); twoPaint.fillRect(0,0,104,104);
        twoPaint.setColor(Color.BLUE); twoPaint.fillRect(0,0,104,30);
        check(java.util.Arrays.equals(CardPainter.dominantPair(two), new int[] {0xff0000, 0x0000ff}), "a two-hue cover gives both colors");
        twoPaint.setColor(Color.RED); twoPaint.fillRect(0,0,104,104);
        check(java.util.Arrays.equals(CardPainter.dominantPair(two), new int[] {0xff0000, 0xff0000}), "a one-hue cover gives the same color twice");
        twoPaint.setColor(Color.BLUE); twoPaint.fillRect(0,0,104,4);
        twoPaint.dispose();
        check(CardPainter.dominantPair(two)[1] == 0xff0000, "a second hue under 5% is ignored");
        BufferedImage disc = CardPainter.disc("Song", "Artist");
        check(disc.getWidth() == 104 && disc.getHeight() == 104 && samePixels(disc, CardPainter.disc("Song", "Artist")),
                "the same song always gets the same disc");
        check(!samePixels(disc, CardPainter.disc("Song", "Other artist")) && !samePixels(disc, CardPainter.disc("Other song", "Artist")),
                "another song gets another disc");
        for (int i = 0; i < 500; i++) {
            int[] label = CardPainter.dominantPair(CardPainter.disc("Song " + i, "Artist"));
            check(label[0] != label[1], "every disc gives the card two colors, song " + i);
        }
        check(CardPainter.fade(new int[] {0xff0000, 0x0000ff}, new int[] {0x00ff00, 0x00ff00}, 0, 0.5f) == 0x800080
                && CardPainter.fade(new int[] {0xff0000, 0x0000ff}, new int[] {0x00ff00, 0xffffff}, 1, 1) == 0xffffff
                && CardPainter.fade(new int[] {0xff0000, 0xff0000}, new int[] {0x0000ff, 0x0000ff}, 0.5f, 0)
                        == CardPainter.mix(0xff0000, 0x0000ff, CardPainter.gradient(0.5f, 0)), "two-color cards still sweep to the next song");
        check(CardPainter.mix(0xff0000, 0x0000ff, 0.5f) == 0x800080, "background color interpolation");
        check(CardPainter.gradient(0, 0) == 0 && CardPainter.gradient(1, 1) == 1, "gradient endpoints");
        check(CardPainter.gradient(0.5f, 0) > CardPainter.gradient(0.5f, 1), "soft color sweep");
        check(MusicApi.retryAfterMillis("30", 0) == 30000, "honor Retry-After seconds");
        check(MusicApi.retryAfterMillis("Thu, 26 Nov 2026 07:31:00 GMT", java.time.Instant.parse("2026-11-26T07:30:00Z").toEpochMilli()) == 60000, "honor Retry-After date");
        check(MusicApi.retryAfterMillis("bad header",0) == 0 && MusicApi.retryAfterMillis("999999",0)==600000, "bounded retry headers");
        statsCheck();
        transitionCheck(track);
        progressCheck(track);
        check(CardPainter.popupSlide(0, false) == 0 && CardPainter.popupSlide(225, false) == 0.5f
                && CardPainter.popupSlide(450, false) == 1, "popup slides in");
        check(CardPainter.popupSlide(10450, false) == 1 && CardPainter.popupSlide(10675, false) == 0.5f
                && CardPainter.popupSlide(10900, false) == 0, "popup holds for ten seconds and slides out");
        check(CardPainter.popupSlide(225, true) == 0.5f && CardPainter.popupSlide(60000, true) == 1,
                "always-show popup slides in and stays visible past the normal timeout");
        clipCheck();
        webScrobblerCheck();
        float card = 40;
        check(CardPainter.popupTop(300, card, 0) == 8 && CardPainter.popupTop(300, card, 100) == 300 - card - 8, "popup stays inside the screen");
        check(Math.abs(CardPainter.popupPosition(300, card, CardPainter.popupTop(300, card, 37)) - 37) < 0.01f, "popup position round trip");
        check(CardPainter.popupPosition(300, card, -500) == 0 && CardPainter.popupPosition(300, card, 5000) == 100, "dragging can't push the popup off screen");
        check(CardPainter.popupWidth(1000, 0) < CardPainter.popupWidth(1000, 1) && CardPainter.popupWidth(1000, 2) > CardPainter.popupWidth(1000, 1), "popup sizes");
        CardTransition crouch = new CardTransition();
        check(crouch.smoothHeight(2.65f, 0) == 2.65f, "first height is used as-is");
        float mid = crouch.smoothHeight(2.35f, 80);
        check(mid < 2.65f && mid > 2.35f, "crouching eases the card down instead of jumping");
        check(Math.abs(crouch.smoothHeight(2.35f, 1000) - 2.35f) < 0.001f, "card settles at the crouched height");
        if (args.length > 0 && args[0].equals("gateway-live")) {
            check(MusicApi.usesLastfmGateway(), "gateway URL is packaged");
            var properties = new java.util.Properties();
            try (var input = MusicApi.class.getResourceAsStream("/showmymusic-service.properties")) { properties.load(input); }
            String base = properties.getProperty("lastfmGatewayUrl");
            var health = JsonParser.parseString(new String(MusicApi.download(base + "/health", 4096), java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
            check(health.get("configured").getAsBoolean(), "live gateway has its private secret");
            try {
                Track result = MusicApi.fetch("Last.fm", "rj");
                System.out.println("Live username-only Last.fm lookup succeeded; playing=" + result.active());
            } catch (java.io.IOException error) {
                if (!error.getMessage().contains("HTTP 503")) throw error;
                System.out.println("Live gateway is reachable and configured; Last.fm recent tracks is temporarily unavailable (503).");
            }
        }
        if (args.length > 0 && args[0].equals("live")) {
            Track live = MusicApi.fetch(args.length > 2 ? args[2] : "stats.fm", args.length > 1 ? args[1] : "example");
            check(live.active(), "live profile is currently playing");
            BufferedImage art = CardAssets.readArt(MusicApi.download(live.artwork(),4194304));
            check(art.getWidth() == 104, "live album image decoded");
            System.out.println("Live " + live.service() + " verified: " + live.title() + " / " + live.artist());
        }
        //#if MC >= 26.1
        legacyImportCheck();
        //#endif
        cardChecks();
        swayCheck();
        glideCheck();
        repeatCheck();
        motionCheck();
        System.out.println("All listening, privacy, parser, color and marquee checks passed.");
    }
    private static void listenBrainzCheck() {
        String id = "bf9e91ea-8029-4a04-a26a-224e00a83266", json = "{\"payload\":{\"count\":1,\"playing_now\":true,\"listens\":[{\"playing_now\":true,\"track_metadata\":"
                + "{\"artist_name\":\"Rick Astley\",\"track_name\":\"Never Gonna Give You Up\",\"additional_info\":{\"duration_ms\":222000,\"release_mbid\":\"" + id + "\"}}}]}}";
        Track song = listenBrainz(json);
        check(song.title().equals("Never Gonna Give You Up") && song.artist().equals("Rick Astley") && song.progress() == -1 && song.duration() == 222_000, "ListenBrainz song");
        check(song.service().equals("ListenBrainz") && song.artwork().equals("https://coverartarchive.org/release/" + id + "/front-250"), "ListenBrainz service and cover");
        check(listenBrainz(json.replace("duration_ms\":222000", "duration\":222")).duration() == 222_000, "ListenBrainz length in seconds");
        check(listenBrainz(json.replace("release_mbid", "release_group_mbid")).artwork().equals("https://coverartarchive.org/release-group/" + id + "/front-250"), "ListenBrainz cover from the release group");
        check(listenBrainz(json.replace(id, "../../evil")).artwork().isEmpty(), "ListenBrainz album ID is checked");
        Track bare = listenBrainz("{\"payload\":{\"listens\":[{\"track_metadata\":{\"artist_name\":\"A\",\"track_name\":\"T\"}}]}}");
        check(bare.active() && bare.duration() == 0 && bare.artwork().isEmpty(), "ListenBrainz song without length or album");
        check(!listenBrainz("{\"payload\":{\"count\":0,\"listens\":[]}}").active(), "ListenBrainz with nothing playing");
        check(!MusicApi.stillPlaying(song, 0, 1000), "ListenBrainz keeps the song itself, so an empty answer means it stopped");
        check(MusicApi.keepThroughFailure(5, song, 0, 221_000) && !MusicApi.keepThroughFailure(5, song, 0, 222_000), "failed lookups keep a ListenBrainz song until it would have ended");
        String cover = song.artwork(), file = "archive.org/download/mbid-x/mbid-x-1_thumb250.jpg";
        check(MusicApi.redirect(cover, "https://" + file).equals("https://" + file) && MusicApi.redirect(cover, "//" + file).equals("https://" + file), "cover redirect to archive.org");
        check(MusicApi.redirect("https://" + file, "https://ia801.us.archive.org/1/x.jpg").equals("https://ia801.us.archive.org/1/x.jpg"), "archive.org redirect to one of its servers");
        for (String bad : new String[]{"https://archive.org.evil.test/x", "http://127.0.0.1/x", "https://evil.test/x", "", "::"})
            check(MusicApi.redirect(cover, bad).isEmpty(), "redirect not followed: " + bad);
        check(Track.safeArtwork("https://archive.org/download/anything/x.jpg").isEmpty(), "players can't send archive.org uploads as covers");
        check(new Track("T", "A", "", "Something else", -1, 0).sanitized().service().equals("Last.fm"), "unknown services count as Last.fm");
    }
    private static Track listenBrainz(String json) { return MusicApi.listenBrainz(JsonParser.parseString(json).getAsJsonObject()).sanitized(); }
    /** A reply that stops halfway must end in an error, not hang: the mod never polls again while a lookup is running. */
    private static void downloadCheck() throws Exception {
        try (var server = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            Thread stalls = new Thread(() -> {
                try (var socket = server.accept()) {
                    socket.getInputStream().read(new byte[4096]);
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n{".getBytes());
                    socket.getOutputStream().flush();
                    Thread.sleep(60_000);
                } catch (java.io.IOException | InterruptedException ignored) {}
            });
            stalls.setDaemon(true);
            stalls.start();
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/";
            var lookup = java.util.concurrent.CompletableFuture.supplyAsync(() -> downloadError(url));
            check(lookup.get(20, java.util.concurrent.TimeUnit.SECONDS).equals("Could not reach the service"), "a stalled reply times out");
        }
        try (var server = new java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())) {
            Thread page = new Thread(() -> {
                try (var socket = server.accept()) {
                    socket.getInputStream().read(new byte[4096]);
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 21\r\n\r\n<!DOCTYPE html><html>".getBytes());
                } catch (java.io.IOException ignored) {}
            });
            page.setDaemon(true);
            page.start();
            String reason = "";
            try { MusicApi.fetchJson("http://127.0.0.1:" + server.getLocalPort() + "/"); }
            catch (java.io.IOException e) { reason = e.getMessage(); }
            check(reason.equals("The service is limiting lookups right now"), "a web page instead of JSON gives a readable reason: " + reason);
        }
        check(downloadError("http://127.0.0.1:1/").equals("Could not reach the service"), "no connection gives a readable reason, not null");
    }
    private static String downloadError(String url) {
        try { MusicApi.download(url, 1000, 1, 0); return "no error"; } catch (Exception e) { return String.valueOf(e.getMessage()); }
    }
    /** A song whose position isn't reported (like Last.fm). */
    private static Track song(String title, String artist, long duration) { return new Track(title, artist, "", "Last.fm", -1, duration); }
    /** A stats.fm song at a known position. */
    private static Track at(Track song, long progress) { return new Track(song.title(), song.artist(), "", "stats.fm", progress, song.duration()); }
    private static void statsCheck() {
        long day = PlayerStats.DAY_MS, t0 = 20_000 * day;
        PlayerStats p = new PlayerStats();
        Track a = song("A", "Artist", 100_000);
        p.heard(a, t0, 0);
        p.heard(a, t0 + 20_000, 10_000);
        check(p.recent.isEmpty(), "not in recent songs before 30 s heard");
        p.heard(a, t0 + 30_000, 30_000);
        p.heard(a, t0 + 40_000, 40_000);
        check(p.totalPlays == 0 && p.totalMs == 40_000 && p.recent.size() == 1, "in recent songs after 30 s, no Last.fm play before half heard");
        p.heard(a, t0 + 50_000, 50_000);
        check(p.totalPlays == 1 && p.recent.size() == 1 && p.recent.peekFirst().started() == t0, "Last.fm play counts at half the song, listed once");
        check(p.changes == 2, "one change notice for joining recent songs and one for the play");
        p.heard(a, t0 + 200_000, 200_000);
        check(p.totalMs == 80_000, "gaps capped at 30 s");
        for (long t = 210_000; t <= 270_000; t += 10_000) p.heard(a, t0 + t, t);
        check(p.totalPlays == 2 && p.recent.size() == 2, "a song on repeat counts again after another full length");
        p.heard(a, t0 + 600_000, 270_000);
        check(p.totalMs == 480_000, "paused singleplayer (no ticks) counts the whole gap");
        p.stopped();
        p.heard(a, t0 + 620_000, 620_000);
        check(p.totalMs == 480_000, "music stopping resets the gap clock");
        PlayerStats fourMinutes = new PlayerStats();
        Track epic = song("Epic", "Artist", 600_000);
        for (long t = 0; t <= 230_000; t += 10_000) fourMinutes.heard(epic, t0 + t, t);
        check(fourMinutes.totalPlays == 0, "a long Last.fm song isn't counted before 4 minutes");
        fourMinutes.heard(epic, t0 + 240_000, 240_000);
        check(fourMinutes.totalPlays == 1, "a long Last.fm song counts after 4 minutes");

        PlayerStats skip = new PlayerStats();
        for (long t = 0; t <= 30_000; t += 10_000) skip.heard(a, t0 + t, t);
        skip.heard(song("B", "Artist", 100_000), t0 + 40_000, 40_000);
        for (long t = 50_000; t <= 80_000; t += 10_000) skip.heard(a, t0 + t, t);
        check(skip.totalPlays == 0 && skip.totalMs == 80_000, "skips never count, even coming back to the song");
        check(skip.recent.size() == 2 && skip.recent.peekLast().title().equals("A"), "a skipped song heard for 30 s is still in recent songs");
        PlayerStats shortSong = new PlayerStats();
        for (long t = 0; t <= 20_000; t += 10_000) shortSong.heard(song("Short", "Artist", 20_000), t0 + t, t);
        check(shortSong.totalPlays == 1 && shortSong.recent.size() == 1, "a full play of a short song is in recent songs");

        PlayerStats paused = new PlayerStats();
        Track longSong = song("Long", "Artist", 240_000);
        for (long t = 0; t <= 100_000; t += 10_000) paused.heard(longSong, t0 + t, t);
        paused.stopped();
        for (long t = 110_000; t <= 120_000; t += 10_000) paused.heard(longSong, t0 + t, t);
        check(paused.totalPlays == 0, "paused song not counted before half heard");
        paused.heard(longSong, t0 + 130_000, 130_000);
        check(paused.totalPlays == 1 && paused.recent.size() == 1, "pausing keeps what was heard of the song");

        PlayerStats lateSwitch = new PlayerStats();
        Track twoHundred = song("A", "Artist", 200_000);
        for (long t = 0; t <= 80_000; t += 10_000) lateSwitch.heard(twoHundred, t0 + t, t);
        check(lateSwitch.totalPlays == 0, "not counted before half heard");
        lateSwitch.heard(song("Next", "Artist", 100_000), t0 + 110_000, 110_000);
        check(lateSwitch.totalPlays == 1 && lateSwitch.recent.peekFirst().title().equals("A"), "the gap before the next song counts for the old song");

        Track threeMinutes = song("Three", "Artist", 180_000);
        PlayerStats outage = new PlayerStats();
        for (long t = 0; t <= 60_000; t += 3_000) outage.heard(at(threeMinutes, t), t0 + t, t);
        outage.stopped(); // the client couldn't reach stats.fm for a minute
        for (long t = 120_000; t <= 162_000; t += 3_000) outage.heard(at(threeMinutes, t), t0 + t, t);
        check(outage.totalPlays == 1 && outage.totalMs == 162_000, "time the song kept playing while the client couldn't poll still counts");

        PlayerStats pausedKnown = new PlayerStats();
        for (long t = 0; t <= 60_000; t += 3_000) pausedKnown.heard(at(threeMinutes, t), t0 + t, t);
        pausedKnown.stopped();
        pausedKnown.heard(at(threeMinutes, 60_000), t0 + 600_000, 600_000);
        check(pausedKnown.totalMs == 60_000, "a pause adds no listening time when the position is known");

        PlayerStats seek = new PlayerStats();
        for (long t = 0; t <= 30_000; t += 3_000) seek.heard(at(threeMinutes, t), t0 + t, t);
        seek.heard(at(threeMinutes, 170_000), t0 + 33_000, 33_000);
        check(seek.totalPlays == 0 && seek.totalMs == 33_000, "skipping ahead only adds the real time that passed");

        PlayerStats boundary = new PlayerStats();
        Track hundred = song("Hundred", "Artist", 100_000);
        for (long t = 0; t <= 84_000; t += 3_000) boundary.heard(at(hundred, t), t0 + t, t);
        boundary.stopped(); // stats.fm reports nothing playing between songs
        boundary.heard(at(song("After", "Artist", 100_000), 0), t0 + 105_000, 105_000);
        check(boundary.totalPlays == 1, "the rest of the old song counts after a gap between songs");

        PlayerStats ties = new PlayerStats();
        ties.play(song("One", "First", 1), t0);
        ties.play(song("Two", "Second", 1), t0);
        check(ties.summary(7, t0).topArtist().equals("Second") && ties.summary(0, t0).topArtist().equals("Second"), "artist ties go to the most recent");

        PlayerStats fallback = new PlayerStats();
        Track noLength = new Track("L", "Artist", "", "Last.fm", -1, 0);
        for (long t = 0; t <= 300_000; t += 10_000) fallback.heard(noLength, t0 + t, t);
        check(fallback.totalPlays == 1, "unknown length counts once after 60 s");
        PlayerStats missing = new PlayerStats();
        for (long t = 0; t <= 360_000; t += 10_000) missing.heard(song("Six", "Artist", t == 100_000 ? 0 : 360_000), t0 + t, t);
        check(missing.totalPlays == 1, "a length missing from one answer doesn't count the play twice");
        PlayerStats fake = new PlayerStats();
        for (long t = 0; t <= 600_000; t += 1000) fake.heard(new Track("Fake " + t, "Artist", "", "stats.fm", 0, 1), t0 + t, t);
        check(fake.totalPlays == 0 && fake.songs.isEmpty(), "songs of 1 ms from a modified client never count");

        PlayerStats caps = new PlayerStats();
        Track favorite = new Track("Fav", "Fav, X", "", "stats.fm", 0, 1, "Fav");
        caps.play(favorite, t0);
        caps.play(favorite, t0);
        for (int i = 0; i < 520; i++) {
            caps.play(song("S" + i, "Artist " + i, 1), t0);
            caps.addRecent(song("S" + i, "Artist " + i, 1), t0);
        }
        check(caps.artistPlays.size() == PlayerStats.MAX_ARTISTS && caps.artistPlays.getInt("Fav") == 2, "artist cap evicts the lowest");
        check(caps.recent.size() == PlayerStats.MAX_RECENT && caps.recent.peekFirst().title().equals("S519"), "recent songs capped, newest first");
        check(caps.songs.size() == 521 && caps.summary(0, t0).topArtist().equals("Fav"), "all-time distinct songs and main artist");

        PlayerStats ranges = new PlayerStats();
        ranges.play(song("Old", "Gone", 1), t0);
        ranges.play(song("Month", "M", 1), t0 + 300 * day);
        ranges.play(song("Week", "W", 1), t0 + 400 * day);
        ranges.play(song("Week", "W", 1), t0 + 400 * day);
        long now = t0 + 405 * day;
        check(ranges.log.size() == 3 && !ranges.artists.contains("Gone"), "plays past a year leave the log and name table");
        var week = ranges.summary(7, now);
        check(week.plays() == 2 && week.songs() == 1 && week.topArtist().equals("W") && week.topArtistPlays() == 2, "1 week range");
        check(ranges.summary(365, now).plays() == 3 && ranges.summary(0, now).plays() == 4, "1 year and all-time ranges");

        ranges.addRecent(song("Week", "W", 1), now);
        PlayerStats loaded = PlayerStats.load(p.save(), t0 + day);
        check(loaded.summary(0, t0 + day).equals(p.summary(0, t0 + day)) && loaded.summary(7, t0 + day).equals(p.summary(7, t0 + day)), "stats survive save and load");
        check(java.util.List.copyOf(loaded.recent).equals(java.util.List.copyOf(p.recent)) && !p.recent.isEmpty() && loaded.dailyMs.equals(p.dailyMs), "recent songs and daily time survive save and load");
        var broken = ranges.save();
        broken.put("logArtists", new net.minecraft.nbt.ListTag());
        check(PlayerStats.load(broken, now).summary(7, now).plays() == 0, "bad artist indexes are dropped, not crashed on");
        packetCheck(ranges, now);
        screenCheck();
    }
    private static void walkedPastCheck() throws Exception {
        var dir = Files.createTempDirectory("smm-walked");
        var file = dir.resolve("walked.json");
        var list = dev.listeningtags.client.WalkedPast.load(file);
        check(list.songs().isEmpty(), "no walked-past file means an empty list");
        list.save();
        check(!Files.exists(file), "nothing changed, nothing written");
        var ada = java.util.UUID.randomUUID();
        var ben = java.util.UUID.randomUUID();
        var one = new Track("One", "A", "https://i.scdn.co/image/a", "stats.fm", -1, 0);
        var two = new Track("Two", "B", "", "stats.fm", -1, 0);
        list.add(ada, "Ada", one, 1000);
        list.add(ben, "Ben", one, 2000);
        list.add(ada, "Ada", two, 3000);
        check(list.songs().stream().map(s -> s.name() + s.title()).toList().equals(java.util.List.of("AdaTwo", "BenOne", "AdaOne")), "walked past: newest first");
        list.add(ada, "Ada", one, 4000);
        check(list.songs().stream().map(s -> s.name() + s.title()).toList().equals(java.util.List.of("AdaOne", "AdaTwo", "BenOne"))
                && list.songs().get(0).seen() == 4000, "walked past: same player and song moves up with the new time");
        list.add(ada, "Ada", two, 3999);
        check(list.songs().get(0).title().equals("One"), "walked past: a song noted less than a second ago is left alone");
        list.save();
        check(dev.listeningtags.client.WalkedPast.load(file).songs().equals(list.songs()), "walked past survives save and load");
        for (int i = 0; i < 60; i++) list.add(ben, "Ben", new Track("Song " + i, "B", "", "stats.fm", -1, 0), 10 + i);
        check(list.songs().size() == 50 && list.songs().get(0).title().equals("Song 59") && list.songs().get(49).title().equals("Song 10"), "walked past: 50 at most");
        Files.writeString(file, "[null,{\"player\":\"" + ada + "\",\"name\":\"A\\u00a7cda\",\"title\":\"T\",\"artwork\":\"https://evil.test/x.png\"},{\"title\":\"nobody\"}]");
        var dirty = dev.listeningtags.client.WalkedPast.load(file).songs();
        check(dirty.size() == 1 && dirty.get(0).artwork().isEmpty() && dirty.get(0).name().equals("A cda") && dirty.get(0).artist().isEmpty(), "walked past file is cleaned like network data");
        for (String broken : new String[]{"[{", "", "{}", "[{\"player\":\"not-a-uuid\"}]"}) {
            Files.writeString(file, broken);
            check(dev.listeningtags.client.WalkedPast.load(file).songs().isEmpty(), "broken walked-past file means an empty list: " + broken);
        }
    }
    private static void screenCheck() {
        check(dev.listeningtags.client.StatsScreen.duration(45_150_000).equals("12h 32m") && dev.listeningtags.client.StatsScreen.duration(11_100_000).equals("3h 05m")
                && dev.listeningtags.client.StatsScreen.duration(2_880_000).equals("48m"), "listening time format");
        check(dev.listeningtags.client.StatsScreen.count(1, "play").equals("1 play") && dev.listeningtags.client.StatsScreen.count(2, "play").equals("2 plays"), "plural");
        check(dev.listeningtags.client.StatsScreen.ago(30_000).equals("just now") && dev.listeningtags.client.StatsScreen.ago(120_000).equals("2 min ago")
                && dev.listeningtags.client.StatsScreen.ago(7_200_000).equals("2 h ago") && dev.listeningtags.client.StatsScreen.ago(3 * 86_400_000L).equals("3 d ago"), "time ago format");
        var a = new StatsPackets.Entry(java.util.UUID.randomUUID(), "Offline big", 9_000, 5, 2, "X", 5, false);
        var b = new StatsPackets.Entry(java.util.UUID.randomUUID(), "Online small", 1_000, 9, 9, "Y", 1, true);
        var c = new StatsPackets.Entry(java.util.UUID.randomUUID(), "Online mid", 5_000, 1, 1, "Z", 9, true);
        var all = java.util.List.of(a, b, c);
        check(dev.listeningtags.client.StatsScreen.order(all, false, 0).equals(java.util.List.of(c, b, a)), "players tab: online first, then listening time");
        check(dev.listeningtags.client.StatsScreen.order(all, true, 0).equals(java.util.List.of(a, c, b)), "leaderboard by listening time");
        check(dev.listeningtags.client.StatsScreen.order(all, true, 1).equals(java.util.List.of(b, a, c)), "leaderboard by different songs");
        check(dev.listeningtags.client.StatsScreen.order(all, true, 2).equals(java.util.List.of(c, a, b)), "leaderboard by top artist plays");
    }
    private static <T> T roundTrip(net.minecraft.network.codec.StreamCodec<net.minecraft.network.RegistryFriendlyByteBuf, T> codec, T packet) {
        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), net.minecraft.core.RegistryAccess.EMPTY);
        try { codec.encode(buf, packet); T copy = codec.decode(buf); check(buf.readableBytes() == 0, "whole packet read"); return copy; } finally { buf.release(); }
    }
    private static void packetCheck(PlayerStats ranges, long now) {
        var id = java.util.UUID.randomUUID();
        var summaryRequest = StatsPackets.Request.summary(30);
        check(roundTrip(StatsPackets.Request.CODEC, summaryRequest).equals(summaryRequest), "summary request round trip");
        var historyRequest = StatsPackets.Request.history(id);
        check(roundTrip(StatsPackets.Request.CODEC, historyRequest).equals(historyRequest), "history request round trip");

        Stats stats = new Stats();
        stats.players.put(id, ranges);
        ranges.name = "Hoosps";
        stats.of(java.util.UUID.randomUUID(), "Idle");
        var entries = stats.summary(7, now, player -> player.equals(id));
        check(entries.size() == 1 && entries.get(0).name().equals("Hoosps") && entries.get(0).online() && entries.get(0).plays() == 2,
                "summary lists only players who listened in the range");
        var summary = new StatsPackets.Summary(7, entries);
        check(roundTrip(StatsPackets.Summary.CODEC, summary).equals(summary), "summary round trip");

        var history = new StatsPackets.History(id, stats.history(id));
        check(history.songs().size() == 1 && roundTrip(StatsPackets.History.CODEC, history).equals(history), "history round trip");
        var unsafe = new StatsPackets.History(id, java.util.List.of(new PlayerStats.Recent("T", "A", "https://evil.test/x.png", 1)));
        check(roundTrip(StatsPackets.History.CODEC, unsafe).songs().get(0).artwork().isEmpty(), "history artwork limited to music CDNs");
        check(stats.history(java.util.UUID.randomUUID()).isEmpty(), "unknown player has no history");
        roundTrip(StatsPackets.Changed.CODEC, StatsPackets.Changed.INSTANCE);

        var buf = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), net.minecraft.core.RegistryAccess.EMPTY);
        buf.writeVarInt(7).writeVarInt(StatsPackets.MAX_PLAYERS + 1);
        boolean rejected = false;
        try { StatsPackets.Summary.CODEC.decode(buf); } catch (IllegalArgumentException expected) { rejected = true; } finally { buf.release(); }
        check(rejected, "oversized summary rejected");
    }
    private static void transitionCheck(Track track) {
        CardTransition state = new CardTransition();
        state.update(track, 1000);
        check(state.entranceOffset(0) == 56 && state.entranceOffset(0.5f) == 28 && state.entranceOffset(1) == 0, "slide up from below when playback begins");
        check(state.amount(1000, false) == 0 && state.amount(1200, true) == 0, "wait for album art");
        check(Math.abs(state.amount(1600, true) - 0.5f) < 0.001, "smooth fade midpoint");
        state.update(new Track(track.title(),track.artist(),track.artwork(),track.service(),50000,track.duration()), 1700);
        check(state.amount(2000, true) == 1, "heartbeat does not restart animation");
        state.update(new Track(track.title(),track.artist(),"",track.service(),52000,track.duration()), 1800);
        check(state.amount(2000, true) == 1 && state.current.artwork().equals(track.artwork()), "a missing cover for the same song keeps the cover");
        Track next = new Track("Next song","Next artist","","Last.fm",-1,0);
        state.update(next, 3000);
        state.amount(3000,true);
        check(state.entranceOffset(0.5f) == 0, "song changes keep the card anchored");
        check(state.previous.title().equals(track.title()) && Math.abs(state.amount(3400,true)-0.5f)<0.001,"preserve outgoing song for crossfade");
        state.update(Track.EMPTY,4000);
        check(state.visible(4400) && !state.visible(4800),"fade out then remove idle card");
        CardTransition slow = new CardTransition(); slow.update(track,1000);
        check(slow.amount(2600,false)==0 && slow.amount(3400,false)==1,"bounded artwork wait");
    }
    private static void progressCheck(Track track) {
        CardTransition state = new CardTransition();
        state.update(track, 1000);
        state.update(track, 4000);
        state.update(track, 7000);
        check(state.positionAt(7500) == track.progress() + 6500, "duplicate polls do not rewind playback");
        check(state.received == 7000, "duplicate polls still refresh activity");
        Track delayed = new Track(track.title(), track.artist(), track.artwork(), track.service(), track.progress() + 2000, track.duration());
        state.update(delayed, 10000);
        check(state.positionAt(10500) == track.progress() + 9500, "late samples do not rewind playback");
        Track seek = new Track(track.title(), track.artist(), track.artwork(), track.service(), 12000, track.duration());
        state.update(seek, 13000);
        check(state.positionAt(13500) == 12500, "a backwards seek resets the position");
        check(state.positionAt(500000) == track.duration(), "timer stops at the end of the song");
        state.update(Track.EMPTY, 14000);
        check(state.positionAt(14500) == -1 && state.previousPositionAt(14500) == 13500, "outgoing song keeps its clock during the fade");
    }
    //#if MC >= 26.1
    /** A 1.21.x stats file is read into empty 26.1 stats, and ignored once there are new stats. */
    private static void legacyImportCheck() throws Exception {
        var dir = java.nio.file.Files.createTempDirectory("smm-legacy");
        var old = dir.resolve("listeningtags_stats.dat");
        Stats saved = new Stats();
        saved.of(java.util.UUID.randomUUID(), "Alex").totalPlays = 3;
        var file = new net.minecraft.nbt.CompoundTag();
        file.put("data", saved.write(new net.minecraft.nbt.CompoundTag()));
        net.minecraft.nbt.NbtIo.writeCompressed(file, old);
        Stats fresh = new Stats();
        Stats.importLegacy(old, fresh);
        check(fresh.players.size() == 1 && fresh.players.values().iterator().next().totalPlays == 3, "old stats file imported");
        Stats.importLegacy(old, fresh);
        check(fresh.players.size() == 1, "old stats file not imported twice");
    }
    //#endif

    /** The wiki's example request (https://github.com/web-scrobbler/web-scrobbler/wiki/Webhook-API), cut to what's read. */
    private static String webhook(String event, long time) {
        return "{\"eventName\":\"" + event + "\",\"time\":" + time + ",\"data\":{\"song\":{"
                + "\"parsed\":{\"track\":\"Stand By Me\",\"artist\":\"ヤユヨ\",\"duration\":283,\"currentTime\":2,\"isPlaying\":true,\"trackArt\":null},"
                + "\"processed\":{\"track\":\"Stand By Me\",\"artist\":\"ヤユヨ\",\"duration\":283},"
                + "\"metadata\":{\"trackArtUrl\":\"https://coverartarchive.org/release/da3ec572-fb09-4424-8c9c-858dfde2c3d3/front-500\"}}}}";
    }

    private static void webScrobblerCheck() throws Exception {
        int port = WebScrobbler.listen(0);
        check(!WebScrobbler.current(0).active(), "nothing before the first webhook");
        check(WebScrobbler.receive(webhook("nowplaying", 100), 1000), "nowplaying changes the song");
        Track song = WebScrobbler.current(4000);
        check(song.equals(new Track("Stand By Me", "ヤユヨ", "https://coverartarchive.org/release/da3ec572-fb09-4424-8c9c-858dfde2c3d3/front-500",
                "Web Scrobbler", 5000, 283_000)), "the wiki's example: " + song);
        check(!WebScrobbler.receive(webhook("scrobble", 200), 5000) && !WebScrobbler.receive(webhook("loved", 200), 5000)
                && WebScrobbler.current(5000).active(), "scrobble and loved change nothing");
        check(WebScrobbler.receive(webhook("paused", 300), 6000) && !WebScrobbler.current(6000).active(), "paused");
        check(!WebScrobbler.receive(webhook("nowplaying", 250), 7000) && !WebScrobbler.current(7000).active(), "an older request arriving late is ignored");
        check(WebScrobbler.receive(webhook("resumedplaying", 400), 8000) && WebScrobbler.current(8000).progress() == 2000, "resumed");
        check(WebScrobbler.current(8000 + 285_000).progress() == 283_000 && !WebScrobbler.current(8000 + 287_000).active(),
                "gone a few seconds after the song's length");

        java.util.function.BiFunction<String, Integer, String> inTab = (body, tab) -> body.replace("\"parsed\"", "\"controllerTabId\":" + tab + ",\"parsed\"");
        WebScrobbler.receive(inTab.apply(webhook("nowplaying", 500), 1), 0);
        check(!WebScrobbler.receive(inTab.apply(webhook("paused", 600), 2), 0) && WebScrobbler.current(0).active(), "another tab's pause is ignored");
        check(!WebScrobbler.receive(inTab.apply(webhook("nowplaying", 600).replace("\"isPlaying\":true", "\"isPlaying\":false"), 2), 0)
                && WebScrobbler.current(0).active(), "nor does another tab's already paused song replace it");
        check(WebScrobbler.receive(inTab.apply(webhook("paused", 600), 1), 0) && !WebScrobbler.current(0).active(), "the same tab's pause counts");
        WebScrobbler.receive(webhook("nowplaying", 600).replace("\"isPlaying\":true", "\"isPlaying\":false").replace("Stand By Me", "Held"), 0);
        check(!WebScrobbler.current(0).active(), "a nowplaying that is already paused shows nothing");
        check(WebScrobbler.rememberedTitle().equals("Held"), "but the song is remembered");
        WebScrobbler.receive(webhook("nowplaying", 700).replace("\"isPlaying\":true,", ""), 0);
        check(WebScrobbler.current(0).active(), "a missing isPlaying counts as playing");

        // Missing and null fields, and parsed data where processed has none.
        WebScrobbler.receive("{\"eventName\":\"nowplaying\",\"data\":{\"song\":{\"parsed\":{\"track\":\"T\",\"artist\":\"A\",\"duration\":null,"
                + "\"currentTime\":null,\"trackArt\":\"https://resources.tidal.com/images/a.jpg\"},\"processed\":{\"track\":null},\"metadata\":{}}}}", 0);
        check(WebScrobbler.current(599_000).equals(new Track("T", "A", "https://resources.tidal.com/images/a.jpg", "Web Scrobbler", -1, 0))
                && !WebScrobbler.current(601_000).active(), "no length or position: kept for ten minutes, no progress bar");
        WebScrobbler.receive("{\"eventName\":\"nowplaying\",\"data\":{\"song\":{\"parsed\":{\"track\":\"Raw\",\"artist\":\"A\",\"duration\":100,"
                + "\"trackArt\":\"https://i.ytimg.com/vi/x/hq.jpg\"},\"processed\":{\"track\":\"Fixed\",\"duration\":200.5}}}}", 0);
        Track fixed = WebScrobbler.current(1000);
        check(fixed.title().equals("Fixed") && fixed.duration() == 200_500 && fixed.progress() == -1 && fixed.artwork().isEmpty(),
                "processed wins, and covers anyone can upload are left out: " + fixed);
        check(!WebScrobbler.current(206_000).active(), "without a position the length counts from when it arrived");

        var client = java.net.http.HttpClient.newHttpClient();
        java.util.function.BiFunction<String, String, Integer> post = (origin, body) -> {
            var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port))
                    .timeout(java.time.Duration.ofSeconds(10)).header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body));
            if (origin != null) request.header("Origin", origin);
            try {
                return client.send(request.build(), java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode();
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        };
        var changes = new java.util.concurrent.atomic.AtomicInteger();
        WebScrobbler.onChange = changes::incrementAndGet;
        for (String origin : new String[] {null, "chrome-extension://abc", "moz-extension://abc"})
            check(post.apply(origin, webhook("nowplaying", 900)) == 200, "good webhook from " + origin);
        check(post.apply(null, " ".repeat(200 * 1024) + webhook("scrobble", 900)) == 200, "200 for a big scrobble from the cache");
        check(post.apply(null, webhook("loved", 1000)) == 200 && post.apply(null, webhook("scrobble", 1000)) == 200, "200 for loved and scrobble");
        for (String origin : new String[] {"https://example.com", "http://localhost:8080", "null"})
            check(post.apply(origin, webhook("paused", 1100)) == 403, "websites are refused: " + origin);
        check(WebScrobbler.current(System.currentTimeMillis()).active(), "a refused request changes nothing");
        check(post.apply(null, " ".repeat(1025 * 1024) + webhook("paused", 1100)) == 413
                && WebScrobbler.current(System.currentTimeMillis()).active(), "a too large body is refused");
        for (String broken : new String[] {"{", "[]", "", "[".repeat(60_000), "{\"eventName\":\"nowplaying\",\"data\":7}",
                "{\"eventName\":\"nowplaying\",\"data\":{\"song\":{\"parsed\":{\"duration\":\"x\"}}}}"})
            check(post.apply(null, broken) == 200, "broken request is still answered");
        check(post.apply(null, webhook("paused", 1200)) == 200 && !WebScrobbler.current(System.currentTimeMillis()).active(),
                "the listener survives broken requests");
        Thread.sleep(200); // onChange runs after the answer is sent
        check(changes.get() == 4, "only changes ask for a new poll: " + changes.get());

        var preflight = client.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://127.0.0.1:" + port))
                .method("OPTIONS", java.net.http.HttpRequest.BodyPublishers.noBody()).header("Origin", "chrome-extension://abc").build(),
                java.net.http.HttpResponse.BodyHandlers.discarding());
        check(preflight.statusCode() == 200 && preflight.headers().firstValue("Access-Control-Allow-Origin").orElse("").equals("chrome-extension://abc"),
                "preflight for extensions");

        // A client that never finishes its request is cut off.
        try (var slow = new java.net.Socket("127.0.0.1", port)) {
            slow.getOutputStream().write("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 10\r\n\r\n".getBytes());
            slow.setSoTimeout(9000);
            check(slow.getInputStream().read() == -1, "slow requests time out");
        }
        WebScrobbler.close();
        try (var probe = new java.net.ServerSocket(port, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            check(probe.isBound(), "close frees the port");
        }
    }

    private static void clipCheck() {
        float[][] result = new float[4][4];
        var sink = new com.mojang.blaze3d.vertex.VertexConsumer() {
            int index = -1;
            public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x,float y,float z) { result[++index][0]=x; result[index][1]=y; return this; }
            public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u,float v) { result[index][2]=u;result[index][3]=v;return this; }
            public com.mojang.blaze3d.vertex.VertexConsumer setColor(int r,int g,int b,int a) { return this; }
            public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u,int v) { return this; }
            public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u,int v) { return this; }
            public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x,float y,float z) { return this; }
            //#if MC >= 1.21.11
            public com.mojang.blaze3d.vertex.VertexConsumer setColor(int argb) { return this; }
            public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float width) { return this; }
            //#endif
            //#if MC >= 26.3
            public com.mojang.blaze3d.vertex.VertexConsumer setUv3(float u, float v) { return this; }
            //#endif
        };
        var clip = new ClippedText(sink,new org.joml.Matrix4f().translate(100,0,0),0,10);
        clip.addVertex(-5,0,0).setColor(-1).setUv(0,0).setLight(0);
        clip.addVertex(-5,9,0).setColor(-1).setUv(0,1).setLight(0);
        clip.addVertex(15,9,0).setColor(-1).setUv(1,1).setLight(0);
        clip.addVertex(15,0,0).setColor(-1).setUv(1,0).setLight(0);
        check(result[0][0]==100 && result[2][0]==110,"glyph clipped before world transform");
        check(result[0][2]==0.25f && result[2][2]==0.75f,"clipped glyph UVs retain font texture");
    }

    private static void cardChecks() {
        var near = CardPainter.look(8);
        check(near.equals(CardPainter.NEAR) && CardPainter.look(0).equals(CardPainter.NEAR), "everything shows within 8 blocks");
        var middle = CardPainter.look(10);
        check(middle.bar() == 0 && middle.text() == 1 && middle.width() == CardPainter.WIDTH, "no progress bar at 10 blocks");
        check(CardPainter.look(9).bar() > 0 && CardPainter.look(9).bar() < 1, "the bar fades");
        check(CardPainter.look(16).equals(middle), "title and artist up to 16 blocks");
        var far = CardPainter.look(19);
        check(far.width() == CardPainter.HEIGHT && far.text() == 0 && far.scale() == 1.8f, "square, grown cover from 19 blocks");
        check(CardPainter.look(17.5).width() > far.width() && CardPainter.look(17.5).width() < middle.width(), "the card narrows");
        check(CardPainter.look(500).equals(far), "stays the same further out");

        float[] nearer = {0, 0, 4, 1}, farther = {1, 0.5f, 5, 1.5f}, aside = {10, 0, 14, 1};
        float[] lifts = CardPainter.stack(new float[][] {nearer, farther, aside});
        check(lifts[0] == 0 && lifts[2] == 0, "the nearer card and separate cards don't move");
        check(farther[1] + lifts[1] > nearer[3], "overlapping cards end up apart, with a gap");
        float[] high = {0, 2, 4, 3}, low = {0, 0.2f, 4, 1.2f};
        check(low[1] + CardPainter.stack(new float[][] {high, nearer, low})[2] > high[3], "a lifted card doesn't land on another");
        float[][] pile = new float[10][];
        java.util.Arrays.fill(pile, nearer);
        float[] piled = CardPainter.stack(pile);
        check(piled[1] > 1 && piled[2] > piled[1], "a pile is stacked");
        for (float lift : piled) check(lift <= 3, "no card is lifted more than 3 of its heights");
        check(piled[9] == 0, "cards past the limit stay where they were");

        Track song = song("Magenta Anthem", "Test Band", 0);
        check(CardTransition.match(song, song("magenta anthem", "TEST BAND", 0)) == 2, "same song ignores case");
        check(CardTransition.match(song, new Track("Magenta Anthem", "Test Band, Guest", "", "stats.fm", -1, 0, "Test Band")) == 2,
                "the main artist decides");
        check(CardTransition.match(song, song("Second Wind", "Test Band", 0)) == 1, "same artist");
        check(CardTransition.match(song, song("Magenta Anthem", "Other", 0)) == 0, "same title only is no match");
        check(CardTransition.match(Track.EMPTY, Track.EMPTY) == 0, "silence is no match");

        CardTransition card = new CardTransition();
        card.update(song, 0);
        card.repeat(PlayerStats.hash("Magenta Anthem\0Test Band"), 1, 0);
        check(card.plays() == 0, "one play is not a repeat");
        card.repeat(PlayerStats.hash("Magenta Anthem\0Test Band"), 7, 0);
        check(card.plays() == 7, "repeat count shows for its song");
        card.update(song("Second Wind", "Test Band", 0), 1);
        check(card.plays() == 0, "a new song drops the count");
        card.repeat(PlayerStats.hash("Magenta Anthem\0Test Band"), 7, 0);
        check(card.plays() == 0, "a count for another song is ignored");
    }

    private static void motionCheck() {
        check(CardPainter.turn(0) == 1 && CardPainter.turn(0.5f) == 0 && CardPainter.turn(1) == 1
                && CardPainter.turn(0.25f) == 0.5f && CardPainter.turn(0.75f) == 0.5f, "a flip is full, a line halfway, full again");

        check(CardPainter.discStep(0) == 0 && CardPainter.discStep(150) == 1 && CardPainter.discStep(1799) == 11
                && CardPainter.discStep(1800) == 0, "a disc turns once in 1.8 s");
        for (int i = 0; i < 100; i++) {
            String title = "Song " + i;
            int[] colors = CardPainter.dominantPair(CardPainter.disc(title, "Artist"));
            BufferedImage last = CardPainter.disc(title, "Artist");
            check(samePixels(last, CardPainter.disc(title, "Artist", CardPainter.DISC_STEPS)), "a full turn ends where it began, " + title);
            for (int step = 1; step <= CardPainter.DISC_STEPS; step++) {
                BufferedImage next = CardPainter.disc(title, "Artist", step);
                check(!samePixels(last, next), "every step of the turn looks different, " + title + " step " + step);
                int[] turned = CardPainter.dominantPair(next);
                check(Math.min(turned[0], turned[1]) == Math.min(colors[0], colors[1])
                        && Math.max(turned[0], turned[1]) == Math.max(colors[0], colors[1]), "a turning disc keeps its two colors, " + title);
                last = next;
            }
        }

        Track song = song("Magenta Anthem", "Test Band", 0), next = song("Second Wind", "Test Band", 0);
        CardTransition card = new CardTransition();
        card.update(song, 10_000);
        card.matched(2, 10_000, true);
        check(card.borderDrawn(10_000) == 0 && card.borderDrawn(10_200) == 0.5f && card.borderDrawn(10_400) == 1, "the border draws itself");
        check(card.hop(10_000) == 0 && card.hop(10_175) == 1 && card.hop(10_350) == 0, "one hop");
        for (long now = 10_400; now <= 11_000; now += 100) card.matched(0, now, true);
        card.matched(2, 12_000, true);
        check(card.borderDrawn(12_000) == 0 && card.hop(12_175) == 0, "back in sight: the border draws again, no second hop");
        card.update(next, 13_000);
        card.matched(1, 13_000, true);
        check(card.hop(13_175) == 0, "no hop for a shared artist only");
        card.matched(2, 14_000, true);
        check(card.hop(14_175) == 1, "the next shared song hops again");
        CardTransition still = new CardTransition();
        still.update(song, 0);
        still.matched(2, 10_000, false);
        check(still.hop(10_175) == 0 && still.borderDrawn(10_000) == 1, "without motion there is no hop and no drawing");

        card = new CardTransition();
        card.update(song, 1_000);
        card.amount(1_100, true);
        check(card.readyForFade(1_100) && !card.readyForFade(1_101), "only a cover that was there when the flip began is solid");

        card = new CardTransition();
        card.update(song, 1_000);
        card.repeat(PlayerStats.hash("Magenta Anthem\0Test Band"), 2, 2_000);
        check(card.rolledFrom() == 0 && card.roll(2_000) == 0 && card.roll(2_200) == 0.5f && card.roll(2_400) == 1, "a new count rolls in");
        card.repeat(PlayerStats.hash("Magenta Anthem\0Test Band"), 2, 3_000);
        check(card.roll(3_000) == 1, "the same count again doesn't roll");
        card.repeat(PlayerStats.hash("Magenta Anthem\0Test Band"), 3, 4_000);
        check(card.rolledFrom() == 2 && card.roll(4_000) == 0, "the old count rolls out");

        card = new CardTransition();
        card.update(new Track("Long", "A", "", "stats.fm", 100_000, 200_000), 1_000);
        card.update(new Track("Long", "A", "", "stats.fm", 102_000, 200_000), 2_000);
        check(card.drawnPositionAt(2_000) == card.positionAt(2_000), "a small correction of the clock doesn't glide");
        card.update(new Track("Long", "A", "", "stats.fm", 20_000, 200_000), 3_000);
        check(card.positionAt(3_000) == 20_000 && card.drawnPositionAt(3_000) == 103_000, "a skip starts the glide where the bar was");
        check(card.positionAt(3_250) == 20_250 && card.drawnPositionAt(3_250) == 61_750, "halfway the glide is halfway");
        check(card.drawnPositionAt(3_500) == card.positionAt(3_500) && card.positionAt(3_500) == 20_500, "the glide ends on the real position");
    }

    /** Runs east at {@code speed} for 2 s, then stands for 6 s. Returns the lag and how far the card's top moved, every 100 ms. */
    private static java.util.List<double[]> run(int weight, int fps, double speed) {
        CardSway sway = new CardSway();
        Object body = new Object();
        var samples = new java.util.ArrayList<double[]>();
        long last = -1;
        for (int frame = 0; frame <= 8 * fps; frame++) {
            long now = 1000 + frame * 1000L / fps;
            sway.follow(body, speed * Math.min(now - 1000, 2000) / 1000, -60, 0, now, weight);
            long tenth = (now - 1000) / 100;
            if (tenth != last && (now - 1000) % 100 == 0) {
                var pose = new org.joml.Matrix4f();
                sway.apply(pose, new org.joml.Quaternionf(), 1, weight);
                samples.add(new double[] {sway.x, sway.y, sway.z, pose.transformPosition(new org.joml.Vector3f(0, -0.5f, 0)).x});
            }
            last = tenth;
        }
        return samples;
    }

    private static void swayCheck() {
        var slow = run(CardSway.NORMAL, 30, 4.3);
        var fast = run(CardSway.NORMAL, 300, 4.3);
        check(slow.size() == 81 && fast.size() == 81, "one sample each tenth");
        for (int i = 0; i < slow.size(); i++) {
            check(Math.abs(slow.get(i)[0] - fast.get(i)[0]) < 0.03, "same swing at 30 and 300 FPS, sample " + i);
        }
        check(slow.get(15)[0] < -0.2, "trails behind while running");
        check(slow.stream().anyMatch(s -> s[0] > 0.02), "overshoots on stopping");
        check(slow.get(80)[0] == 0 && slow.get(80)[1] == 0 && slow.get(80)[2] == 0, "settles to exactly nothing");
        double light = reach(run(CardSway.LIGHT, 60, 1)), normal = reach(run(CardSway.NORMAL, 60, 1)), heavy = reach(run(CardSway.HEAVY, 60, 1));
        check(light < normal && normal < heavy, "heavier swings further: " + light + " " + normal + " " + heavy);
        check(reach(run(CardSway.OFF, 60, 4.3)) == 0, "off never moves");

        CardSway sway = new CardSway();
        Object body = new Object();
        var random = new java.util.Random(1);
        double x = 0, y = 0, z = 0;
        for (long now = 1000; now < 20_000; now += 16) {
            // Changes direction all the time at 44 blocks per second, just under a teleport.
            x += random.nextBoolean() ? 0.5 : -0.5;
            y += random.nextBoolean() ? 0.5 : -0.5;
            z += random.nextBoolean() ? 0.5 : -0.5;
            // (0.7 blocks sideways and 0.5 up or down in 16 ms.)
            sway.follow(body, x, y, z, now, CardSway.HEAVY);
            check(Math.hypot(sway.x, sway.z) <= CardSway.MAX_SIDE + 1e-9 && sway.y >= -CardSway.MAX_DOWN && sway.y <= CardSway.MAX_UP,
                    "stays inside the limits");
        }
        for (Object[] reset : new Object[][] {{body, 1000.0, 16}, {new Object(), 0.1, 16}, {body, 0.1, 400}}) {
            sway = new CardSway();
            sway.follow(body, 0, 0, 0, 1000, CardSway.NORMAL);
            sway.follow(body, 0.1, 0, 0, 1016, CardSway.NORMAL);
            check(sway.x != 0, "moved");
            sway.follow(reset[0], 0.1 + (double) reset[1], 0, 0, 1016 + (int) reset[2], CardSway.NORMAL);
            check(sway.x == 0 && sway.y == 0 && sway.z == 0, "a teleport, a new body or a long gap puts the card at rest");
        }

        // Someone else's 9 block teleport arrives as three ticks of 3 blocks.
        sway = new CardSway();
        for (int ms = 0; ms <= 150; ms += 10) sway.follow(body, ms * 0.06, 0, 0, 1000 + ms, CardSway.HEAVY);
        check(sway.x == 0, "a teleport that glides still puts the card at rest");

        // Camera facing -z: running east the top leans west, running away it tips towards the viewer.
        var camera = new org.joml.Quaternionf();
        for (double[] move : new double[][] {{0.1, 0}, {0, -0.1}}) {
            sway = new CardSway();
            sway.follow(body, 0, 0, 0, 1000, CardSway.NORMAL);
            sway.follow(body, move[0], 0, move[1], 1016, CardSway.NORMAL);
            var pose = new org.joml.Matrix4f().scale(0.004f, -0.004f, 0.004f);
            var still = new org.joml.Matrix4f(pose);
            sway.apply(pose, camera, 0.004f, CardSway.OFF);
            check(pose.equals(still), "off draws the still pose");
            sway.apply(pose, camera, 0.004f, CardSway.NORMAL);
            var top = pose.transformPosition(new org.joml.Vector3f(0, -CardPainter.HEIGHT, 0));
            var bottom = pose.transformPosition(new org.joml.Vector3f());
            check(move[0] > 0 ? top.x < bottom.x && bottom.x < 0 : top.z > bottom.z, "the card trails the right way");
        }

        var old = new com.google.gson.Gson().fromJson("{\"service\":\"stats.fm\",\"profile\":\"x\"}", Settings.class);
        check(old.cardWeight == CardSway.NORMAL, "an old config gets the normal weight");
    }

    private static double reach(java.util.List<double[]> samples) {
        double most = 0;
        for (double[] s : samples) most = Math.max(most, Math.abs(s[3]));
        return most;
    }

    private static void glideCheck() {
        var row = new dev.listeningtags.client.StatsScreen.Glide(0);
        check(row.at(0, 1000) == 0, "a new row just appears");
        check(row.at(44, 2000) == 0 && row.at(44, 2150) == 22 && row.at(44, 2300) == 44, "glides to its new place in 0.3 s");
        check(row.at(0, 3000) == 44 && row.at(22, 3150) == 22, "a change on the way starts from where the row is");
    }

    private static void repeatCheck() {
        long day = PlayerStats.DAY_MS, now = 20_000 * day;
        PlayerStats stats = new PlayerStats();
        Track song = song("Loop", "Band", 20_000), other = song("Next", "Band", 20_000);
        for (int i = 0; i <= 10; i++) stats.heard(song, now += 4_000, i);
        check(stats.inRow == 2, "plays in a row count up, got " + stats.inRow);
        stats.stopped();
        stats.heard(song, now += 4_000, 20);
        check(stats.inRow == 2, "stop and resume keep the count");
        stats.heard(other, now += 4_000, 21);
        check(stats.inRow == 0, "another song resets the count");

        var packet = new ListeningTags.RepeatPacket(java.util.UUID.randomUUID(), PlayerStats.hash("a\0b"), 7);
        check(roundTrip(ListeningTags.RepeatPacket.CODEC, packet).equals(packet), "repeat packet round trip");
        var huge = new ListeningTags.RepeatPacket(packet.player(), 1, Integer.MAX_VALUE);
        check(roundTrip(ListeningTags.RepeatPacket.CODEC, huge).plays() == 9999, "repeat count is limited");
        check(roundTrip(ListeningTags.RepeatPacket.CODEC, new ListeningTags.RepeatPacket(packet.player(), 1, -5)).plays() == 0,
                "negative repeat count");
    }
}
