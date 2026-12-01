package dev.listeningtags.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Base for the mod's settings screens: returns to the previous screen and doesn't pause the game. */
abstract class ModScreen extends Screen {
    protected static final int TITLE_COLOR = 0xFFFFFF, LABEL_COLOR = 0xCDD2E2;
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

    @Override
    public void onClose() {
        minecraft.setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
