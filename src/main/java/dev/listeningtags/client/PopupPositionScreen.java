package dev.listeningtags.client;

import dev.listeningtags.Track;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import org.lwjgl.glfw.GLFW;

/**
 * "Adjust Popup Position": hides the settings and shows the real popup over the game, so it can be dragged up or
 * down. It stays on the left edge and can't leave the screen. Done saves; Esc or Cancel leaves it where it was.
 */
final class PopupPositionScreen extends ModScreen {
    private static final float SCROLL_STEP = 5, KEY_STEP = 2;
    /** How quickly the card glides to where it's being moved, in ms. */
    private static final double GLIDE_MS = 70;

    private float target, shown;
    private long lastFrame;
    private boolean dragging;
    private String error = "";
    private CardTransition sample;

    PopupPositionScreen(Screen parent) {
        super("Adjust Popup Position", parent);
        target = shown = ClientMod.settings.popupY;
    }

    @Override
    protected void init() {
        int buttonWidth = 100;
        button("Done", b -> save(), width / 2 - buttonWidth - 3, height - 28, buttonWidth);
        button("Cancel", b -> onClose(), width / 2 + 3, height - 28, buttonWidth);
    }

    /** Your current song, or a sample card when nothing is playing. */
    private CardTransition card() {
        CardTransition own = ClientMod.ownCard();
        if (own != null) return own;
        if (sample == null) {
            sample = new CardTransition();
            // Started a while ago so it's already faded in and the progress bar is moving.
            sample.update(new Track("Your song here", "Artist name", "", Track.STATS_FM, 75_000, 200_000), System.currentTimeMillis() - 10_000);
        }
        return sample;
    }

    private float cardHeight() {
        return CardPainter.popupWidth(width, ClientMod.settings.popupSize) * CardPainter.HEIGHT / CardPainter.WIDTH;
    }

    /** Centers the card on the mouse, as far as the screen edges allow. */
    private void moveTo(double mouseY) {
        float cardHeight = cardHeight();
        target = CardPainter.popupPosition(height, cardHeight, (float) mouseY - cardHeight / 2);
    }

    private void nudge(float amount) {
        target = Math.clamp(target + amount, 0f, 100f);
    }

    private void save() {
        int position = Math.round(target);
        if (ClientMod.update(next -> next.popupY = position)) onClose();
        else error = Settings.SAVE_ERROR;
    }

    /** No dark overlay: the point is to see the popup over the game. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        long now = System.currentTimeMillis();
        long elapsed = lastFrame == 0 ? 0 : Math.min(100, now - lastFrame);
        lastFrame = now;
        shown += (target - shown) * (float) (1 - Math.exp(-elapsed / GLIDE_MS));
        ClientMod.drawPopup(graphics, card(), now, 1f, false, shown, ClientMod.settings.popupSize);

        super.render(graphics, mouseX, mouseY, partialTick);
        String hint = error.isEmpty() ? "Drag up or down to move the popup. Scroll or use the arrow keys for small steps." : error;
        graphics.drawCenteredString(font, hint, width / 2, height - 42, error.isEmpty() ? TITLE_COLOR : 0xFFAAAA);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0) return false;
        dragging = true;
        moveTo(mouseY);
        return true;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (!dragging) return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        moveTo(mouseY);
        return true;
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        dragging = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        nudge((float) -scrollY * SCROLL_STEP);
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_UP) nudge(-KEY_STEP);
        else if (keyCode == GLFW.GLFW_KEY_DOWN) nudge(KEY_STEP);
        else return super.keyPressed(keyCode, scanCode, modifiers);
        return true;
    }
}
