package dev.listeningtags.client;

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

    public void update(Track track, long now) {
        boolean songChanged = !sameSong(current, track);
        // Last.fm sometimes leaves the cover out of one answer or links another size. Keep the cover the card already
        // shows for the same song, so it doesn't drop to the placeholder and back.
        if (!songChanged && !current.artwork().isBlank() && !track.artwork().equals(current.artwork())) {
            track = new Track(track.title(), track.artist(), current.artwork(), track.service(), track.progress(), track.duration(),
                    track.mainArtist());
        }
        if (songChanged) {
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
    }

    public long positionAt(long now) {
        return advance(current, position, positionUpdated, now);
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
