package dev.listeningtags.client;

import dev.listeningtags.Track;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.network.chat.Component;

/** Tiny covers in the player list, in a gap of spaces before the name. Called by PlayerTabOverlayMixin. */
public final class TabCovers {
    private static final String GAP = "   "; // 12 pixels: the 8 pixel cover and some air
    private static final Set<UUID> GAPS = new HashSet<>();
    /**
     * Both hooks are optional, so another mod can leave us with only one. No gap until the drawing hook has run (the
     * first frame the list is open), and no cover without a gap.
     */
    private static boolean canDraw;

    public static Component name(PlayerInfo info, Component name) {
        UUID id = id(info);
        if (!canDraw || ClientMod.listSong(id) == null) {
            GAPS.remove(id);
            return name;
        }
        GAPS.add(id);
        return Component.literal(GAP).append(name);
    }

    /** {@code x} is the row's left edge, before the face. */
    public static void draw(GuiGraphics graphics, int x, int y, PlayerInfo info) {
        canDraw = true;
        UUID id = id(info);
        Track track = ClientMod.listSong(id);
        if (track == null || !GAPS.contains(id)) return;
        CardAssets.Art art = CardAssets.shown(track);
        if (art.texture == null) return; // still loading

        // Vanilla's rule for showing faces, which push the name 9 pixels to the right.
        Minecraft mc = Minecraft.getInstance();
        //#if MC >= 26.2
        boolean faces = mc.getConnection().onlineMode();
        //#else
        boolean faces = mc.isLocalServer() || mc.getConnection().getConnection().isEncrypted();
        //#endif
        ClientCompat.blitArt(graphics, art.texture, x + (faces ? 10 : 1), y, 8);
    }

    private static UUID id(PlayerInfo info) {
        //#if MC >= 1.21.9
        return info.getProfile().id();
        //#else
        return info.getProfile().getId();
        //#endif
    }
}
