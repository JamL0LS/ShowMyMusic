package dev.listeningtags.client;

import dev.listeningtags.PlayerStats;
import dev.listeningtags.Track;

/** One player's card: the current and previous song, the crossfade between them, and the playback clock. */
public final class CardTransition {
    public Track current = Track.EMPTY, previous = Track.EMPTY;
    public long received, changedAt;
    private long position, positionUpdated, previousPosition;
    /** When the fade began, or -1 while still waiting for the new album art. */
    private long fadeStarted = -1;
    private float height = -1;
    private long heightUpdated;
    final CardSway sway = new CardSway();
    private float lift;
    private long liftUpdated;
    /** The server's count of plays in a row, and which song it is for. */
    private long repeatSong;
    private int repeatPlays;
    int previousPlays;
    /** Border shared with others on the same song or artist: 0..1 shown, 2 for the song and 1 for the artist. */
    float matchShown;
    int matchLevel, matchColor;
    private long matchUpdated;
    /** When the border started drawing itself, and the hop for a shared song: when, and for which song. */
    private long matchSince, hopSince;
    private Track hoppedFor = Track.EMPTY;
    /** The count the current one rolled over from, and when. */
    private int rolledFrom;
    private long rolledAt;
    /** After a skip the drawn position starts this far from the real one and closes the gap. */
    private long glide, glideSince;
    private static final long BORDER_MS = 400, HOP_MS = 350, ROLL_MS = 400, GLIDE_MS = 500, SKIP_MS = 1500;

    public void update(Track track, long now) {
        boolean songChanged = !sameSong(current, track);
        long before = positionAt(now), drawnBefore = drawnPositionAt(now);
        // Last.fm sometimes leaves the cover out of one answer or links another size. Keep the cover the card already
        // shows for the same song, so it doesn't drop to the placeholder and back.
        if (!songChanged && !current.artwork().isBlank() && !track.artwork().equals(current.artwork())) {
            track = new Track(track.title(), track.artist(), current.artwork(), track.service(), track.progress(), track.duration(),
                    track.mainArtist());
        }
        if (songChanged) {
            previousPlays = plays();
            repeatPlays = 0;
            previous = current;
            previousPosition = positionAt(now);
            changedAt = now;
            fadeStarted = track.active() ? -1 : now;
        }

        if (songChanged || track.progress() != current.progress()) {
            long reported = track.progress();
            // Repeated or slightly late samples are just heartbeats, so keep the local clock running.
            // A jump back of more than a second is a real seek or replay.
            boolean heartbeat = !songChanged && reported >= 0 && current.progress() >= 0
                    && reported >= current.progress() - 1000;
            position = heartbeat ? Math.max(reported, positionAt(now)) : reported;
            positionUpdated = now;
        }

        current = track;
        received = now;

        long after = positionAt(now);
        if (songChanged) {
            glideSince = 0;
            rolledAt = 0;
        } else if (before >= 0 && after >= 0 && Math.abs(after - before) > SKIP_MS) {
            glide = drawnBefore - after;
            glideSince = now;
        }
    }

    public void repeat(long song, int plays, long now) {
        int before = plays();
        repeatSong = song;
        repeatPlays = plays;
        if (plays() > 0 && plays() != before) {
            rolledFrom = before;
            rolledAt = now;
        }
    }

    /** The number the count is rolling away from, 0 if it just appeared. */
    public int rolledFrom() {
        return rolledFrom;
    }

    /** How far the count has rolled over to its new number, 0..1. */
    public float roll(long now) {
        return rolledAt == 0 ? 1 : Math.clamp((now - rolledAt) / (float) ROLL_MS, 0, 1);
    }

    /** How often the current song has been played in a row, or 0 when that isn't worth showing. */
    public int plays() {
        return repeatPlays >= 2 && current.active() && PlayerStats.hash(current.title() + '\0' + current.artist()) == repeatSong
                ? repeatPlays : 0;
    }

    /** 2 for the same song (title and main artist), 1 for the same main artist only, 0 otherwise. Ignores case. */
    public static int match(Track a, Track b) {
        if (!a.active() || !b.active() || a.mainArtist().isBlank() || !a.mainArtist().equalsIgnoreCase(b.mainArtist())) return 0;
        return a.title().equalsIgnoreCase(b.title()) ? 2 : 1;
    }

    /**
     * Called every frame with what this card matches right now; the border fades in and out over 0.3 s. With motion a new
     * border draws itself instead of fading in, and a song's first shared listen makes the card hop.
     */
    public void matched(int level, long now, boolean moves) {
        if (level > 0) {
            matchLevel = level;
            matchColor = CardPainter.matchColor(current.mainArtist());
            if (moves && matchShown == 0) {
                matchSince = now;
                matchShown = 1;
            }
            if (moves && level == 2 && !sameSong(hoppedFor, current)) {
                hoppedFor = current;
                hopSince = now;
            }
        }
        float step = Math.min(300, now - matchUpdated) / 300f;
        matchShown = Math.clamp(level > 0 ? matchShown + step : matchShown - step, 0f, 1f);
        matchUpdated = now;
    }

    /** How much of the border has been drawn, 0..1. */
    public float borderDrawn(long now) {
        return CardPainter.ease((now - matchSince) / (double) BORDER_MS);
    }

    /** How high the card is in its hop, 0..1. */
    public float hop(long now) {
        float t = (now - hopSince) / (float) HOP_MS;
        return t > 0 && t < 1 ? 4 * t * (1 - t) : 0;
    }

    /** Eases how far the card is lifted out of other cards' way, in card heights. */
    float smoothLift(float target, long now) {
        if (liftUpdated == 0) lift = target;
        else lift += (target - lift) * (1 - (float) Math.exp((liftUpdated - now) / 150.0));
        liftUpdated = now;
        return lift;
    }

    public long positionAt(long now) {
        return advance(current, position, positionUpdated, now);
    }

    /** Where to draw the progress bar: {@link #positionAt}, except that it glides there after a skip. */
    public long drawnPositionAt(long now) {
        long real = positionAt(now);
        if (real < 0 || glideSince == 0 || now >= glideSince + GLIDE_MS) return real;
        float left = 1 - CardPainter.ease((now - glideSince) / (double) GLIDE_MS);
        return Math.clamp(real + Math.round((double) glide * left), 0, Math.max(0, current.duration()));
    }

    public long previousPositionAt(long now) {
        return advance(previous, previousPosition, changedAt, now);
    }

    private static long advance(Track track, long position, long updatedAt, long now) {
        if (track.progress() < 0) return -1;
        return Math.min(track.duration(), position + Math.max(0, now - updatedAt));
    }

    /** Fade progress from 0 to 1. Waits briefly for the new cover so art, text and color fade together. */
    public float amount(long now, boolean artworkReady) {
        if (fadeStarted < 0 && (artworkReady || now - changedAt >= CardPainter.ART_WAIT_MS)) fadeStarted = now;
        return fadeStarted < 0 ? 0 : CardPainter.ease((now - fadeStarted) / (double) CardPainter.FADE_MS);
    }

    /** Whether a picture ready at {@code readyAt} was there when the fade began, so a flip can show it solid. */
    public boolean readyForFade(long readyAt) {
        return fadeStarted >= 0 && readyAt <= fadeStarted;
    }

    /** Slides the card up from below when playback starts from nothing. Song-to-song changes stay put. */
    public float entranceOffset(float amount) {
        return current.active() && !previous.active() ? 56 * (1 - amount) : 0;
    }

    public boolean visible(long now) {
        boolean fadingOut = previous.active() && (fadeStarted < 0 || now - fadeStarted < CardPainter.FADE_MS);
        return current.active() || fadingOut;
    }

    /** Eases the card's height toward the target, since crouching changes the player's height in a single frame. */
    public float smoothHeight(float target, long now) {
        if (height < 0) height = target;
        else height += (target - height) * (1 - (float) Math.exp((heightUpdated - now) / 80.0));
        heightUpdated = now;
        return height;
    }

    public static boolean sameSong(Track a, Track b) {
        if (!a.active() && !b.active()) return true;
        return a.title().equals(b.title()) && a.artist().equals(b.artist()) && a.service().equals(b.service());
    }
}
