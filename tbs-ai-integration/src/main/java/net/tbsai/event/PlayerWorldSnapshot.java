package net.tbsai.event;

import java.util.List;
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
        String reputationTier,
        int y,
        boolean inCave,
        int light,
        String weather,
        String mainHand,
        String offHand,
        List<String> effects,
        boolean diedRecently
) {
    public PlayerWorldSnapshot {
        effects = effects == null ? List.of() : List.copyOf(effects);
    }

    public PlayerWorldSnapshot(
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
        this(
                playerId, playerName, gameTime, dayTime, dimension, health, food, biome,
                reputationScore, reputationTier,
                64, false, 15, "clear", null, null, List.of(), false
        );
    }
}
