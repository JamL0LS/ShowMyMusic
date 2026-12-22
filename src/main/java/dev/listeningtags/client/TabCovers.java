package dev.listeningtags.client;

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
    /** When the list was last drawn, and since when it has been open. */
    private static long drawnAt, openedAt;

    public static Component name(PlayerInfo info, Component name) {
        UUID id = id(info);
        if (!canDraw || ClientMod.listCard(id) == null) {
            GAPS.remove(id);
            return name;
        }
        GAPS.add(id);
        return Component.literal(GAP).append(name);
    }

    /** {@code x} is the row's left edge, before the face. */
    public static void draw(GuiGraphics graphics, int x, int y, PlayerInfo info) {
        canDraw = true;
        long now = System.currentTimeMillis();
        if (now - drawnAt > 250) openedAt = now;
        drawnAt = now;
        UUID id = id(info);
        CardTransition card = ClientMod.listCard(id);
        if (card == null || !GAPS.contains(id)) return;
        CardAssets.Art art = CardAssets.shown(card.current);
        int width = 8;
        // The cover turns over when the song changes under the reader's eyes, like on the card.
        if (ClientMod.moves() && card.previous.active() && card.changedAt > openedAt) {
            float t = card.amount(now, CardAssets.get(card.current.artwork()).ready());
            if (t < 0.5f) art = CardAssets.shown(card.previous);
            width = 2 * Math.round(4 * CardPainter.turn(t));
        }
        if (art.texture == null || width == 0) return; // still loading, or edge on

        // Vanilla's rule for showing faces, which push the name 9 pixels to the right.
        Minecraft mc = Minecraft.getInstance();
        //#if MC >= 26.2
        boolean faces = mc.getConnection().onlineMode();
        //#else
        boolean faces = mc.isLocalServer() || mc.getConnection().getConnection().isEncrypted();
        //#endif
        ClientCompat.blitArt(graphics, art.texture, x + (faces ? 10 : 1) + (8 - width) / 2, y, width, 8);
    }

    private static UUID id(PlayerInfo info) {
        //#if MC >= 1.21.9
        return info.getProfile().id();
        //#else
        return info.getProfile().getId();
        //#endif
    }
}
