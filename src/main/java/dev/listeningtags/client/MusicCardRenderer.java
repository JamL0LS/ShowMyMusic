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
//#if MC < 26.2
import net.minecraft.client.renderer.MultiBufferSource;
    //#endif
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

/**
 * Draws the music card in its own 480x132 coordinate space: cover art on the left,
 * then the title, artist and progress bar. Layers are drawn in order, without depth testing.
 */
public final class MusicCardRenderer {
    //#if MC >= 26.2
    /** Where world cards are submitted this frame; set by the loader's level render hook. */
    public static net.minecraft.client.renderer.SubmitNodeCollector collector;
    /** Submission order within the frame, so later layers draw on top. */
    private static int order;
    //#else
    private static final MultiBufferSource.BufferSource BUFFERS = MultiBufferSource.immediate(new ByteBufferBuilder(32768));
    //#endif
    private static final int WHITE = 0xffffff;
    private static final float INVISIBLE = 0.02f;
    private static final float TEXT_LEFT = 136, TEXT_WIDTH = 322;
    /** Size of one "pixel" in the stepped corners. */
    private static final float BEVEL = 6;
    /** Column edges for the background: 20-unit strips for the color sweep, split finer at the corner steps. */
    private static final List<Float> COLUMNS = columns();

    /** The card floating above a player's head. */
    public static void draw(CardTransition state, Matrix4f pose, long now) {
        // Overhead cards are centered horizontally and sit just above the name tag.
        float t = state.amount(now, CardAssets.get(state.current.artwork()).ready());
        Matrix4f matrix = new Matrix4f(pose).translate(-WIDTH / 2f, -HEIGHT + state.entranceOffset(t), 0);
        //#if MC >= 26.2
        drawTransition(state, new SubmitCanvas(matrix), now, true);
        //#else
        drawTransition(state, new BufferCanvas(matrix), now, true);
        //#endif
    }

    /** Sets up the GPU state for drawing cards in the world, after the level has rendered. */
    static void beginWorld(Matrix4f modelViewMatrix) {
        //#if MC >= 26.2
        order = 0; // submitted geometry gets the camera rotation from the level renderer
        //#else
        var modelView = com.mojang.blaze3d.systems.RenderSystem.getModelViewStack();
        // Replace rather than multiply: on some versions the stack already holds the camera rotation here, which
        // would turn the card twice and swing it away as the camera turns.
        modelView.pushMatrix().set(modelViewMatrix);
        //#if MC < 1.21.2
        com.mojang.blaze3d.systems.RenderSystem.applyModelViewMatrix();
        //#endif
        //#if MC < 1.21.5
        com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
        //#endif
        //#endif
    }

    static void endWorld() {
        //#if MC < 26.2
        com.mojang.blaze3d.systems.RenderSystem.getModelViewStack().popMatrix();
        //#if MC < 1.21.2
        com.mojang.blaze3d.systems.RenderSystem.applyModelViewMatrix();
        //#endif
        //#endif
    }

    /** The first-person popup at (x, y) in GUI coordinates, scaled from the card's 480-wide space. */
    public static void drawPopup(net.minecraft.client.gui.GuiGraphics graphics, CardTransition state, float x, float y, float scale,
                                 long now, boolean crossfade) {
        //#if MC >= 1.21.6
        // GUI drawing is recorded and drawn later since 1.21.6, so the popup goes through GuiGraphics.
        CardCanvas canvas = new GuiCardCanvas(graphics, x, y, scale);
        //#else
        Matrix4f pose = new Matrix4f(graphics.pose().last().pose()).translate(x, y, 0).scale(scale, scale, 1);
        graphics.flush();
        CardCanvas canvas = new BufferCanvas(pose);
        //#endif
        //#if MC < 1.21.5
        com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
        //#endif
        try {
            drawPopup(state, canvas, now, crossfade);
        } finally {
            //#if MC < 1.21.5
            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            //#endif
        }
    }

    /** Crossfades only when the song changed while the popup was already on screen. */
    private static void drawPopup(CardTransition state, CardCanvas canvas, long now, boolean crossfade) {
        if (crossfade) {
            drawTransition(state, canvas, now, false);
            return;
        }
        CardAssets.Art art = CardAssets.shown(state.current);
        // Change time 0 means a new picture always fades in here.
        int[] colors = art.background(CardAssets.disc(state.current.title(), state.current.artist()), now, 0);
        try {
            panel(canvas, colors, colors, 1, 1, false);
            content(state.current, art, state.positionAt(now), canvas, now, 1, 1);
        } finally {
            canvas.finish();
        }
    }

    private static void drawTransition(CardTransition state, CardCanvas canvas, long now, boolean overhead) {
        // The fade waits for the cover itself, not for whatever stands in for it.
        float t = state.amount(now, CardAssets.get(state.current.artwork()).ready());
        CardAssets.Art current = CardAssets.shown(state.current);
        boolean fadingOut = state.previous.active() && t < 1;
        boolean fadingIn = state.current.active();
        CardAssets.Art previous = fadingOut ? CardAssets.shown(state.previous) : current;

        // Song-to-song changes keep the card solid. Starting or stopping fades the whole card.
        float opacity = fadingOut && fadingIn ? 1 : fadingIn ? t : 1 - t;
        if (opacity < INVISIBLE) return;
        //#if MC >= 26.2
        // Based on how solid the card is, not on t: t restarts at 0 on a song change while the card stays solid.
        if (canvas instanceof SubmitCanvas submit && opacity > 0.5f) submit.depthPlate();
        //#endif

        try {
            int[] shown = current.background(CardAssets.disc(state.current.title(), state.current.artist()), now, state.changedAt);
            int[] oldColors = fadingOut ? previous.colors() : shown;
            int[] newColors = fadingIn ? shown : oldColors;
            panel(canvas, oldColors, newColors, t, opacity, overhead);
            if (fadingOut) {
                float coverAlpha = fadingIn ? 1 : 1 - t;
                content(state.previous, previous, state.previousPositionAt(now), canvas, now, 1 - t, coverAlpha);
            }
            if (fadingIn) content(state.current, current, state.positionAt(now), canvas, now, t, t);
        } finally {
            canvas.finish();
        }
    }

    /**
     * The background, fading from left to right and sweeping from the old colors to the new ones, plus the frame around the cover.
     * Corners are cut in two pixel steps. The popup sits flush against the left edge of the screen,
     * so only overhead cards step their left corners.
     */
    private static void panel(CardCanvas canvas, int[] oldColors, int[] newColors, float progress, float opacity, boolean bevelLeft) {
        for (int i = 0; i + 1 < COLUMNS.size(); i++) {
            float x0 = COLUMNS.get(i), x1 = COLUMNS.get(i + 1);
            float inset = cornerInset(x0, bevelLeft);
            int left = CardPainter.fade(oldColors, newColors, progress, x0 / WIDTH);
            int right = CardPainter.fade(oldColors, newColors, progress, x1 / WIDTH);
            canvas.quad(null, x0, inset, x1, HEIGHT - inset, 0, left, right, opacity);
        }
        float frameAlpha = opacity * 0.35f;
        // Draw the background now: before 1.21.5 the buffer sorts quads by distance from the camera, which can put
        // background strips over the frame and the placeholder note.
        canvas.flush();
        fill(canvas, 12, 12, 120, 14, 0, WHITE, frameAlpha);   // top
        fill(canvas, 12, 118, 120, 120, 0, WHITE, frameAlpha); // bottom
        fill(canvas, 12, 14, 14, 118, 0, WHITE, frameAlpha);   // left
        fill(canvas, 118, 14, 120, 118, 0, WHITE, frameAlpha); // right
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

    private static void content(Track track, CardAssets.Art art, long progress, CardCanvas canvas, long now,
                                float alpha, float coverAlpha) {
        if (alpha < INVISIBLE && coverAlpha < INVISIBLE) return;

        if (art.texture != null) {
            float reveal = artworkReveal(art, now);
            CardAssets.Art disc = CardAssets.disc(track.title(), track.artist());
            if (disc != null && disc != art && reveal < 1) canvas.quad(disc.texture, 14, 14, 118, 118, 0, WHITE, WHITE, coverAlpha);
            canvas.quad(art.texture, 14, 14, 118, 118, 0, WHITE, WHITE, coverAlpha * reveal);
        } else {
            // Music-note placeholder: stem, flag and note head.
            fill(canvas, 61, 44, 67, 82, 0, WHITE, coverAlpha);
            fill(canvas, 61, 44, 82, 50, 0, WHITE, coverAlpha);
            fill(canvas, 49, 76, 67, 88, 0, WHITE, coverAlpha);
        }

        // Last.fm doesn't report playback position, so there's no progress bar.
        // Without one, center the title and artist vertically; with one, keep them above it.
        boolean hasProgress = track.duration() > 0 && progress >= 0;
        float titleY = hasProgress ? 20 : 41;
        double seconds = now / 1000.0;
        text(track.title(), TEXT_LEFT, titleY, 3.2f, TEXT_WIDTH, alpha, seconds, canvas);
        text(track.artist(), TEXT_LEFT, titleY + 34, 2.2f, TEXT_WIDTH, alpha, seconds, canvas);
        if (!hasProgress) return;
        String elapsed = CardPainter.time(progress), total = CardPainter.time(track.duration());
        Font font = Minecraft.getInstance().font;
        float barLeft = TEXT_LEFT + font.width(elapsed) * 1.25f + 12;
        float totalLeft = TEXT_LEFT + TEXT_WIDTH - font.width(total) * 1.25f;
        float barRight = Math.max(barLeft, totalLeft - 12);
        float played = (float) Math.clamp(progress / (double) track.duration(), 0, 1);

        text(elapsed, TEXT_LEFT, 102, 1.25f, 100, alpha, 0, canvas);
        text(total, totalLeft, 102, 1.25f, 100, alpha, 0, canvas);
        fill(canvas, barLeft, 105, barRight, 111, 0.03f, WHITE, alpha * 0.25f);
        fill(canvas, barLeft, 105, barLeft + (barRight - barLeft) * played, 111, 0.04f, WHITE, alpha);
    }

    /** Draws one line of text, scrolling it back and forth if it doesn't fit in {@code width}. */
    private static void text(String value, float x, float y, float scale, float width, float alpha, double seconds, CardCanvas canvas) {
        if (alpha < INVISIBLE || value.isEmpty()) return;
        Font font = Minecraft.getInstance().font; // fetched each time so resource-pack fonts apply
        int overflow = Math.max(0, Math.round(font.width(value) * scale - width));
        float offset = (float) (CardPainter.scroll(overflow, seconds) / scale);
        int color = (Math.clamp(Math.round(alpha * 255), 5, 255) << 24) | WHITE;
        canvas.text(font, value, x, y, scale, width, offset, color);
    }

    private static void fill(CardCanvas canvas, float x0, float y0, float x1, float y1, float z, int color, float alpha) {
        canvas.quad(null, x0, y0, x1, y1, z, color, color, alpha);
    }

    /** Where a card's shapes and text go: straight into vertex buffers, or (popup, 1.21.6+) through GuiGraphics. */
    interface CardCanvas {
        /** A rectangle in card units with a horizontal color gradient. A null texture means solid color. */
        void quad(ResourceLocation texture, float x0, float y0, float x1, float y1, float z, int leftColor, int rightColor, float alpha);

        /** Text at (x, y) scaled by {@code scale}, shifted left by {@code offset}, and cut off outside [x, x + width]. */
        void text(Font font, String value, float x, float y, float scale, float width, float offset, int argb);

        void finish();

        /** Draws what has been added so far, so later layers go on top of it. */
        default void flush() {}
    }

    private static void vertex(VertexConsumer out, Matrix4f matrix, float x, float y, float z, int rgb, float alpha, float u, float v) {
        int a = Math.clamp(Math.round(alpha * 255), 0, 255);
        out.addVertex(matrix, x, y, z)
                .setColor(CardPainter.red(rgb), CardPainter.green(rgb), CardPainter.blue(rgb), a)
                .setUv(u, v)
                .setLight(LightTexture.FULL_BRIGHT);
    }

    //#if MC >= 26.2
    /** Submits the card's quads and glyphs to the level renderer, in order. Used for world cards from 26.2. */
    static final class SubmitCanvas implements CardCanvas {
        private static final com.mojang.blaze3d.vertex.PoseStack IDENTITY = new com.mojang.blaze3d.vertex.PoseStack();
        private final Matrix4f matrix;

        SubmitCanvas(Matrix4f matrix) {
            this.matrix = matrix;
        }

        @Override
        public void quad(ResourceLocation texture, float x0, float y0, float x1, float y1, float z, int leftColor, int rightColor, float alpha) {
            if (alpha < INVISIBLE || x1 <= x0) return;
            collector.order(order++).submitCustomGeometry(IDENTITY, ClientCompat.cardLayer(texture == null ? CardAssets.white() : texture),
                    (pose, out) -> {
                        vertex(out, matrix, x0, y0, z, leftColor, alpha, 0, 0);
                        vertex(out, matrix, x0, y1, z, leftColor, alpha, 0, 1);
                        vertex(out, matrix, x1, y1, z, rightColor, alpha, 1, 1);
                        vertex(out, matrix, x1, y0, z, rightColor, alpha, 1, 0);
                    });
        }

        @Override
        public void text(Font font, String value, float x, float y, float scale, float width, float offset, int argb) {
            Matrix4f textMatrix = new Matrix4f(matrix).translate(x, y, 0.05f).scale(scale, scale, 1);
            float available = width / scale;
            var layer = collector.order(order++);
            font.prepareText(value, -offset, 0, argb, false, 0).visit(new Font.GlyphVisitor() {
                @Override
                public void acceptGlyph(net.minecraft.client.gui.font.TextRenderable.Styled glyph) {
                    // Glyphs go through ClippedText so letters scrolling past the edge get cut off cleanly.
                    layer.submitCustomGeometry(IDENTITY, glyph.renderType(Font.DisplayMode.SEE_THROUGH), (pose, out) ->
                            glyph.render(new Matrix4f(), new ClippedText(out, textMatrix, 0, available), LightTexture.FULL_BRIGHT, false));
                }
            });
        }

        @Override
        public void finish() {}

        /**
         * The card's layers don't write depth, and from 26.2 they're drawn before clouds and translucent mobs, which
         * then cover them. A nearly invisible plate in the card's exact outline writes depth first, so whatever is behind
         * the card stays behind it. It uses normal depth testing, so blocks in front still hide the plate.
         */
        void depthPlate() {
            // Three rectangles make the stepped corners, matching panel()'s cornerInset for overhead cards.
            // 0.12 alpha: just over the text shader's discard cutoff, so it still writes depth.
            collector.order(order++).submitCustomGeometry(IDENTITY, net.minecraft.client.renderer.rendertype.RenderTypes.text(CardAssets.white()),
                    (pose, out) -> {
                        for (int step = 0; step <= 2; step++) {
                            float x0 = (2 - step) * BEVEL, y0 = step * BEVEL;
                            vertex(out, matrix, x0, y0, 0, 0, 0.12f, 0, 0);
                            vertex(out, matrix, x0, HEIGHT - y0, 0, 0, 0.12f, 0, 1);
                            vertex(out, matrix, WIDTH - x0, HEIGHT - y0, 0, 0, 0.12f, 1, 1);
                            vertex(out, matrix, WIDTH - x0, y0, 0, 0, 0.12f, 1, 0);
                        }
                    });
        }
    }
    //#else

    /** Draws into the shared vertex buffers through a pose matrix. Used for cards in the world before 26.2. */
    static final class BufferCanvas implements CardCanvas {
        private final Matrix4f matrix;

        BufferCanvas(Matrix4f matrix) {
            this.matrix = matrix;
        }

        @Override
        public void quad(ResourceLocation texture, float x0, float y0, float x1, float y1, float z, int leftColor, int rightColor, float alpha) {
            if (alpha < INVISIBLE || x1 <= x0) return;
            VertexConsumer out = BUFFERS.getBuffer(ClientCompat.cardLayer(texture == null ? CardAssets.white() : texture));
            vertex(out, matrix, x0, y0, z, leftColor, alpha, 0, 0);
            vertex(out, matrix, x0, y1, z, leftColor, alpha, 0, 1);
            vertex(out, matrix, x1, y1, z, rightColor, alpha, 1, 1);
            vertex(out, matrix, x1, y0, z, rightColor, alpha, 1, 0);
        }

        @Override
        public void text(Font font, String value, float x, float y, float scale, float width, float offset, int argb) {
            Matrix4f textMatrix = new Matrix4f(matrix).translate(x, y, 0.05f).scale(scale, scale, 1);
            float available = width / scale;
            // Route glyphs through ClippedText so letters scrolling past the edge get cut off cleanly.
            Map<RenderType, ClippedText> clipped = new HashMap<>();
            MultiBufferSource source = type -> clipped
                    .computeIfAbsent(type, key -> new ClippedText(null, textMatrix, 0, available))
                    .target(BUFFERS.getBuffer(type));
            ClientCompat.drawText(font, value, -offset, argb, source);
        }

        @Override
        public void finish() {
            BUFFERS.endBatch();
        }

        @Override
        public void flush() {
            BUFFERS.endBatch();
        }
    }
    //#endif
}
