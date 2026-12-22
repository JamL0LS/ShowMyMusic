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

/** NeoForge client entry point: registers keys, commands and render hooks for the shared client logic. */
@Mod(value = ListeningTags.ID, dist = Dist.CLIENT)
public final class NeoForgeClient {
    public NeoForgeClient(IEventBus bus, ModContainer container) {
        ClientMod.init();
        //#if MC >= 1.21.7
        ClientMod.sendToServer = net.neoforged.neoforge.client.network.ClientPacketDistributor::sendToServer;
        bus.addListener((net.neoforged.neoforge.client.network.event.RegisterClientPayloadHandlersEvent event) -> {
            event.register(dev.listeningtags.ListeningTags.SongPacket.TYPE, (packet, context) -> ListeningTags.clientReceiver.accept(packet));
            event.register(ListeningTags.RepeatPacket.TYPE, (packet, context) -> ListeningTags.clientRepeat.accept(packet));
            event.register(dev.listeningtags.StatsPackets.Summary.TYPE, (packet, context) -> ListeningTags.clientStatsSummary.accept(packet));
            event.register(dev.listeningtags.StatsPackets.History.TYPE, (packet, context) -> ListeningTags.clientStatsHistory.accept(packet));
            event.register(dev.listeningtags.StatsPackets.Changed.TYPE, (packet, context) -> ListeningTags.clientStatsChanged.run());
        });
        //#else
        ClientMod.sendToServer = net.neoforged.neoforge.network.PacketDistributor::sendToServer;
        //#endif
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
        //#if MC >= 26.2
        // 26.2 dropped immediate drawing, so cards are submitted with the rest of the level there.
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.SubmitCustomGeometryEvent event) -> {
            dev.listeningtags.client.MusicCardRenderer.collector = event.getSubmitNodeCollector();
            ClientMod.renderWorld();
            dev.listeningtags.client.MusicCardRenderer.collector = null;
        });
        //#elseif MC >= 1.21.6
        // From 1.21.6 each stage is its own event; AfterLevel comes after clouds and weather.
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent.AfterLevel event) -> ClientMod.renderWorld());
        //#elseif MC >= 1.21.2
        // The event's model-view matrix doesn't place the card on 1.21.2, so let ClientMod work it out from the camera.
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent event) -> {
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) ClientMod.renderWorld();
        });
        //#else
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent event) -> {
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
            ClientMod.renderWorld(event.getCamera().getPosition(), event.getCamera().getEntity(),
                    event.getPartialTick().getGameTimeDeltaPartialTick(true), event.getModelViewMatrix());
        });
        //#endif
    }
}
