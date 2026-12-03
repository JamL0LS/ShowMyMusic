package dev.listeningtags.neoforge;

import static net.minecraft.commands.Commands.literal;

import dev.listeningtags.ListeningTags;
import dev.listeningtags.client.ClientMod;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;

/** NeoForge client entry point: registers keys, commands and render hooks for the shared client logic. */
@Mod(value = ListeningTags.ID, dist = Dist.CLIENT)
public final class NeoForgeClient {
    public NeoForgeClient(IEventBus bus, ModContainer container) {
        ClientMod.init();
        ClientMod.sendToServer = PacketDistributor::sendToServer;
        ClientMod.serverHasChannel = type -> {
            var connection = net.minecraft.client.Minecraft.getInstance().getConnection();
            return connection != null && connection.hasChannel(type);
        };
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> ClientMod.settingsScreen(parent));

        bus.addListener((RegisterKeyMappingsEvent event) -> {
            event.register(ClientMod.OPEN_SETTINGS);
            event.register(ClientMod.OPEN_STATS);
        });
        NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> {
            event.getDispatcher().register(literal("showmymusic").executes(context -> ClientMod.requestSettings()));
            event.getDispatcher().register(literal("listeningtags").executes(context -> ClientMod.requestSettings()));
            event.getDispatcher().register(literal("showallmusic").executes(context -> ClientMod.requestStats()));
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> ClientMod.tick());
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> ClientMod.onJoin());
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> ClientMod.onLeave());
        NeoForge.EVENT_BUS.addListener((RenderGuiEvent.Post event) -> ClientMod.renderHud(event.getGuiGraphics()));
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent event) -> {
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
            ClientMod.renderWorld(event.getCamera().getPosition(), event.getCamera().getEntity(),
                    event.getPartialTick().getGameTimeDeltaPartialTick(true), event.getModelViewMatrix());
        });
    }
}
