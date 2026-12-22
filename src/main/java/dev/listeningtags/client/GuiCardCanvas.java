//#if MC >= 1.21.6
package dev.listeningtags.client;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.ResourceLocation;

/**
 * Draws the popup card with ordinary GuiGraphics calls, for 1.21.6+ where GUI drawing is recorded and drawn later.
 * Card units are mapped to the screen with the GUI pose; text is cut off at the card's edges with a scissor.
 */
final class GuiCardCanvas implements MusicCardRenderer.CardCanvas {
    private final GuiGraphics graphics;

    GuiCardCanvas(GuiGraphics graphics, float x, float y, float scale) {
        this.graphics = graphics;
        graphics.pose().pushMatrix().translate(x, y).scale(scale);
    }

    @Override
    public void quad(ResourceLocation texture, float x0, float y0, float x1, float y1, float z, int leftColor, int rightColor, float alpha) {
        int a = Math.clamp(Math.round(alpha * 255), 0, 255);
        if (a < 5 || x1 <= x0) return;
        int left = Math.round(x0), top = Math.round(y0), right = Math.round(x1), bottom = Math.round(y1);
        if (texture == null) {
            // GUI fills are one color, so a gradient is cut into slivers; whole strips show as bands between two colors.
            int step = leftColor == rightColor ? right - left : 4;
            for (int x = left; x < right; x += step) {
                int end = Math.min(right, x + step);
                float middle = ((x + end) / 2f - left) / (right - left);
                graphics.fill(x, top, end, bottom, (a << 24) | CardPainter.mix(leftColor, rightColor, middle));
            }
        } else {
            int w = right - left, h = bottom - top;
            graphics.blit(RenderPipelines.GUI_TEXTURED, texture, left, top, 0, 0, w, h, w, h, (a << 24) | 0xFFFFFF);
        }
    }

    @Override
    public void text(Font font, String value, float x, float y, float scale, float width, float offset, int argb) {
        graphics.enableScissor(Math.round(x), 0, Math.round(x + width), CardPainter.HEIGHT);
        graphics.pose().pushMatrix().translate(x, y).scale(scale);
        graphics.drawString(font, value, Math.round(-offset), 0, argb, false);
        graphics.pose().popMatrix();
        graphics.disableScissor();
    }

    @Override
    public void finish() {
        graphics.pose().popMatrix();
    }
}
//#endif
