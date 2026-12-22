package dev.listeningtags.client;

import dev.listeningtags.PlayerStats;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.Random;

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
        return dominantPair(image)[0];
    }

    /**
     * The {@link #dominant} color, then the strongest hue group that shares no hue with it and also covers at least 5%
     * of the cover. Covers without such a second color get the main one twice.
     */
    public static int[] dominantPair(BufferedImage image) {
        if (image == null) return new int[] {FALLBACK, FALLBACK};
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
        if (total == 0) return new int[] {FALLBACK, FALLBACK};

        if (colorful * 100 >= total * MIN_COLORFUL_PERCENT) {
            int[] scores = new int[HUES];
            int bestHue = 0;
            for (int i = 0; i < HUES; i++) {
                scores[i] = hueCounts[(i + HUES - 1) % HUES] + hueCounts[i] + hueCounts[(i + 1) % HUES];
                if (scores[i] > scores[bestHue]) bestHue = i;
            }
            int secondHue = -1;
            for (int i = 0; i < HUES; i++) {
                // Groups are three hues wide, so centers 3 apart are the closest that share none.
                int apart = Math.abs(i - bestHue);
                if (Math.min(apart, HUES - apart) >= 3 && scores[i] * 100 >= total * MIN_COLORFUL_PERCENT
                        && (secondHue < 0 || scores[i] > scores[secondHue])) secondHue = i;
            }
            int main = average(bestHue, hueCounts, hueReds, hueGreens, hueBlues);
            return new int[] {main, secondHue < 0 ? main : average(secondHue, hueCounts, hueReds, hueGreens, hueBlues)};
        }
        int n = counts[best];
        int shade = rgb((int) (reds[best] / n), (int) (greens[best] / n), (int) (blues[best] / n));
        return new int[] {shade, shade};
    }

    /** The average color of a hue group and its two neighbours. */
    private static int average(int center, int[] counts, long[] reds, long[] greens, long[] blues) {
        long n = 0, r = 0, g = 0, b = 0;
        for (int i = center - 1; i <= center + 1; i++) {
            int h = (i + HUES) % HUES;
            n += counts[h];
            r += reds[h];
            g += greens[h];
            b += blues[h];
        }
        return rgb((int) (r / n), (int) (g / n), (int) (b / n));
    }

    /** Disc art is drawn on a grid this many "pixels" wide. */
    static final int DISC = 26;
    /** A disc turns at 33\u2153 rpm, in this many steps per turn. */
    public static final int DISC_STEPS = 12;
    private static final long DISC_TURN_MS = 1800;

    /** Which step of its turn every disc is in. */
    public static int discStep(long now) {
        return (int) (now % DISC_TURN_MS * DISC_STEPS / DISC_TURN_MS);
    }

    /**
     * The picture for a song without a cover: a pixel-art music disc. Everything that varies comes from the song's hash,
     * so every player sees the same disc.
     */
    public static BufferedImage disc(String title, String artist) {
        return disc(title, artist, 0);
    }

    /** The disc with its label turned {@code step} steps clockwise. The reflection on the record stays where it is. */
    public static BufferedImage disc(String title, String artist, int step) {
        double turn = step % DISC_STEPS * 2 * Math.PI / DISC_STEPS, cos = Math.cos(turn), sin = Math.sin(turn);
        Random random = new Random(PlayerStats.hash(title + '\0' + artist));
        float hue = random.nextFloat();
        float other = hue + 0.3f + random.nextFloat() * 0.4f; // at least 108 degrees away
        int first = Color.HSBtoRGB(hue, 0.8f, 0.95f), second = Color.HSBtoRGB(other, 0.75f, 0.85f);
        // Saturation times brightness stays under MIN_CHROMA, so the tint never becomes one of the card's colors.
        int tint = Color.HSBtoRGB(random.nextBoolean() ? hue : other, 0.55f, 0.27f);
        int pattern = random.nextInt(8);
        double shine = random.nextDouble() * Math.PI;

        BufferedImage image = new BufferedImage(CardAssets.ART_SIZE, CardAssets.ART_SIZE, BufferedImage.TYPE_INT_ARGB);
        int cell = CardAssets.ART_SIZE / DISC;
        for (int y = 0; y < CardAssets.ART_SIZE; y++) {
            for (int x = 0; x < CardAssets.ART_SIZE; x++) {
                // Position of this "pixel" from the middle of the record, in half pixels: always odd numbers.
                int dx = x / cell * 2 + 1 - DISC, dy = y / cell * 2 + 1 - DISC;
                double radius = Math.sqrt(dx * dx + dy * dy) / 2;
                int color;
                if (radius > 12.3) {
                    color = tint;
                } else if (radius > 11.4) {
                    color = dx + dy < 0 ? 0xff55555f : 0xff08080a; // rim, lit from the top left
                } else if (radius > 6.4) {
                    boolean groove = (int) radius % 2 == 1;
                    // Two opposite wedges of reflected light, fading out at their sides.
                    double glint = Math.abs(Math.cos(Math.atan2(dy, dx) - shine));
                    color = glint > 0.97 ? groove ? 0xff8b8b99 : 0xff55555f
                            : glint > 0.88 ? groove ? 0xff55555f : 0xff2e2e36
                            : groove ? 0xff2e2e36 : 0xff17171c;
                } else if (radius > 1.5) {
                    color = labelSecond(pattern, dx * cos + dy * sin, dy * cos - dx * sin, radius) ? second : first;
                } else {
                    color = tint; // the center hole
                }
                image.setRGB(x, y, color);
            }
        }
        return image;
    }

    /** Which of the label's two colors a pixel gets. Each pattern gives both enough room to become card colors. */
    private static boolean labelSecond(int pattern, double dx, double dy, double radius) {
        return switch (pattern) {
            case 0 -> dy > 0;                                               // halves
            case 1 -> dx + dy > 0;                                          // diagonal halves
            case 2 -> radius > 4.6 || Math.hypot(dx, dy + 6) < 2.5;        // outer ring, and a dot to see it turn
            case 3 -> dx * dy > 0;                                          // quarters
            case 4 -> dy + 1 - 8 * Math.floor((dy + 1) / 8) >= 4;           // stripes
            case 5 -> (Math.floor((dx + 1) / 6) + Math.floor((dy + 1) / 6)) % 2 != 0; // checks
            case 6 -> Math.abs(dx) <= 3 || Math.abs(dy) <= 3;               // cross
            default -> Math.floorMod((int) Math.floor((Math.atan2(dy, dx) + radius * 0.45) * 3 / Math.PI), 2) == 1; // swirl
        };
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

    /**
     * How wide a cover is while it turns over to the next one, as the fade goes from 0 to 1: full, a line halfway, full
     * again. The new cover is the one showing from 0.5.
     */
    public static float turn(float amount) {
        return Math.abs(1 - 2 * amount);
    }

    /** How an overhead card looks from some distance: opacity of the progress bar and the text, its width and size. */
    public record Look(float bar, float text, float width, float scale) {}
    public static final Look NEAR = new Look(1, 1, WIDTH, 1);

    /**
     * Everything up to 8 blocks. By 10 the progress bar is gone. From 16 to 19 the card narrows to a square around the
     * cover and grows, so the cover can still be made out from far away.
     */
    public static Look look(double distance) {
        float narrow = ease((distance - 16) / 3);
        return new Look(1 - ease((distance - 8) / 2), 1 - ease(narrow / 0.75), WIDTH - (WIDTH - HEIGHT) * narrow, 1 + 0.8f * narrow);
    }

    /** More than this many of its own heights and a card stays where it was, under the others. */
    private static final float MAX_LIFT = 3;

    /**
     * Keeps cards from covering each other. {@code rects} are {left, bottom, right, top} as seen on screen, y up,
     * nearest first. Returns how far up each one has to move to clear all the cards placed before it.
     */
    public static float[] stack(float[][] rects) {
        float[] lifts = new float[rects.length];
        float[][] placed = new float[rects.length][];
        for (int i = 0; i < rects.length; i++) {
            float[] r = rects[i];
            float height = r[3] - r[1], gap = height * 0.08f, lift = 0;
            for (int j = 0; j < i && lift <= MAX_LIFT * height; j++) {
                float[] p = placed[j];
                if (r[0] < p[2] + gap && r[2] > p[0] - gap && r[1] + lift < p[3] + gap * 0.99f && r[3] + lift > p[1] - gap * 0.99f) {
                    lift = p[3] + gap - r[1];
                    j = -1; // the new spot may hit a card already passed
                }
            }
            if (lift > MAX_LIFT * height) lift = 0;
            lifts[i] = lift;
            placed[i] = new float[] {r[0], r[1] + lift, r[2], r[3] + lift};
        }
        return lifts;
    }

    /** The border color for people sharing an artist: bright, so it stands out on any card background. */
    public static int matchColor(String artist) {
        return java.awt.Color.HSBtoRGB(Math.floorMod(PlayerStats.hash(artist), 360L) / 360f, 0.5f, 1f) & 0xffffff;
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

    /**
     * The background color at horizontal position x (0..1) while one card's left-to-right colors give way to the next's.
     */
    public static int fade(int[] from, int[] to, float progress, float x) {
        return mix(mix(from[0], from[1], x), mix(to[0], to[1], x), gradient(progress, x));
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
