package dev.listeningtags.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaternionf;
import org.lwjgl.glfw.GLFW;

/** Client calls whose shape changes between Minecraft versions. */
final class ClientCompat {
    private ClientCompat() {}

    /** A key binding in the "Show My Music" category with no key assigned. */
    static KeyMapping unboundKey(String name) {
        return new KeyMapping(name, InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.listeningtags");
    }

    /** Rotation that turns a flat card to face the camera. */
    static Quaternionf cameraOrientation(Minecraft mc) {
        return mc.getEntityRenderDispatcher().cameraOrientation();
    }

    /**
     * Layer for everything on a card: the texture drawn translucent, full bright, with no depth test so cards show
     * over player models. Vanilla's see-through text layer is exactly that, and Font uses it for the card's text too.
     */
    static RenderType cardLayer(ResourceLocation texture) {
        return RenderType.textSeeThrough(texture);
    }

    static void setPixelArgb(NativeImage image, int x, int y, int argb) {
        //#if MC >= 1.21.2
        image.setPixel(x, y, argb);
        //#else
        // NativeImage wants ABGR here, so swap red and blue.
        image.setPixelRGBA(x, y, (argb & 0xff00ff00) | ((argb & 255) << 16) | ((argb >> 16) & 255));
        //#endif
    }

    /** Draws a whole album cover texture as a size x size square in the GUI. */
    static void blitArt(GuiGraphics graphics, ResourceLocation texture, int x, int y, int size) {
        int art = CardAssets.ART_SIZE;
        //#if MC >= 1.21.2
        graphics.blit(RenderType::guiTextured, texture, x, y, 0, 0, size, size, art, art, art, art);
        //#else
        graphics.blit(texture, x, y, size, size, 0, 0, art, art, art, art);
        //#endif
    }

    /** Presses a button as if clicked. Only used by the automated launch test. */
    static void press(net.minecraft.client.gui.components.Button button) {
        button.onPress();
    }
}
