package net.tbsai.event;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.tbsai.llm.LlmManager;

/**
 * Thin NeoForge event adapter forwarding server chat, tick, logout, shutdown,
 * and command event triggers into {@link ChatTurnOrchestrator}.
 */
public final class ChatHandler {
    private static volatile MinecraftServer activeServer;
    private static volatile ChatTurnOrchestrator activeOrchestrator;

    private ChatHandler() {
    }

    private static ChatTurnOrchestrator getOrchestrator(MinecraftServer server) {
        ChatTurnOrchestrator current = activeOrchestrator;
        if (current != null && activeServer == server) {
            return current;
        }
        synchronized (ChatHandler.class) {
            if (activeOrchestrator == null || activeServer != server) {
                activeServer = server;
                activeOrchestrator = new ChatTurnOrchestrator(
                        new MinecraftTbsWorldAdapter(server),
                        LlmManager::getClient,
                        OrchestratorSettings::fromConfig
                );
            }
            return activeOrchestrator;
        }
    }

    public static EventOutcome executeCommandEvent(ServerPlayer player, String eventId) {
        if (player == null || player.server == null) {
            return EventOutcome.FAILED;
        }
        return getOrchestrator(player.server).tryExecuteEvent(
                player.getUUID(),
                player.serverLevel().getGameTime(),
                eventId,
                true
        );
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onServerChat(ServerChatEvent event) {
        if (event.isCanceled()) {
            return;
        }
        ServerPlayer player = event.getPlayer();
        if (player == null || player.server == null) {
            return;
        }
        getOrchestrator(player.server).onPlayerChat(
                player.getUUID(),
                event.getRawText(),
                player.serverLevel().getGameTime()
        );
    }

    @SubscribeEvent
    public static void onServerTick(ServerTickEvent.Post event) {
        ChatTurnOrchestrator orchestrator = activeOrchestrator;
        if (orchestrator != null) {
            orchestrator.onServerTick();
        }
    }

    @SubscribeEvent
    public static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ChatTurnOrchestrator orchestrator = activeOrchestrator;
            if (orchestrator != null) {
                orchestrator.onPlayerLoggedOut(player.getUUID());
            }
        }
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        synchronized (ChatHandler.class) {
            if (activeOrchestrator != null) {
                activeOrchestrator.onServerStopping();
                activeOrchestrator = null;
            }
            activeServer = null;
        }
    }
}
