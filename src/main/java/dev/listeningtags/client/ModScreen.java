package dev.listeningtags.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Base for the mod's settings screens: returns to the previous screen and doesn't pause the game. */
abstract class ModScreen extends Screen {
    // Text colors need their alpha byte: since 1.21.6 a color like 0xFFFFFF counts as fully transparent.
    protected static final int TITLE_COLOR = 0xFFFFFFFF, LABEL_COLOR = 0xFFCDD2E2;
    private final Screen parent;

    protected ModScreen(String title, Screen parent) {
        super(Component.literal(title));
        this.parent = parent;
    }

    static boolean isOpen(Screen screen) {
        return screen instanceof ModScreen;
    }

    protected Button button(String label, Button.OnPress onPress, int x, int y, int width) {
        return addRenderableWidget(Button.builder(Component.literal(label), onPress).bounds(x, y, width, 20).build());
    }

    // Input hooks. Minecraft 1.21.9 switched screens to event objects, so the overrides below translate both
    // forms into these. Click runs after the widgets had their turn; drag and key run before them.
    protected boolean onMouseClick(double x, double y, int button) {
        return false;
    }

    protected boolean onMouseDrag(double x, double y, int button) {
        return false;
    }

    protected void onMouseRelease() {}

    protected boolean onKey(int key) {
        return false;
    }

    //#if MC >= 1.21.9
    /** The hooks use 0 for the left button. 26.3's SDL input calls it 1, so map it through InputConstants. */
    private static int button(net.minecraft.client.input.MouseButtonEvent event) {
        return event.button() == com.mojang.blaze3d.platform.InputConstants.MOUSE_BUTTON_LEFT ? 0 : event.button() + 1;
    }

    @Override
    public boolean mouseClicked(net.minecraft.client.input.MouseButtonEvent event, boolean doubleClick) {
        return super.mouseClicked(event, doubleClick) || onMouseClick(event.x(), event.y(), button(event));
    }

    @Override
    public boolean mouseDragged(net.minecraft.client.input.MouseButtonEvent event, double dragX, double dragY) {
        return onMouseDrag(event.x(), event.y(), button(event)) || super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.input.MouseButtonEvent event) {
        onMouseRelease();
        return super.mouseReleased(event);
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        return onKey(event.key()) || super.keyPressed(event);
    }
    //#else
    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        return super.mouseClicked(mouseX, mouseY, button) || onMouseClick(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        return onMouseDrag(mouseX, mouseY, button) || super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        onMouseRelease();
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        return onKey(keyCode) || super.keyPressed(keyCode, scanCode, modifiers);
    }
    //#endif

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
