package dev.listeningtags.neoforge;

import dev.listeningtags.ListeningTags;
import dev.listeningtags.ListeningTags.SongPacket;
import dev.listeningtags.StatsPackets;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** NeoForge entry point: wires NeoForge's events and networking to the shared server logic. */
@Mod(ListeningTags.ID)
public final class NeoForgeMod {
    public NeoForgeMod(IEventBus bus) {
        ListeningTags server = ListeningTags.SERVER;
        ListeningTags.sendToPlayer = PacketDistributor::sendToPlayer;
        ListeningTags.playerHasChannel = (player, type) -> player.connection.hasChannel(type);

        // optional() lets players without the mod still join. "2" added mainArtist to the song packet.
        //#if MC >= 1.21.7
        // Client-side handlers are registered separately, in NeoForgeClient.
        bus.addListener((RegisterPayloadHandlersEvent event) ->
                event.registrar("2").optional()
                        .playBidirectional(SongPacket.TYPE, SongPacket.CODEC,
                                (packet, context) -> { if (context.player() instanceof ServerPlayer player) server.onSongFromPlayer(packet, player); })
                        .playToServer(StatsPackets.Request.TYPE, StatsPackets.Request.CODEC,
                                (packet, context) -> { if (context.player() instanceof ServerPlayer player) server.onStatsRequest(packet, player); })
                        .playToClient(ListeningTags.RepeatPacket.TYPE, ListeningTags.RepeatPacket.CODEC)
                        .playToClient(StatsPackets.Summary.TYPE, StatsPackets.Summary.CODEC)
                        .playToClient(StatsPackets.History.TYPE, StatsPackets.History.CODEC)
                        .playToClient(StatsPackets.Changed.TYPE, StatsPackets.Changed.CODEC));
        //#else
        bus.addListener((RegisterPayloadHandlersEvent event) ->
                event.registrar("2").optional().playBidirectional(SongPacket.TYPE, SongPacket.CODEC,
                        new net.neoforged.neoforge.network.handling.DirectionalPayloadHandler<>((packet, context) -> ListeningTags.clientReceiver.accept(packet),
                                (packet, context) -> { if (context.player() instanceof ServerPlayer player) server.onSongFromPlayer(packet, player); }))
                        .playToServer(StatsPackets.Request.TYPE, StatsPackets.Request.CODEC,
                                (packet, context) -> { if (context.player() instanceof ServerPlayer player) server.onStatsRequest(packet, player); })
                        .playToClient(ListeningTags.RepeatPacket.TYPE, ListeningTags.RepeatPacket.CODEC, (packet, context) -> ListeningTags.clientRepeat.accept(packet))
                        .playToClient(StatsPackets.Summary.TYPE, StatsPackets.Summary.CODEC, (packet, context) -> ListeningTags.clientStatsSummary.accept(packet))
                        .playToClient(StatsPackets.History.TYPE, StatsPackets.History.CODEC, (packet, context) -> ListeningTags.clientStatsHistory.accept(packet))
                        .playToClient(StatsPackets.Changed.TYPE, StatsPackets.Changed.CODEC, (packet, context) -> ListeningTags.clientStatsChanged.run()));
        //#endif

        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) server.onLogin(player);
        });
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) server.onLogout(player);
        });
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> server.onTick(event.getServer()));
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> server.onServerStopped());
    }
}
