package net.tbsai.tbs;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.tbsai.TbsAiMod;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.memory.TbsAiMemoryData;
import net.thebrokenscript.api.ext.PlayerExt;
import net.thebrokenscript.data.PlayerVariables;
import net.thebrokenscript.util.ReputationEnum;

/**
 * Manages AI-driven updates to The Broken Script's per-player entity reputation
 * with strict rate-limiting so reputation cannot shift on consecutive messages.
 */
public final class TbsReputationManager {
    public static final int COOLDOWN_MINUTES = 3;
    public static final long COOLDOWN_TICKS = COOLDOWN_MINUTES * 60L * 20L;
    public static final int MIN_MESSAGES_BETWEEN_CHANGES = 4;
    public static final int MAX_STEP = 10;
    public static final int MIN_SCORE = 0;
    public static final int MAX_SCORE = 100;

    private TbsReputationManager() {
    }

    public static int clampDelta(int requestedDelta) {
        return Math.max(-MAX_STEP, Math.min(MAX_STEP, requestedDelta));
    }

    public static int clampScore(int score) {
        return Math.max(MIN_SCORE, Math.min(MAX_SCORE, score));
    }

    public static boolean canChangeReputation(TbsAiMemoryData memoryData, long currentGameTime) {
        if (memoryData == null) {
            return false;
        }
        long lastChange = memoryData.getLastRepChangeGameTime();
        if (lastChange < 0L) {
            return true;
        }
        long elapsedTicks = currentGameTime - lastChange;
        return elapsedTicks >= COOLDOWN_TICKS
                && memoryData.getMessagesSinceRepChange() >= MIN_MESSAGES_BETWEEN_CHANGES;
    }

    public static int getReputationScore(ServerPlayer player) {
        if (player == null) {
            return 50;
        }
        try {
            PlayerVariables vars = PlayerExt.INSTANCE.getVars(player);
            if (vars != null) {
                return clampScore(vars.getEntityReputation());
            }
        } catch (Throwable ignored) {
        }
        return 50;
    }

    public static String getReputationTier(ServerPlayer player) {
        if (player == null) {
            return "NORMAL";
        }
        try {
            ReputationEnum rep = PlayerExt.INSTANCE.getReputation(player);
            if (rep != null) {
                return rep.name();
            }
        } catch (Throwable ignored) {
        }
        return "NORMAL";
    }

    /**
     * Applies a bounded LLM reputation delta when the cooldown and message-count gates allow it.
     *
     * @return the actual applied score delta, or 0 if skipped/gated
     */
    public static int tryApplyReputationChange(
            ServerLevel level,
            ServerPlayer player,
            TbsAiMemoryData memoryData,
            int requestedDelta
    ) {
        if (level == null || player == null || memoryData == null || requestedDelta == 0) {
            return 0;
        }

        long gameTime = level.getGameTime();
        if (!canChangeReputation(memoryData, gameTime)) {
            if (TbsAiConfig.DEBUG_LOGGING.get()) {
                TbsAiMod.LOGGER.debug(
                        "Skipping AI reputation change ({}) for {}: gate active (msgs={}, elapsedTicks={})",
                        requestedDelta,
                        player.getName().getString(),
                        memoryData.getMessagesSinceRepChange(),
                        gameTime - memoryData.getLastRepChangeGameTime()
                );
            }
            return 0;
        }

        int boundedDelta = clampDelta(requestedDelta);
        try {
            PlayerVariables vars = PlayerExt.INSTANCE.getVars(player);
            if (vars == null) {
                return 0;
            }
            int oldScore = clampScore(vars.getEntityReputation());
            int newScore = clampScore(oldScore + boundedDelta);
            int appliedDelta = newScore - oldScore;
            if (appliedDelta != 0) {
                vars.setEntityReputation(newScore);
                PlayerExt.INSTANCE.syncVars(player);
            }
            memoryData.markReputationChanged(gameTime);

            if (TbsAiConfig.DEBUG_LOGGING.get()) {
                TbsAiMod.LOGGER.debug(
                        "AI adjusted TBS reputation for {}: {} -> {} (delta={}, tier={})",
                        player.getName().getString(),
                        oldScore,
                        newScore,
                        appliedDelta,
                        getReputationTier(player)
                );
            }
            return appliedDelta;
        } catch (Throwable t) {
            TbsAiMod.LOGGER.warn("Failed updating TBS reputation for {}: {}", player.getName().getString(), t.getMessage());
            return 0;
        }
    }
}
