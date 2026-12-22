package dev.listeningtags.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.listeningtags.ListeningTags;
import dev.listeningtags.MusicApi;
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

/** Downloads album covers and keeps them as GPU textures. */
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
        public int color = CardPainter.FALLBACK;
        public long readyAt;
        private long retryAfter;
        private boolean loading, disposed;

        public boolean ready() {
            return !loading;
        }

        /** Card color. If the cover arrived after the fade had already started, blend in from the fallback. */
        public int background(long now, long changedAt) {
            if (readyAt <= changedAt + CardPainter.ART_WAIT_MS) return color;
            return CardPainter.mix(CardPainter.FALLBACK, color, CardPainter.ease((now - readyAt) / (double) CardPainter.FADE_MS));
        }
    }

    /** Returns the cover for a URL, starting a background download the first time it is asked for. */
    public static Art get(String url) {
        if (url.isBlank()) return NO_ART;
        Art art = CACHE.computeIfAbsent(url, ignored -> new Art());
        long now = System.currentTimeMillis();
        if (art.texture == null && !art.loading && now >= art.retryAfter) startDownload(url, art, now);

        // Keep GPU memory bounded. An evicted cover that is still visible just downloads again.
        while (CACHE.size() > MAX_CACHED) {
            Iterator<Art> oldest = CACHE.values().iterator();
            dispose(oldest.next());
            oldest.remove();
        }
        return art;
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
                int color = result == null ? CardPainter.FALLBACK : CardPainter.background(CardPainter.dominant(result));

                // Textures can only be created on the render thread.
                Minecraft.getInstance().execute(() -> {
                    if (art.disposed) return;
                    art.loading = false;
                    art.retryAfter = System.currentTimeMillis() + RETRY_FAILED_MS;
                    if (result == null) return;
                    art.texture = upload(result);
                    art.color = color;
                    art.readyAt = System.currentTimeMillis();
                });
            });
        } catch (RejectedExecutionException queueFull) {
            art.loading = false;
            art.retryAfter = now + 1000;
        }
    }

    private static ResourceLocation upload(BufferedImage image) {
        NativeImage pixels = new NativeImage(ART_SIZE, ART_SIZE, false);
        for (int y = 0; y < ART_SIZE; y++) {
            for (int x = 0; x < ART_SIZE; x++) {
                ClientCompat.setPixelArgb(pixels, x, y, image.getRGB(x, y));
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
    }

    private static void release(ResourceLocation texture) {
        //#if MC >= 26.4
        ClientCompat.release(texture);
        //#else
        Minecraft.getInstance().getTextureManager().release(texture);
        //#endif
    }
}
