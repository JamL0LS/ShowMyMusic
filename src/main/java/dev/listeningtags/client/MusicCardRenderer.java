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
    /** How far the play count travels as it rolls over. */
    private static final float ROLL_RISE = 18;
    /** Thickness of the border for a shared song, and for a shared artist. */
    private static final float SONG_BORDER = 10, ARTIST_BORDER = 5;

    /** The card floating above a player's head. */
    public static void draw(CardTransition state, Matrix4f pose, CardPainter.Look look, long now) {
        // Overhead cards are centered horizontally and sit just above the name tag.
        float t = state.amount(now, CardAssets.get(state.current.artwork()).ready());
        float hop = ClientMod.moves() ? state.hop(now) * HEIGHT / 4f : 0;
        Matrix4f matrix = new Matrix4f(pose).translate(-look.width() / 2f, -HEIGHT + state.entranceOffset(t) - hop, 0);
        //#if MC >= 26.2
        drawTransition(state, new SubmitCanvas(matrix), look, now, true);
        //#else
        drawTransition(state, new BufferCanvas(matrix), look, now, true);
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
            drawTransition(state, canvas, CardPainter.NEAR, now, false);
            return;
        }
        CardAssets.Art art = CardAssets.shown(state.current);
        // Change time 0 means a new picture always fades in here.
        int[] colors = art.background(CardAssets.disc(state.current.title(), state.current.artist()), now, 0);
        try {
            panel(canvas, colors, colors, 1, 1, false, WIDTH, 1);
            current(state, art, CardPainter.NEAR, canvas, now, 1, 1, false, 1);
            border(state, canvas, WIDTH, 1, false, now);
        } finally {
            canvas.finish();
        }
    }

    private static void drawTransition(CardTransition state, CardCanvas canvas, CardPainter.Look look, long now, boolean overhead) {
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
        if (canvas instanceof SubmitCanvas submit && opacity > 0.5f) submit.depthPlate(look.width());
        //#endif

        try {
            int[] shown = current.background(CardAssets.disc(state.current.title(), state.current.artist()), now, state.changedAt);
            int[] oldColors = fadingOut ? previous.colors() : shown;
            int[] newColors = fadingIn ? shown : oldColors;
            // From one song to the next the cover turns over, so only one of the two shows at a time.
            boolean flip = fadingOut && fadingIn && ClientMod.moves();
            float turn = flip ? CardPainter.turn(t) : 1;
            panel(canvas, oldColors, newColors, t, opacity, overhead, look.width(), turn);
            if (fadingOut) {
                float coverAlpha = flip ? t < 0.5f ? 1 : 0 : fadingIn ? 1 : 1 - t;
                content(state.previous, previous, state.previousPositionAt(now), state.previousPlays, 0, 1, look, canvas, now,
                        1 - t, coverAlpha, false, turn);
            }
            if (fadingIn) {
                // The new side of a flip is solid. A cover that only turns up after the flip began still fades in.
                boolean solid = flip && state.readyForFade(current.readyAt);
                current(state, current, look, canvas, now, t, flip ? t < 0.5f ? 0 : 1 : t, solid, turn);
            }
            border(state, canvas, look.width(), opacity, overhead, now);
        } finally {
            canvas.finish();
        }
    }

    /** The current song's content, with the count rolling over and the progress bar gliding if motion is on. */
    private static void current(CardTransition state, CardAssets.Art art, CardPainter.Look look, CardCanvas canvas, long now,
                                float alpha, float coverAlpha, boolean solid, float turn) {
        boolean moves = ClientMod.moves();
        content(state.current, art, moves ? state.drawnPositionAt(now) : state.positionAt(now), state.plays(), state.rolledFrom(),
                moves ? state.roll(now) : 1, look, canvas, now, alpha, coverAlpha, solid, turn);
    }

    /**
     * The background, fading from left to right and sweeping from the old colors to the new ones, plus the frame around the cover.
     * Corners are cut in two pixel steps. The popup sits flush against the left edge of the screen,
     * so only overhead cards step their left corners.
     */
    private static void panel(CardCanvas canvas, int[] oldColors, int[] newColors, float progress, float opacity, boolean bevelLeft,
                              float width, float turn) {
        List<Float> columns = columns(width);
        for (int i = 0; i + 1 < columns.size(); i++) {
            float x0 = columns.get(i), x1 = columns.get(i + 1);
            float inset = cornerInset(x0, width, bevelLeft);
            int left = CardPainter.fade(oldColors, newColors, progress, x0 / width);
            int right = CardPainter.fade(oldColors, newColors, progress, x1 / width);
            canvas.quad(null, x0, inset, x1, HEIGHT - inset, 0, left, right, opacity);
        }
        float frameAlpha = opacity * 0.35f;
        // Draw the background now: before 1.21.5 the buffer sorts quads by distance from the camera, which can put
        // background strips over the frame and the placeholder note.
        canvas.flush();
        float left = turned(12, turn), right = turned(120, turn); // the frame turns with the cover, like a sleeve
        fill(canvas, left, 12, right, 14, 0, WHITE, frameAlpha);          // top
        fill(canvas, left, 118, right, 120, 0, WHITE, frameAlpha);        // bottom
        fill(canvas, left, 14, left + 2, 118, 0, WHITE, frameAlpha);      // left
        fill(canvas, right - 2, 14, right, 118, 0, WHITE, frameAlpha);    // right
    }

    /** Where a point of the cover square is while the cover is only {@code turn} of its width, around its middle. */
    private static float turned(float x, float turn) {
        return 66 + (x - 66) * turn;
    }

    /** Column edges for the background: 20-unit strips for the color sweep, split finer at the corner steps. */
    private static List<Float> columns(float width) {
        List<Float> edges = new ArrayList<>(List.of(0f, BEVEL, 2 * BEVEL));
        for (int x = 20; x < width - 2 * BEVEL; x += 20) edges.add((float) x);
        edges.addAll(List.of(width - 2 * BEVEL, width - BEVEL, width));
        return edges;
    }

    /** How far a column starting at x is cut back from the top and bottom edges. */
    static float cornerInset(float x, float width, boolean bevelLeft) {
        if (x >= width - BEVEL) return 2 * BEVEL;
        if (x >= width - 2 * BEVEL) return BEVEL;
        if (!bevelLeft) return 0;
        if (x < BEVEL) return 2 * BEVEL;
        if (x < 2 * BEVEL) return BEVEL;
        return 0;
    }

    /**
     * A line just inside the card's stepped outline, for people listening to the same song or artist. While it draws
     * itself it grows from the middle of the left side, runs along the top and bottom and closes on the right.
     */
    private static void border(CardTransition state, CardCanvas canvas, float width, float opacity, boolean bevelLeft, long now) {
        float alpha = opacity * state.matchShown;
        if (alpha < INVISIBLE) return;
        float thick = state.matchLevel == 2 ? SONG_BORDER : ARTIST_BORDER;
        float middleY = HEIGHT / 2f;
        // Distance covered: half the left side, then along to the right side, then half of that.
        float drawn = state.borderDrawn(now) * (width - thick + HEIGHT);
        float along = drawn - middleY, closing = along - (width - thick);
        float[] edges = {0, thick, BEVEL, BEVEL + thick, 2 * BEVEL, 2 * BEVEL + thick, width - 2 * BEVEL - thick,
                width - 2 * BEVEL, width - BEVEL - thick, width - BEVEL, width - thick, width};
        java.util.Arrays.sort(edges);
        for (int i = 0; i + 1 < edges.length; i++) {
            float x0 = edges[i], x1 = edges[i + 1], middle = (x0 + x1) / 2;
            float outer = cornerInset(middle, width, bevelLeft);
            if (middle < thick) {
                fill(canvas, x0, Math.max(outer, middleY - drawn), x1, Math.min(HEIGHT - outer, middleY + drawn), 0, state.matchColor, alpha);
            } else if (middle > width - thick) {
                if (closing >= middleY - outer) {
                    fill(canvas, x0, outer, x1, HEIGHT - outer, 0, state.matchColor, alpha);
                } else if (closing > 0) {
                    fill(canvas, x0, outer, x1, outer + closing, 0, state.matchColor, alpha);
                    fill(canvas, x0, HEIGHT - outer - closing, x1, HEIGHT - outer, 0, state.matchColor, alpha);
                }
            } else {
                float inner = thick + Math.max(cornerInset(middle - thick, width, bevelLeft), cornerInset(middle + thick, width, bevelLeft));
                fill(canvas, x0, outer, Math.min(x1, along), inner, 0, state.matchColor, alpha);
                fill(canvas, x0, HEIGHT - inner, Math.min(x1, along), HEIGHT - outer, 0, state.matchColor, alpha);
            }
        }
    }

    private static float artworkReveal(CardAssets.Art art, long now) {
        return CardPainter.ease((now - art.readyAt) / (double) CardPainter.FADE_MS);
    }

    private static void content(Track track, CardAssets.Art art, long progress, int plays, int rolledFrom, float roll,
                                CardPainter.Look look, CardCanvas canvas, long now, float alpha, float coverAlpha, boolean solid,
                                float turn) {
        if (alpha < INVISIBLE && coverAlpha < INVISIBLE) return;

        if (art.texture != null) {
            float reveal = solid ? 1 : artworkReveal(art, now);
            CardAssets.Art disc = CardAssets.disc(track.title(), track.artist());
            boolean moves = ClientMod.moves();
            float left = turned(14, turn), right = turned(118, turn);
            if (disc != null && disc != art && reveal < 1) {
                canvas.quad(moves ? disc.turning(now) : disc.texture, left, 14, right, 118, 0, WHITE, WHITE, coverAlpha);
            }
            canvas.quad(moves ? art.turning(now) : art.texture, left, 14, right, 118, 0, WHITE, WHITE, coverAlpha * reveal);
        } else {
            // Music-note placeholder: stem, flag and note head.
            fill(canvas, turned(61, turn), 44, turned(67, turn), 82, 0, WHITE, coverAlpha);
            fill(canvas, turned(61, turn), 44, turned(82, turn), 50, 0, WHITE, coverAlpha);
            fill(canvas, turned(49, turn), 76, turned(67, turn), 88, 0, WHITE, coverAlpha);
        }

        // Last.fm doesn't report playback position, so there's no progress bar.
        // Without one, center the title and artist vertically; with one, keep them above it.
        boolean hasProgress = track.duration() > 0 && progress >= 0;
        float bar = hasProgress ? look.bar() : 0;
        float titleY = 41 - 21 * bar;
        double seconds = now / 1000.0;
        float textAlpha = alpha * look.text();
        // Text is laid out for the full card and only cut off by a narrower one, so scrolling doesn't jump as it shrinks.
        float right = look.width() - (WIDTH - TEXT_LEFT - TEXT_WIDTH);
        Font font = Minecraft.getInstance().font;
        float artistWidth = TEXT_WIDTH;
        if (plays > 0) {
            String count = "\u00d7" + plays;
            float countWidth = font.width(count) * 2.2f;
            artistWidth -= countWidth + 12;
            count(plays, rolledFrom, roll, titleY + 34, right, textAlpha, canvas);
        }
        text(track.title(), TEXT_LEFT, titleY, 3.2f, TEXT_WIDTH, right, textAlpha, seconds, canvas);
        text(track.artist(), TEXT_LEFT, titleY + 34, 2.2f, artistWidth, right, textAlpha, seconds, canvas);
        float barAlpha = alpha * bar;
        if (barAlpha < INVISIBLE) return;
        String elapsed = CardPainter.time(progress), total = CardPainter.time(track.duration());
        float barLeft = TEXT_LEFT + font.width(elapsed) * 1.25f + 12;
        float totalLeft = TEXT_LEFT + TEXT_WIDTH - font.width(total) * 1.25f;
        float barRight = Math.max(barLeft, totalLeft - 12);
        float played = (float) Math.clamp(progress / (double) track.duration(), 0, 1);

        text(elapsed, TEXT_LEFT, 102, 1.25f, 100, right, barAlpha, 0, canvas);
        text(total, totalLeft, 102, 1.25f, 100, right, barAlpha, 0, canvas);
        fill(canvas, barLeft, 105, barRight, 111, 0.03f, WHITE, barAlpha * 0.25f);
        fill(canvas, barLeft, 105, barLeft + (barRight - barLeft) * played, 111, 0.04f, WHITE, barAlpha);
    }

    /**
     * The "\u00d7 3" at the end of the artist line. While it rolls, the old number leaves upwards and fades, the new one
     * comes up from below, then swells once.
     */
    private static void count(int plays, int rolledFrom, float roll, float y, float right, float alpha, CardCanvas canvas) {
        float slide = CardPainter.ease(roll / 0.6);
        float pop = roll > 0.6f ? 1 + 0.35f * (float) Math.sin(Math.PI * (roll - 0.6f) / 0.4f) : 1;
        if (rolledFrom > 0 && slide < 1) number(rolledFrom, 1, y - ROLL_RISE * slide, right, alpha * (1 - slide), canvas);
        number(plays, pop, y + ROLL_RISE * (1 - slide), right, alpha * slide, canvas);
    }

    /** A count ending where the text does, {@code swell} times its usual size around its middle. */
    private static void number(int plays, float swell, float y, float right, float alpha, CardCanvas canvas) {
        String count = "\u00d7" + plays;
        float width = Minecraft.getInstance().font.width(count) * 2.2f, grown = (swell - 1) / 2;
        float x = TEXT_LEFT + TEXT_WIDTH - width - width * grown;
        // The swell reaches a few units past the text's usual edge.
        text(count, x, y - 18 * grown, 2.2f * swell, width * swell + 1, right + 12, alpha, 0, canvas);
    }

    /**
     * Draws one line of text, scrolling it back and forth if it doesn't fit in {@code width}.
     * Nothing is drawn past {@code right}, the card's edge.
     */
    private static void text(String value, float x, float y, float scale, float width, float right, float alpha, double seconds,
                             CardCanvas canvas) {
        if (alpha < INVISIBLE || value.isEmpty() || x >= right) return;
        Font font = Minecraft.getInstance().font; // fetched each time so resource-pack fonts apply
        int overflow = Math.max(0, Math.round(font.width(value) * scale - width));
        float offset = (float) (CardPainter.scroll(overflow, seconds) / scale);
        int color = (Math.clamp(Math.round(alpha * 255), 5, 255) << 24) | WHITE;
        canvas.text(font, value, x, y, scale, Math.min(width, right - x), offset, color);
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
        private static final Object TEXT = new Object();
        private final Matrix4f matrix;
        /** The layer of the card's previous piece, or TEXT; null before the first. */
        private Object lastLayer;

        SubmitCanvas(Matrix4f matrix) {
            this.matrix = matrix;
        }

        @Override
        public void quad(ResourceLocation texture, float x0, float y0, float x1, float y1, float z, int leftColor, int rightColor, float alpha) {
            if (alpha < INVISIBLE || x1 <= x0) return;
            var type = ClientCompat.cardLayer(texture == null ? CardAssets.white() : texture);
            collector.order(orderFor(type)).submitCustomGeometry(IDENTITY, type,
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
            var layer = collector.order(orderFor(TEXT));
            font.prepareText(value, -offset, 0, argb, false, 0).visit(new Font.GlyphVisitor() {
                @Override
                public void acceptGlyph(net.minecraft.client.gui.font.TextRenderable.Styled glyph) {
                    // Glyphs go through ClippedText so letters scrolling past the edge get cut off cleanly.
                    layer.submitCustomGeometry(IDENTITY, glyph.renderType(Font.DisplayMode.SEE_THROUGH), (pose, out) ->
                            glyph.render(new Matrix4f(), new ClippedText(out, textMatrix, 0, available), LightTexture.FULL_BRIGHT, false));
                }
            });
        }

        /** Since 26.3 the game compares every order with all earlier ones, so an order per rectangle is slow with many cards. */
        private int orderFor(Object layer) {
            if (layer != lastLayer) {
                lastLayer = layer;
                order++;
            }
            return order;
        }

        @Override
        public void finish() {}

        /**
         * The card's layers don't write depth, and from 26.2 they're drawn before clouds and translucent mobs, which
         * then cover them. A nearly invisible plate in the card's exact outline writes depth first, so whatever is behind
         * the card stays behind it. It uses normal depth testing, so blocks in front still hide the plate.
         */
        void depthPlate(float width) {
            // Three rectangles make the stepped corners, matching panel()'s cornerInset for overhead cards.
            // 0.12 alpha: just over the text shader's discard cutoff, so it still writes depth.
            collector.order(++order).submitCustomGeometry(IDENTITY, net.minecraft.client.renderer.rendertype.RenderTypes.text(CardAssets.white()),
                    (pose, out) -> {
                        for (int step = 0; step <= 2; step++) {
                            float x0 = (2 - step) * BEVEL, y0 = step * BEVEL;
                            vertex(out, matrix, x0, y0, 0, 0, 0.12f, 0, 0);
                            vertex(out, matrix, x0, HEIGHT - y0, 0, 0, 0.12f, 0, 1);
                            vertex(out, matrix, width - x0, HEIGHT - y0, 0, 0, 0.12f, 1, 1);
                            vertex(out, matrix, width - x0, y0, 0, 0, 0.12f, 1, 0);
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
