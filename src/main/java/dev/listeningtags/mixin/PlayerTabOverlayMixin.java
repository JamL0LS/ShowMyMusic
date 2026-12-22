package dev.listeningtags.mixin;

import dev.listeningtags.client.TabCovers;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Covers in the player list. Optional hooks: a tiny picture is no reason to crash next to another mod. */
@Mixin(PlayerTabOverlay.class)
abstract class PlayerTabOverlayMixin {
    @Inject(method = "getNameForDisplay", at = @At("RETURN"), cancellable = true, require = 0)
    private void listeningtags$gapForCover(PlayerInfo info, CallbackInfoReturnable<Component> result) {
        result.setReturnValue(TabCovers.name(info, result.getReturnValue()));
    }

    //#if MC >= 26.1
    @Inject(method = "extractPingIcon", at = @At("HEAD"), require = 0)
    //#else
    @Inject(method = "renderPingIcon", at = @At("HEAD"), require = 0)
    //#endif
    private void listeningtags$drawCover(GuiGraphics graphics, int width, int x, int y, PlayerInfo info, CallbackInfo callback) {
        TabCovers.draw(graphics, x, y, info);
    }
}
