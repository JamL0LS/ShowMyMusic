package dev.listeningtags.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.listeningtags.ListeningTags;
import dev.listeningtags.MusicApi;
import dev.listeningtags.Track;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;

/** Downloads album covers, or draws a music disc for songs without one, and keeps them as GPU textures. */
public final class CardAssets {
    /** Covers are cropped square and resized to this many pixels. */
    public static final int ART_SIZE = 104;
    /** About 11 MB of covers. Must stay above the number on screen at once, or they'd keep evicting each other. */
    private static final int MAX_CACHED = 256;
    private static final int MAX_DOWNLOAD_BYTES = 4 * 1024 * 1024;
    private static final int MAX_IMAGE_SIDE = 4096, MAX_IMAGE_PIXELS = 16_000_000;
    private static final long RETRY_FAILED_MS = 60_000;

    /** Least recently used first, so the oldest cover is evicted when the cache is full. */
    private static final Map<String, Art> CACHE = new LinkedHashMap<>(MAX_CACHED, 0.75f, true);
    private static final Art NO_ART = new Art();
    private static ResourceLocation white;
    private static int nextTextureId;

    public static final class Art {
        public ResourceLocation texture;
        /** The card's left and right colors. */
        private int color = CardPainter.FALLBACK, color2 = CardPainter.FALLBACK;
        public long readyAt;
        private long requestedAt, retryAfter;
        private boolean loading, failed, disposed;
        /** Only for discs: the song, and the picture for each step of a turn, each made when a card first needs it. */
        private String title, artist;
        private ResourceLocation[] steps;

        /** The picture for a card right now: covers stay as they are, discs turn. */
        public ResourceLocation turning(long now) {
            if (title == null) return texture;
            if (steps == null) {
                steps = new ResourceLocation[CardPainter.DISC_STEPS];
                steps[0] = texture;
            }
            int step = CardPainter.discStep(now); // one new picture at most per frame: drawing all at once stutters
            if (steps[step] == null) steps[step] = upload(CardPainter.disc(title, artist, step), CardPainter.DISC);
            return steps[step];
        }

        public boolean ready() {
            return !loading;
        }

        public int[] colors() {
            return new int[] {color, color2};
        }

        /**
         * Card colors. A cover replacing the song's disc blends in from the disc's colors. Otherwise, if the picture
         * arrived after the fade had already started, blend in from the fallback.
         */
        public int[] background(Art disc, long now, long changedAt) {
            boolean overDisc = disc != null && disc != this;
            if (!overDisc && readyAt <= changedAt + CardPainter.ART_WAIT_MS) return colors();
            int[] from = overDisc ? disc.colors() : NO_ART.colors();
            float amount = CardPainter.ease((now - readyAt) / (double) CardPainter.FADE_MS);
            return new int[] {CardPainter.mix(from[0], color, amount), CardPainter.mix(from[1], color2, amount)};
        }
    }

    public static Art shown(Track track) {
        return shown(track.artwork(), track.title(), track.artist());
    }

    /**
     * What to show for a song: its cover, or else its music disc. While a cover has only just started loading it's
     * neither (no texture), unless the disc was already made, so it doesn't drop to the placeholder and back.
     */
    public static Art shown(String url, String title, String artist) {
        Art cover = get(url);
        if (cover.texture != null || title.isEmpty()) return cover;
        Art disc = disc(title, artist);
        if (disc != null) return disc;
        long now = System.currentTimeMillis();
        boolean waiting = !url.isBlank() && !cover.failed;
        if (waiting && now - cover.requestedAt < CardPainter.ART_WAIT_MS) return cover;

        BufferedImage image = CardPainter.disc(title, artist);
        int[] colors = CardPainter.dominantPair(image);
        disc = new Art();
        disc.texture = upload(image, CardPainter.DISC); // one texel per "pixel" of the art is all it needs
        disc.title = title;
        disc.artist = artist;
        disc.color = CardPainter.background(colors[0]);
        disc.color2 = CardPainter.background(colors[1]);
        disc.readyAt = waiting ? now : 0; // fade in only where the placeholder was up
        CACHE.put(discKey(title, artist), disc);
        trim();
        return disc;
    }

    /** The song's disc if one was made, else null. */
    public static Art disc(String title, String artist) {
        return CACHE.get(discKey(title, artist));
    }

    /** Never a cover's key: those are https links. */
    private static String discKey(String title, String artist) {
        return "disc:" + title + '\0' + artist;
    }

    /** Returns the cover for a URL, starting a background download the first time it is asked for. */
    public static Art get(String url) {
        if (url.isBlank()) return NO_ART;
        Art art = CACHE.computeIfAbsent(url, ignored -> new Art());
        long now = System.currentTimeMillis();
        if (art.requestedAt == 0) art.requestedAt = now;
        if (art.texture == null && !art.loading && now >= art.retryAfter) startDownload(url, art, now);
        trim();
        return art;
    }

    /** Keeps GPU memory bounded. An evicted picture that is still visible is just downloaded or drawn again. */
    private static void trim() {
        while (CACHE.size() > MAX_CACHED) {
            Iterator<Art> oldest = CACHE.values().iterator();
            dispose(oldest.next());
            oldest.remove();
        }
    }

    private static void startDownload(String url, Art art, long now) {
        art.loading = true;
        try {
            ClientMod.WORKER.execute(() -> {
                BufferedImage image = null;
                try {
                    image = readArt(MusicApi.download(url, MAX_DOWNLOAD_BYTES));
                } catch (Exception ignored) {
                    // Failed covers show the placeholder and are retried later.
                }
                BufferedImage result = image;
                int[] colors = CardPainter.dominantPair(result);
                int color = CardPainter.background(colors[0]), color2 = CardPainter.background(colors[1]);

                // Textures can only be created on the render thread.
                Minecraft.getInstance().execute(() -> {
                    if (art.disposed) return;
                    art.loading = false;
                    art.retryAfter = System.currentTimeMillis() + RETRY_FAILED_MS;
                    art.failed = result == null;
                    if (result == null) return;
                    art.texture = upload(result, ART_SIZE);
                    art.color = color;
                    art.color2 = color2;
                    art.readyAt = System.currentTimeMillis();
                });
            });
        } catch (RejectedExecutionException queueFull) {
            art.loading = false;
            art.retryAfter = now + 1000;
        }
    }

    /** Uploads an ART_SIZE picture as a size x size texture, keeping every (ART_SIZE / size)th pixel. */
    private static ResourceLocation upload(BufferedImage image, int size) {
        NativeImage pixels = new NativeImage(size, size, false);
        int step = ART_SIZE / size;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                ClientCompat.setPixelArgb(pixels, x, y, image.getRGB(x * step, y * step));
            }
        }
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(ListeningTags.ID, "art/" + nextTextureId++);
        //#if MC >= 26.4
        ClientCompat.register(id, "Show My Music cover", pixels);
        //#else
        Minecraft.getInstance().getTextureManager().register(id, ClientCompat.texture("Show My Music cover", pixels));
        //#endif
        return id;
    }

    /** A 1x1 white texture, used to draw solid colored rectangles. */
    public static ResourceLocation white() {
        if (white == null) {
            NativeImage pixel = new NativeImage(1, 1, false);
            ClientCompat.setPixelArgb(pixel, 0, 0, -1);
            white = ResourceLocation.fromNamespaceAndPath(ListeningTags.ID, "white");
            //#if MC >= 26.4
            ClientCompat.register(white, "Show My Music white", pixel);
            //#else
            Minecraft.getInstance().getTextureManager().register(white, ClientCompat.texture("Show My Music white", pixel));
            //#endif
        }
        return white;
    }

    /** Decodes an image, rejecting huge ones before they are loaded, and crops it to a centered square. */
    public static BufferedImage readArt(byte[] bytes) throws IOException {
        ImageIO.setUseCache(false);
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Unsupported album image");
            ImageReader reader = readers.next();
            try {
                reader.setInput(input);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > MAX_IMAGE_SIDE || h > MAX_IMAGE_SIDE || (long) w * h > MAX_IMAGE_PIXELS) {
                    throw new IOException("Album image is too large");
                }
                BufferedImage source = reader.read(0);
                BufferedImage result = new BufferedImage(ART_SIZE, ART_SIZE, BufferedImage.TYPE_INT_ARGB);
                int side = Math.min(w, h), x = (w - side) / 2, y = (h - side) / 2;
                Graphics2D g = result.createGraphics();
                g.drawImage(source, 0, 0, ART_SIZE, ART_SIZE, x, y, x + side, y + side, null);
                g.dispose();
                return result;
            } finally {
                reader.dispose();
            }
        }
    }

    public static void clear() {
        CACHE.values().forEach(CardAssets::dispose);
        CACHE.clear();
        if (white != null) release(white);
        white = null;
    }

    private static void dispose(Art art) {
        art.disposed = true;
        if (art.texture != null) release(art.texture);
        if (art.steps != null) for (int i = 1; i < art.steps.length; i++) if (art.steps[i] != null) release(art.steps[i]); // step 0 is the texture
    }

    private static void release(ResourceLocation texture) {
        //#if MC >= 26.4
        ClientCompat.release(texture);
        //#else
        Minecraft.getInstance().getTextureManager().release(texture);
        //#endif
    }
}
