package dev.listeningtags.client;

import static dev.listeningtags.client.CardPainter.HEIGHT;
import static dev.listeningtags.client.CardPainter.WIDTH;

import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.listeningtags.Track;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

/**
 * Draws the music card in its own 480x132 coordinate space: cover art on the left,
 * then the title, artist and progress bar. Layers are drawn in order, without depth testing.
 */
public final class MusicCardRenderer {
    private static final MultiBufferSource.BufferSource BUFFERS = MultiBufferSource.immediate(new ByteBufferBuilder(32768));
    private static final int WHITE = 0xffffff;
    private static final float INVISIBLE = 0.02f;
    private static final float TEXT_LEFT = 136, TEXT_WIDTH = 322;
    /** Size of one "pixel" in the stepped corners. */
    private static final float BEVEL = 6;
    /** Column edges for the background: 20-unit strips for the color sweep, split finer at the corner steps. */
    private static final List<Float> COLUMNS = columns();

    /** The card floating above a player's head. */
    public static void draw(CardTransition state, Matrix4f pose, long now) {
        drawTransition(state, pose, now, true);
    }

    /** Sets up the GPU state for drawing cards in the world, after the level has rendered. */
    static void beginWorld(Matrix4f modelViewMatrix) {
        var modelView = com.mojang.blaze3d.systems.RenderSystem.getModelViewStack();
        modelView.pushMatrix().mul(modelViewMatrix);
        //#if MC < 1.21.2
        com.mojang.blaze3d.systems.RenderSystem.applyModelViewMatrix();
        //#endif
        com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
    }

    static void endWorld() {
        com.mojang.blaze3d.systems.RenderSystem.getModelViewStack().popMatrix();
        //#if MC < 1.21.2
        com.mojang.blaze3d.systems.RenderSystem.applyModelViewMatrix();
        //#endif
    }

    /** The first-person popup at (x, y) in GUI coordinates, scaled from the card's 480-wide space. */
    public static void drawPopup(net.minecraft.client.gui.GuiGraphics graphics, CardTransition state, float x, float y, float scale,
                                 long now, boolean crossfade) {
        Matrix4f pose = new Matrix4f(graphics.pose().last().pose()).translate(x, y, 0).scale(scale, scale, 1);
        graphics.flush();
        com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
        try {
            drawPopup(state, pose, now, crossfade);
        } finally {
            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
        }
    }

    /** Crossfades only when the song changed while the popup was already on screen. */
    private static void drawPopup(CardTransition state, Matrix4f matrix, long now, boolean crossfade) {
        if (crossfade) {
            drawTransition(state, matrix, now, false);
            return;
        }
        CardAssets.Art art = CardAssets.get(state.current.artwork());
        int color = CardPainter.mix(CardPainter.FALLBACK, art.color, artworkReveal(art, now));
        try {
            panel(matrix, color, color, 1, 1, false);
            content(state.current, art, state.positionAt(now), matrix, now, 1, 1);
        } finally {
            BUFFERS.endBatch();
        }
    }

    private static void drawTransition(CardTransition state, Matrix4f pose, long now, boolean overhead) {
        CardAssets.Art current = CardAssets.get(state.current.artwork());
        float t = state.amount(now, current.ready());
        boolean fadingOut = state.previous.active() && t < 1;
        boolean fadingIn = state.current.active();
        CardAssets.Art previous = fadingOut ? CardAssets.get(state.previous.artwork()) : current;

        // Song-to-song changes keep the card solid. Starting or stopping fades the whole card.
        float opacity = fadingOut && fadingIn ? 1 : fadingIn ? t : 1 - t;
        if (opacity < INVISIBLE) return;

        try {
            // Overhead cards are centered horizontally and sit just above the name tag.
            Matrix4f matrix = overhead ? new Matrix4f(pose).translate(-WIDTH / 2f, -HEIGHT + state.entranceOffset(t), 0) : pose;
            int oldColor = fadingOut ? previous.color : current.background(now, state.changedAt);
            int newColor = fadingIn ? current.background(now, state.changedAt) : oldColor;
            panel(matrix, oldColor, newColor, t, opacity, overhead);
            if (fadingOut) {
                float coverAlpha = fadingIn ? 1 : 1 - t;
                content(state.previous, previous, state.previousPositionAt(now), matrix, now, 1 - t, coverAlpha);
            }
            if (fadingIn) content(state.current, current, state.positionAt(now), matrix, now, t, t);
        } finally {
            BUFFERS.endBatch();
        }
    }

    /**
     * The background, sweeping from the old color to the new one, plus the frame around the cover.
     * Corners are cut in two pixel steps. The popup sits flush against the left edge of the screen,
     * so only overhead cards step their left corners.
     */
    private static void panel(Matrix4f matrix, int oldColor, int newColor, float progress, float opacity, boolean bevelLeft) {
        for (int i = 0; i + 1 < COLUMNS.size(); i++) {
            float x0 = COLUMNS.get(i), x1 = COLUMNS.get(i + 1);
            float inset = cornerInset(x0, bevelLeft);
            int left = CardPainter.mix(oldColor, newColor, CardPainter.gradient(progress, x0 / WIDTH));
            int right = CardPainter.mix(oldColor, newColor, CardPainter.gradient(progress, x1 / WIDTH));
            quad(matrix, CardAssets.white(), x0, inset, x1, HEIGHT - inset, 0, left, right, opacity);
        }
        float frameAlpha = opacity * 0.35f;
        fill(matrix, 12, 12, 120, 14, 0, WHITE, frameAlpha);   // top
        fill(matrix, 12, 118, 120, 120, 0, WHITE, frameAlpha); // bottom
        fill(matrix, 12, 14, 14, 118, 0, WHITE, frameAlpha);   // left
        fill(matrix, 118, 14, 120, 118, 0, WHITE, frameAlpha); // right
    }

    private static List<Float> columns() {
        List<Float> edges = new ArrayList<>(List.of(0f, BEVEL, 2 * BEVEL));
        for (int x = 20; x < WIDTH - 2 * BEVEL; x += 20) edges.add((float) x);
        edges.addAll(List.of(WIDTH - 2 * BEVEL, WIDTH - BEVEL, (float) WIDTH));
        return edges;
    }

    /** How far a column starting at x is cut back from the top and bottom edges. */
    static float cornerInset(float x, boolean bevelLeft) {
        if (x >= WIDTH - BEVEL) return 2 * BEVEL;
        if (x >= WIDTH - 2 * BEVEL) return BEVEL;
        if (!bevelLeft) return 0;
        if (x < BEVEL) return 2 * BEVEL;
        if (x < 2 * BEVEL) return BEVEL;
        return 0;
    }

    private static float artworkReveal(CardAssets.Art art, long now) {
        return CardPainter.ease((now - art.readyAt) / (double) CardPainter.FADE_MS);
    }

    private static void content(Track track, CardAssets.Art art, long progress, Matrix4f matrix, long now,
                                float alpha, float coverAlpha) {
        if (alpha < INVISIBLE && coverAlpha < INVISIBLE) return;

        if (art.texture != null) {
            quad(matrix, art.texture, 14, 14, 118, 118, 0, WHITE, WHITE, coverAlpha * artworkReveal(art, now));
        } else {
            // Music-note placeholder: stem, flag and note head.
            fill(matrix, 61, 44, 67, 82, 0, WHITE, coverAlpha);
            fill(matrix, 61, 44, 82, 50, 0, WHITE, coverAlpha);
            fill(matrix, 49, 76, 67, 88, 0, WHITE, coverAlpha);
        }

        // Last.fm doesn't report playback position, so there's no progress bar.
        // Without one, center the title and artist vertically; with one, keep them above it.
        boolean hasProgress = track.duration() > 0 && progress >= 0;
        float titleY = hasProgress ? 20 : 41;
        double seconds = now / 1000.0;
        text(track.title(), TEXT_LEFT, titleY, 3.2f, TEXT_WIDTH, alpha, seconds, matrix);
        text(track.artist(), TEXT_LEFT, titleY + 34, 2.2f, TEXT_WIDTH, alpha, seconds, matrix);
        if (!hasProgress) return;
        String elapsed = CardPainter.time(progress), total = CardPainter.time(track.duration());
        Font font = Minecraft.getInstance().font;
        float barLeft = TEXT_LEFT + font.width(elapsed) * 1.25f + 12;
        float totalLeft = TEXT_LEFT + TEXT_WIDTH - font.width(total) * 1.25f;
        float barRight = Math.max(barLeft, totalLeft - 12);
        float played = (float) Math.clamp(progress / (double) track.duration(), 0, 1);

        text(elapsed, TEXT_LEFT, 102, 1.25f, 100, alpha, 0, matrix);
        text(total, totalLeft, 102, 1.25f, 100, alpha, 0, matrix);
        fill(matrix, barLeft, 105, barRight, 111, 0.03f, WHITE, alpha * 0.25f);
        fill(matrix, barLeft, 105, barLeft + (barRight - barLeft) * played, 111, 0.04f, WHITE, alpha);
    }

    /** Draws one line of text, scrolling it back and forth if it doesn't fit in {@code width}. */
    private static void text(String value, float x, float y, float scale, float width, float alpha, double seconds, Matrix4f matrix) {
        if (alpha < INVISIBLE || value.isEmpty()) return;
        Font font = Minecraft.getInstance().font; // fetched each time so resource-pack fonts apply
        float available = width / scale;
        int overflow = Math.max(0, Math.round(font.width(value) * scale - width));
        float offset = (float) (CardPainter.scroll(overflow, seconds) / scale);
        Matrix4f textMatrix = new Matrix4f(matrix).translate(x, y, 0.05f).scale(scale, scale, 1);

        // Route glyphs through ClippedText so letters scrolling past the edge get cut off cleanly.
        Map<RenderType, ClippedText> clipped = new HashMap<>();
        MultiBufferSource source = type -> clipped
                .computeIfAbsent(type, key -> new ClippedText(null, textMatrix, 0, available))
                .target(BUFFERS.getBuffer(type));
        int color = (Math.clamp(Math.round(alpha * 255), 5, 255) << 24) | WHITE;
        font.drawInBatch(value, -offset, 0, color, false, new Matrix4f(), source, Font.DisplayMode.SEE_THROUGH, 0, LightTexture.FULL_BRIGHT);
    }

    private static void fill(Matrix4f matrix, float x0, float y0, float x1, float y1, float z, int color, float alpha) {
        quad(matrix, CardAssets.white(), x0, y0, x1, y1, z, color, color, alpha);
    }

    /** A textured rectangle with a horizontal color gradient. */
    private static void quad(Matrix4f matrix, ResourceLocation texture, float x0, float y0, float x1, float y1, float z,
                             int leftColor, int rightColor, float alpha) {
        if (alpha < INVISIBLE || x1 <= x0) return;
        VertexConsumer out = BUFFERS.getBuffer(ClientCompat.cardLayer(texture));
        vertex(out, matrix, x0, y0, z, leftColor, alpha, 0, 0);
        vertex(out, matrix, x0, y1, z, leftColor, alpha, 0, 1);
        vertex(out, matrix, x1, y1, z, rightColor, alpha, 1, 1);
        vertex(out, matrix, x1, y0, z, rightColor, alpha, 1, 0);
    }

    private static void vertex(VertexConsumer out, Matrix4f matrix, float x, float y, float z, int rgb, float alpha, float u, float v) {
        int a = Math.clamp(Math.round(alpha * 255), 0, 255);
        out.addVertex(matrix, x, y, z)
                .setColor(CardPainter.red(rgb), CardPainter.green(rgb), CardPainter.blue(rgb), a)
                .setUv(u, v)
                .setLight(LightTexture.FULL_BRIGHT);
    }
}
