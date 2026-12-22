package dev.listeningtags.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Quaternionf;

/** Client calls whose shape changes between Minecraft versions. */
final class ClientCompat {
    private ClientCompat() {}

    //#if MC >= 1.21.9
    // Its label comes from the lang key key.category.listeningtags.main.
    private static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(dev.listeningtags.Compat.id("main"));
    //#endif

    /** A key binding in the "Show My Music" category with no key assigned. */
    static KeyMapping unboundKey(String name) {
        //#if MC >= 1.21.9
        return new KeyMapping(name, InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), CATEGORY);
        //#else
        return new KeyMapping(name, InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), "key.categories.listeningtags");
        //#endif
    }

    /** Rotation that turns a flat card to face the camera. */
    static Quaternionf cameraOrientation(Minecraft mc) {
        return mc.gameRenderer.getMainCamera().rotation();
    }

    /**
     * Layer for everything on a card: the texture drawn translucent, full bright, with no depth test so cards show
     * over player models. Vanilla's see-through text layer is exactly that, and Font uses it for the card's text too.
     */
    static RenderType cardLayer(ResourceLocation texture) {
        //#if MC >= 1.21.11
        return net.minecraft.client.renderer.rendertype.RenderTypes.textSeeThrough(texture);
        //#else
        return RenderType.textSeeThrough(texture);
        //#endif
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
        blitArt(graphics, texture, x, y, size, size);
    }

    /** The same, squeezed into width x height. */
    static void blitArt(GuiGraphics graphics, ResourceLocation texture, int x, int y, int width, int height) {
        int art = CardAssets.ART_SIZE;
        //#if MC >= 1.21.6
        graphics.blit(net.minecraft.client.renderer.RenderPipelines.GUI_TEXTURED, texture, x, y, 0, 0, width, height, art, art, art, art);
        //#elseif MC >= 1.21.2
        graphics.blit(RenderType::guiTextured, texture, x, y, 0, 0, width, height, art, art, art, art);
        //#else
        graphics.blit(texture, x, y, width, height, 0, 0, art, art, art, art);
        //#endif
    }

    /** Presses a button as if clicked. Only used by the automated launch test. */
    static void press(net.minecraft.client.gui.components.Button button) {
        //#if MC >= 26.4
        button.onPress(new net.minecraft.client.input.KeyEvent(InputConstants.KEY_RETURN, 0, 0, false));
        //#elseif MC >= 1.21.9
        button.onPress(new net.minecraft.client.input.KeyEvent(InputConstants.KEY_RETURN, 0, 0));
        //#else
        button.onPress();
        //#endif
    }

    //#if MC >= 26.4
    // 26.4's external textures are never freed by the texture manager, so we keep them to close on release.
    private static final java.util.Map<ResourceLocation, net.minecraft.client.renderer.texture.TextureResources> UPLOADED = new java.util.HashMap<>();

    /** Uploads {@code image} as the texture {@code id} and frees the image. */
    static void register(ResourceLocation id, String label, NativeImage image) {
        var uploaded = net.minecraft.client.renderer.texture.TextureResources.from2dImage(() -> label, image);
        image.close();
        UPLOADED.put(id, uploaded);
        Minecraft.getInstance().getTextureManager().registerProvider(id, new net.minecraft.client.renderer.texture.ExternalTextureProvider(uploaded));
    }

    static void release(ResourceLocation id) {
        Minecraft.getInstance().getTextureManager().release(id);
        var uploaded = UPLOADED.remove(id);
        if (uploaded != null) uploaded.close();
    }
    //#else
    static net.minecraft.client.renderer.texture.DynamicTexture texture(String label, NativeImage image) {
        //#if MC >= 1.21.5
        return new net.minecraft.client.renderer.texture.DynamicTexture(() -> label, image);
        //#else
        return new net.minecraft.client.renderer.texture.DynamicTexture(image);
        //#endif
    }
    //#endif

    //#if MC < 26.2
    /** One line of see-through, full-bright text at (x, 0), sent to {@code buffers}. */
    static void drawText(net.minecraft.client.gui.Font font, String value, float x, int argb, net.minecraft.client.renderer.MultiBufferSource buffers) {
        font.drawInBatch(value, x, 0, argb, false, new org.joml.Matrix4f(), buffers, net.minecraft.client.gui.Font.DisplayMode.SEE_THROUGH,
                0, net.minecraft.client.renderer.LightTexture.FULL_BRIGHT);
    }
    //#endif

    static net.minecraft.world.phys.Vec3 cameraPosition(net.minecraft.client.Camera camera) {
        //#if MC >= 1.21.11
        return camera.position();
        //#else
        return camera.getPosition();
        //#endif
    }

    static net.minecraft.world.entity.Entity cameraEntity(net.minecraft.client.Camera camera) {
        //#if MC >= 1.21.11
        return camera.entity();
        //#else
        return camera.getEntity();
        //#endif
    }

    /** A cycle button builder over {@code values}, starting on {@code initial}. */
    @SafeVarargs
    static <T> net.minecraft.client.gui.components.CycleButton.Builder<T> cycle(
            java.util.function.Function<T, net.minecraft.network.chat.Component> label, T initial, T... values) {
        //#if MC >= 1.21.11
        return net.minecraft.client.gui.components.CycleButton.builder(label, initial).withValues(values);
        //#else
        // Values first: withInitialValue looks up its place among them, or the first click starts from the top.
        return net.minecraft.client.gui.components.CycleButton.builder(label).withValues(values).withInitialValue(initial);
        //#endif
    }
}
