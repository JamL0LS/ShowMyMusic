package dev.listeningtags.client;

import java.awt.image.BufferedImage;
import java.util.Locale;

/** Color and animation math shared by the card renderer. All text is drawn by Minecraft's Font. */
public final class CardPainter {
    /** The card is laid out in these units, then scaled into the world or onto the HUD. */
    public static final int WIDTH = 480, HEIGHT = 132;
    public static final int FALLBACK = 0x353848;
    public static final long FADE_MS = 800;
    /** How long a song change waits for the new album art before fading anyway. */
    public static final long ART_WAIT_MS = 1500;
    static final long POPUP_SLIDE_MS = 450;
    private static final long POPUP_HOLD_MS = 10_000;
    private static final double SCROLL_SPEED = 30, SCROLL_PAUSE_S = 1.5;

    private static final int HUES = 24, MIN_CHROMA = 48, MIN_COLORFUL_PERCENT = 5;

    /**
     * The cover's main color. Colorful pixels are grouped by hue (each group with its neighbours, so a color sitting
     * on a group boundary isn't split), and if at least 5% of the cover is colorful the biggest group wins, averaged.
     * Without this, a flat black, white or grey background beats a colorful subject that spreads over many shades.
     * Covers with less color than that fall back to their most common shade, after rounding each channel to 5 bits.
     */
    public static int dominant(BufferedImage image) {
        if (image == null) return FALLBACK;
        int[] counts = new int[1 << 15], hueCounts = new int[HUES];
        long[] reds = new long[1 << 15], greens = new long[1 << 15], blues = new long[1 << 15];
        long[] hueReds = new long[HUES], hueGreens = new long[HUES], hueBlues = new long[HUES];
        int best = 0, total = 0, colorful = 0;

        // Every other pixel is plenty for a 104x104 cover.
        for (int y = 0; y < image.getHeight(); y += 2) {
            for (int x = 0; x < image.getWidth(); x += 2) {
                int pixel = image.getRGB(x, y);
                if ((pixel >>> 24) < 128) continue; // skip mostly transparent pixels
                int r = (pixel >> 16) & 255, g = (pixel >> 8) & 255, b = pixel & 255;
                total++;
                int max = Math.max(r, Math.max(g, b)), chroma = max - Math.min(r, Math.min(g, b));
                if (chroma >= MIN_CHROMA) {
                    int hue = hue(r, g, b, max, chroma) * HUES / 360;
                    colorful++;
                    hueCounts[hue]++;
                    hueReds[hue] += r;
                    hueGreens[hue] += g;
                    hueBlues[hue] += b;
                }
                int bucket = ((r >> 3) << 10) | ((g >> 3) << 5) | (b >> 3);
                counts[bucket]++;
                reds[bucket] += r;
                greens[bucket] += g;
                blues[bucket] += b;
                if (counts[bucket] > counts[best]) best = bucket;
            }
        }
        if (total == 0) return FALLBACK;

        if (colorful * 100 >= total * MIN_COLORFUL_PERCENT) {
            int bestHue = 0, bestScore = -1;
            for (int i = 0; i < HUES; i++) {
                int score = hueCounts[(i + HUES - 1) % HUES] + hueCounts[i] + hueCounts[(i + 1) % HUES];
                if (score > bestScore) {
                    bestScore = score;
                    bestHue = i;
                }
            }
            long n = 0, r = 0, g = 0, b = 0;
            for (int i = bestHue - 1; i <= bestHue + 1; i++) {
                int h = (i + HUES) % HUES;
                n += hueCounts[h];
                r += hueReds[h];
                g += hueGreens[h];
                b += hueBlues[h];
            }
            return rgb((int) (r / n), (int) (g / n), (int) (b / n));
        }
        int n = counts[best];
        return rgb((int) (reds[best] / n), (int) (greens[best] / n), (int) (blues[best] / n));
    }

    /** Hue in degrees, 0..359. */
    private static int hue(int r, int g, int b, int max, int chroma) {
        double h = max == r ? (g - b) / (double) chroma : max == g ? 2 + (b - r) / (double) chroma : 4 + (r - g) / (double) chroma;
        return (int) ((h * 60 + 360) % 360);
    }

    /** Darkens a color until white text on top of it stays readable. */
    public static int background(int color) {
        for (double scale = 1; scale > 0; scale -= 0.025) {
            int r = (int) (red(color) * scale), g = (int) (green(color) * scale), b = (int) (blue(color) * scale);
            double luminance = 0.2126 * linear(r) + 0.7152 * linear(g) + 0.0722 * linear(b);
            if (luminance <= 0.17) return rgb(r, g, b);
        }
        return 0;
    }

    /** Smoothstep easing, clamped to 0..1. */
    public static float ease(double value) {
        float t = (float) Math.clamp(value, 0, 1);
        return t * t * (3 - 2 * t);
    }

    static final float[] POPUP_SIZES = {0.75f, 1f, 1.25f};
    private static final float POPUP_MARGIN = 8f;

    /** @param size index into {@link #POPUP_SIZES} */
    public static float popupWidth(int screenWidth, int size) {
        return Math.min(168f, screenWidth * 0.55f) * POPUP_SIZES[size];
    }

    /** @param position 0 (top of the screen) to 100 (bottom) */
    public static float popupTop(int screenHeight, float cardHeight, float position) {
        return POPUP_MARGIN + popupTravel(screenHeight, cardHeight) * position / 100f;
    }

    /** The reverse of {@link #popupTop}: which position puts the card's top edge at {@code top}, kept on screen. */
    public static float popupPosition(int screenHeight, float cardHeight, float top) {
        float travel = popupTravel(screenHeight, cardHeight);
        return travel <= 0 ? 0 : Math.clamp((top - POPUP_MARGIN) / travel * 100f, 0f, 100f);
    }

    private static float popupTravel(int screenHeight, float cardHeight) {
        return Math.max(0f, screenHeight - cardHeight - 2 * POPUP_MARGIN);
    }

    /** How far the popup has slid onto the screen: 0 is hidden, 1 is fully visible. */
    public static float popupSlide(long elapsed, boolean alwaysShow) {
        if (alwaysShow) return ease(elapsed / (double) POPUP_SLIDE_MS);
        long remaining = POPUP_SLIDE_MS * 2 + POPUP_HOLD_MS - elapsed;
        return ease(Math.min(elapsed, remaining) / (double) POPUP_SLIDE_MS);
    }

    public static int mix(int from, int to, float amount) {
        return rgb(Math.round(red(from) * (1 - amount) + red(to) * amount),
                Math.round(green(from) * (1 - amount) + green(to) * amount),
                Math.round(blue(from) * (1 - amount) + blue(to) * amount));
    }

    /** Blend amount at horizontal position x (0..1), so a new color sweeps in from the left. */
    public static float gradient(float progress, float x) {
        return ease(progress * 1.6 - x * 0.6);
    }

    /** Marquee offset for text that is {@code overflow} units too wide: pause, scroll, pause, scroll back. */
    public static double scroll(int overflow, double seconds) {
        if (overflow <= 0) return 0;
        double travel = overflow / SCROLL_SPEED;
        double phase = seconds % (travel * 2 + SCROLL_PAUSE_S * 2);
        if (phase < SCROLL_PAUSE_S) return 0;
        if (phase < SCROLL_PAUSE_S + travel) return (phase - SCROLL_PAUSE_S) * SCROLL_SPEED;
        if (phase < SCROLL_PAUSE_S * 2 + travel) return overflow;
        return Math.max(0, overflow - (phase - SCROLL_PAUSE_S * 2 - travel) * SCROLL_SPEED);
    }

    /** Formats milliseconds as m:ss. */
    public static String time(long ms) {
        long seconds = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    static int red(int color) { return (color >> 16) & 255; }
    static int green(int color) { return (color >> 8) & 255; }
    static int blue(int color) { return color & 255; }
    static int rgb(int r, int g, int b) { return (r << 16) | (g << 8) | b; }

    /** sRGB channel to linear light, for the luminance calculation. */
    private static double linear(int channel) {
        double c = channel / 255.0;
        return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }
}
