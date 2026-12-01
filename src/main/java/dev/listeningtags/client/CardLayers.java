package dev.listeningtags.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import static net.minecraft.client.renderer.RenderStateShard.*;

public final class CardLayers {
    private static final Map<ResourceLocation, RenderType> TYPES = new HashMap<>();
    public static RenderType texture(ResourceLocation texture) {
        return TYPES.computeIfAbsent(texture, key -> RenderType.create("show_my_music_card",
                DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP, VertexFormat.Mode.QUADS, 32768, false, false,
                RenderType.CompositeState.builder().setShaderState(RENDERTYPE_TEXT_SHADER)
                        .setTextureState(new TextureStateShard(key, false, false))
                        .setTransparencyState(TRANSLUCENT_TRANSPARENCY).setLightmapState(LIGHTMAP)
                        .setCullState(NO_CULL).setDepthTestState(NO_DEPTH_TEST)
                        // The overlay is drawn after the world, in front of player models.
                        .setWriteMaskState(COLOR_WRITE).createCompositeState(false)));
    }
    public static void release(ResourceLocation texture) { TYPES.remove(texture); }
}
