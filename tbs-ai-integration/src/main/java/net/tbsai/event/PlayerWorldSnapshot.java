package net.tbsai.event;

import java.util.UUID;

/**
 * Plain value snapshot of a player's Minecraft and TBS state used to assemble user prompts
 * without leaking ServerLevel/ServerPlayer into the chat orchestrator.
 */
public record PlayerWorldSnapshot(
        UUID playerId,
        String playerName,
        long gameTime,
        long dayTime,
        String dimension,
        double health,
        int food,
        String biome,
        int reputationScore,
        String reputationTier
) {
}
