package dev.listeningtags.fabric;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

import dev.listeningtags.ListeningTags;
import dev.listeningtags.ListeningTags.SongPacket;
import dev.listeningtags.StatsPackets;
import dev.listeningtags.client.ClientMod;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/** Fabric client entry point: registers keys, commands and render hooks for the shared client logic. */
public final class FabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientMod.init();
        ClientMod.sendToServer = ClientPlayNetworking::send;
        ClientMod.serverHasChannel = ClientPlayNetworking::canSend;
        ClientPlayNetworking.registerGlobalReceiver(SongPacket.TYPE, (packet, context) -> ListeningTags.clientReceiver.accept(packet));
        ClientPlayNetworking.registerGlobalReceiver(ListeningTags.RepeatPacket.TYPE, (packet, context) -> ListeningTags.clientRepeat.accept(packet));
        ClientPlayNetworking.registerGlobalReceiver(StatsPackets.Summary.TYPE, (packet, context) -> ListeningTags.clientStatsSummary.accept(packet));
        ClientPlayNetworking.registerGlobalReceiver(StatsPackets.History.TYPE, (packet, context) -> ListeningTags.clientStatsHistory.accept(packet));
        ClientPlayNetworking.registerGlobalReceiver(StatsPackets.Changed.TYPE, (packet, context) -> ListeningTags.clientStatsChanged.run());

        KeyBindingHelper.registerKeyBinding(ClientMod.OPEN_SETTINGS);
        KeyBindingHelper.registerKeyBinding(ClientMod.OPEN_STATS);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registries) -> {
            dispatcher.register(literal("showmymusic").executes(context -> ClientMod.requestSettings()));
            dispatcher.register(literal("listeningtags").executes(context -> ClientMod.requestSettings()));
            dispatcher.register(literal("showallmusic").executes(context -> ClientMod.requestStats()));
        });
        ClientTickEvents.END_CLIENT_TICK.register(minecraft -> ClientMod.tick());
        ClientPlayConnectionEvents.JOIN.register((handler, sender, minecraft) -> ClientMod.onJoin());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, minecraft) -> ClientMod.onLeave());

        //#if MC >= 26.4
        net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.addLast(dev.listeningtags.Compat.id("popup"),
                graphics -> ClientMod.renderHud(graphics));
        //#elseif MC >= 1.21.6
        net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry.addLast(dev.listeningtags.Compat.id("popup"),
                (graphics, tickCounter) -> ClientMod.renderHud(graphics));
        //#else
        net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback.EVENT.register((graphics, tickCounter) -> ClientMod.renderHud(graphics));
        //#endif

        // Fabric API's last world event runs before clouds and weather, which then cover the cards. Up to 26.1,
        // LevelRendererMixin hooks the end of the level render instead; 26.2 dropped immediate drawing, so cards are
        // submitted with the rest of the level there.
        //#if MC >= 26.2
        net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents.COLLECT_SUBMITS.register(context -> {
            dev.listeningtags.client.MusicCardRenderer.collector = context.submitNodeCollector();
            ClientMod.renderWorld();
            dev.listeningtags.client.MusicCardRenderer.collector = null;
        });
        //#endif
    }
}
