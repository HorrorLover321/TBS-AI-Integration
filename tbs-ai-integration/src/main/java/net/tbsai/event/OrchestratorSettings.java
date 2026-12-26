package net.tbsai.event;

import net.tbsai.config.TbsAiConfig;

/**
 * Plain runtime configuration snapshot consumed by {@link ChatTurnOrchestrator}.
 */
public record OrchestratorSettings(
        boolean respectNativeResponses,
        boolean memoryEnabled,
        int summaryEvery,
        int maxTokens,
        int artifactMaxTokens,
        boolean eventsEnabled,
        int eventCooldownMinutes,
        int maxEventsPerHour,
        boolean artifactsEnabled,
        int artifactCooldownMinutes,
        int maxArtifactsPerHour,
        int caveSoundChance,
        String systemPromptOverride,
        boolean debugLogging
) {
    public static OrchestratorSettings fromConfig() {
        return new OrchestratorSettings(
                TbsAiConfig.DEFAULT_RESPECT_NATIVE_RESPONSES,
                TbsAiConfig.DEFAULT_MEMORY_ENABLED,
                TbsAiConfig.DEFAULT_SUMMARY_EVERY,
                TbsAiConfig.MAX_TOKENS.get(),
                TbsAiConfig.ARTIFACT_MAX_TOKENS.get(),
                TbsAiConfig.EVENTS_ENABLED.get(),
                TbsAiConfig.EVENT_COOLDOWN_MINUTES.get(),
                TbsAiConfig.MAX_EVENTS_PER_HOUR.get(),
                TbsAiConfig.ARTIFACTS_ENABLED.get(),
                TbsAiConfig.ARTIFACT_COOLDOWN_MINUTES.get(),
                TbsAiConfig.MAX_ARTIFACTS_PER_HOUR.get(),
                TbsAiConfig.DEFAULT_CAVE_SOUND_CHANCE,
                TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.get(),
                TbsAiConfig.DEBUG_LOGGING.get()
        );
    }

    public static OrchestratorSettings defaults() {
        return new OrchestratorSettings(
                TbsAiConfig.DEFAULT_RESPECT_NATIVE_RESPONSES,
                TbsAiConfig.DEFAULT_MEMORY_ENABLED,
                TbsAiConfig.DEFAULT_SUMMARY_EVERY,
                TbsAiConfig.DEFAULT_MAX_TOKENS,
                TbsAiConfig.DEFAULT_ARTIFACT_MAX_TOKENS,
                TbsAiConfig.DEFAULT_EVENTS_ENABLED,
                TbsAiConfig.DEFAULT_EVENT_COOLDOWN_MINUTES,
                TbsAiConfig.DEFAULT_MAX_EVENTS_PER_HOUR,
                TbsAiConfig.DEFAULT_ARTIFACTS_ENABLED,
                TbsAiConfig.DEFAULT_ARTIFACT_COOLDOWN_MINUTES,
                TbsAiConfig.DEFAULT_MAX_ARTIFACTS_PER_HOUR,
                TbsAiConfig.DEFAULT_CAVE_SOUND_CHANCE,
                TbsAiConfig.DEFAULT_SYSTEM_PROMPT_OVERRIDE,
                TbsAiConfig.DEFAULT_DEBUG_LOGGING
        );
    }
}
