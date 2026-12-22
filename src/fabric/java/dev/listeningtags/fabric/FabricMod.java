package dev.listeningtags.fabric;

import dev.listeningtags.ListeningTags;
import dev.listeningtags.ListeningTags.SongPacket;
import dev.listeningtags.StatsPackets;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;

/**
 * Fabric entry point: wires Fabric API's events and networking to the shared server logic.
 * Fabric doesn't require matching mods on both sides, so players without the mod can still join.
 */
public final class FabricMod implements ModInitializer {
    @Override
    public void onInitialize() {
        ListeningTags server = ListeningTags.SERVER;
        PayloadTypeRegistry.playC2S().register(SongPacket.TYPE, SongPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(SongPacket.TYPE, SongPacket.CODEC);
        PayloadTypeRegistry.playS2C().register(ListeningTags.RepeatPacket.TYPE, ListeningTags.RepeatPacket.CODEC);
        PayloadTypeRegistry.playC2S().register(StatsPackets.Request.TYPE, StatsPackets.Request.CODEC);
        PayloadTypeRegistry.playS2C().register(StatsPackets.Summary.TYPE, StatsPackets.Summary.CODEC);
        PayloadTypeRegistry.playS2C().register(StatsPackets.History.TYPE, StatsPackets.History.CODEC);
        PayloadTypeRegistry.playS2C().register(StatsPackets.Changed.TYPE, StatsPackets.Changed.CODEC);

        ListeningTags.sendToPlayer = ServerPlayNetworking::send;
        ListeningTags.playerHasChannel = ServerPlayNetworking::canSend;
        ServerPlayNetworking.registerGlobalReceiver(SongPacket.TYPE, (packet, context) -> server.onSongFromPlayer(packet, context.player()));
        ServerPlayNetworking.registerGlobalReceiver(StatsPackets.Request.TYPE, (packet, context) -> server.onStatsRequest(packet, context.player()));

        ServerPlayConnectionEvents.JOIN.register((handler, sender, minecraft) -> server.onLogin(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, minecraft) -> server.onLogout(handler.player));
        ServerTickEvents.END_SERVER_TICK.register(server::onTick);
        ServerLifecycleEvents.SERVER_STOPPED.register(minecraft -> server.onServerStopped());
    }
}
