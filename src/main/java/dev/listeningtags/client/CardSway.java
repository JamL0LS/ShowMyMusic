package dev.listeningtags.client;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Gives a card some weight: a damped spring between the player and their card, drawn as a small shift, a lean in the
 * card's plane and a tip towards or away from the viewer.
 */
public final class CardSway {
    public static final int OFF = 0, LIGHT = 1, NORMAL = 2, HEAVY = 3;
    // By weight. A slower, less damped spring feels heavier; GAIN is how much of its lag the card shows.
    private static final double[] SPEED = {0, 16, 10, 6.5}, DAMPING = {0, 0.6, 0.45, 0.3};
    private static final float[] GAIN = {0, 0.4f, 0.7f, 1};
    /** The most the card can trail behind, in blocks. Down is tightest: the head and name tag are there. */
    public static final double MAX_SIDE = 0.6, MAX_UP = 0.3, MAX_DOWN = 0.2;
    /** Of the lag: the part the card moves sideways, and its lean and tip in radians per block. */
    private static final float SHIFT = 0.4f, LEAN = (float) Math.toRadians(20), TIP = (float) Math.toRadians(40);
    private static final double STEP = 0.004;
    /**
     * Faster than this in blocks per second is a teleport: rocket flight is about 35 and the fastest fall 78. Others'
     * teleports glide over 3 ticks, so ones under about 8 blocks look like running and the card just leans.
     */
    private static final double TELEPORT_SIDE_SPEED = 50, TELEPORT_UP_SPEED = 80;
    private static final long MAX_GAP_MS = 250;

    /** How far the card trails behind its player, in blocks. */
    public double x, y, z;
    private double vx, vy, vz, targetX, targetY, targetZ;
    private long updated;
    private Object body;

    /**
     * Moves the spring on to {@code now}. {@code body} is the player's entity, which is a new one after a respawn or a
     * dimension change; that, a teleport or a while without being drawn puts the card at rest.
     */
    public void follow(Object body, double px, double py, double pz, long now, int weight) {
        long ms = now - updated;
        if (body == this.body && ms == 0) return;
        double dx = px - targetX, dy = py - targetY, dz = pz - targetZ, seconds = ms / 1000.0;
        boolean teleported = Math.hypot(dx, dz) > TELEPORT_SIDE_SPEED * seconds || Math.abs(dy) > TELEPORT_UP_SPEED * seconds;
        if (weight == OFF || body != this.body || ms < 0 || ms > MAX_GAP_MS || teleported) {
            x = y = z = vx = vy = vz = 0;
        } else {
            // Small fixed steps, so the swing is the same at any frame rate.
            int steps = (int) Math.ceil(seconds / STEP);
            double h = seconds / steps, pull = SPEED[weight] * SPEED[weight], drag = 2 * DAMPING[weight] * SPEED[weight];
            for (int i = 0; i < steps; i++) {
                x -= dx / steps;
                y -= dy / steps;
                z -= dz / steps;
                vx -= (pull * x + drag * vx) * h;
                vy -= (pull * y + drag * vy) * h;
                vz -= (pull * z + drag * vz) * h;
                x += vx * h;
                y += vy * h;
                z += vz * h;
                double side = Math.hypot(x, z);
                if (side > MAX_SIDE) {
                    x *= MAX_SIDE / side;
                    z *= MAX_SIDE / side;
                }
                y = Math.clamp(y, -MAX_DOWN, MAX_UP);
            }
            // Settle to exactly nothing, so a still card is drawn as sharp as ever.
            if (dx == 0 && dy == 0 && dz == 0 && x * x + y * y + z * z < 1e-5 && vx * vx + vy * vy + vz * vz < 1e-3) {
                x = y = z = vx = vy = vz = 0;
            }
        }
        this.body = body;
        updated = now;
        targetX = px;
        targetY = py;
        targetZ = pz;
    }

    /**
     * Sways a card's pose, whose origin is the card's bottom middle and whose y points down.
     * {@code scale} is blocks per card unit.
     */
    public void apply(Matrix4f pose, Quaternionf camera, float scale, int weight) {
        if (weight == OFF || x == 0 && y == 0 && z == 0) return;
        Vector3f right = camera.transform(new Vector3f(1, 0, 0));
        float gain = GAIN[weight];
        float side = (float) (x * right.x + z * right.z) * gain, near = (float) (z * right.x - x * right.z) * gain;
        pose.translate(side * SHIFT / scale, (float) -y * gain / scale, 0).rotateZ(side * LEAN).rotateX(-near * TIP);
    }
}
