//#if MC >= 1.21.9 && MC < 26.2
package dev.listeningtags.fabric.mixin;

import dev.listeningtags.client.ClientMod;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Draws the cards after the whole level, clouds and weather included (Fabric API has no event that late). */
@Mixin(LevelRenderer.class)
abstract class LevelRendererMixin {
    @Inject(method = "renderLevel", at = @At("TAIL"))
    private void listeningtags$drawCards(CallbackInfo info) {
        ClientMod.renderWorld();
    }
}
//#endif
