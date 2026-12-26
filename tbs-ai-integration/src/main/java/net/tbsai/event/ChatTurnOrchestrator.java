package net.tbsai.event;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.tbsai.TbsAiMod;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.llm.LlmClient;
import net.tbsai.llm.LlmResponse;
import net.tbsai.llm.NullArtifact;
import net.tbsai.memory.MemoryEntry;
import net.tbsai.memory.TbsAiMemoryData;
import net.tbsai.tbs.NullContract;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Deep in-process chat turn orchestrator owning the full lifecycle of player-to-Null turns:
 * input filtering, native TBS priority, per-player in-flight/pending serialization, world-state
 * and rolling-summary prompt assembly, tick scheduling, persisted event/artifact/reputation rate limits,
 * failure fallbacks, death tracking, and logout/shutdown cleanup.
 */
public final class ChatTurnOrchestrator {

    public record PendingMessage(String text, long sentAtMs) {
    }

    private record QueuedTurn(String text, long gameTime, long sentAtMs) {
    }

    public static final int MIN_REPLY_DELAY_MS = 4000;
    public static final int MAX_REPLY_DELAY_MS = 8000;
    public static final int LINE_SPACING_TICKS = 24;
    public static final int EVENT_AFTER_LAST_LINE_TICKS = 20;
    public static final int MIN_SUBTLE_ARTIFACT_DELAY_TICKS = 80;   // 4s (actionbar, fake_advancement)
    public static final int MAX_SUBTLE_ARTIFACT_DELAY_TICKS = 160;  // 8s
    public static final int MIN_WORLD_ARTIFACT_DELAY_TICKS = 200;   // 10s (sign, book, system_popup)
    public static final int MAX_WORLD_ARTIFACT_DELAY_TICKS = 500;   // 25s
    private static final int MAX_SUPERSEDED_PER_PLAYER = 40;

    private static final class ScheduledTask {
        final UUID playerId;
        final long targetTick;
        final Runnable action;

        ScheduledTask(UUID playerId, long targetTick, Runnable action) {
            this.playerId = playerId;
            this.targetTick = targetTick;
            this.action = action;
        }
    }

    private final TbsWorldAdapter world;
    private final Supplier<LlmClient> llmClientSupplier;
    private final Supplier<OrchestratorSettings> settingsSupplier;
    private final LongSupplier clockMs;
    private final Random random;

    private final Set<UUID> inFlightPlayers = ConcurrentHashMap.newKeySet();
    private final Map<UUID, QueuedTurn> pendingMessages = new ConcurrentHashMap<>();
    private final Map<UUID, List<QueuedTurn>> supersededMessages = new ConcurrentHashMap<>();
    private final Set<UUID> inFlightSummaries = ConcurrentHashMap.newKeySet();
    private final List<ScheduledTask> scheduledTasks = new ArrayList<>();
    private long currentTick = 0L;

    public ChatTurnOrchestrator(
            TbsWorldAdapter world,
            Supplier<LlmClient> llmClientSupplier,
            Supplier<OrchestratorSettings> settingsSupplier
    ) {
        this(world, llmClientSupplier, settingsSupplier, System::currentTimeMillis, new Random());
    }

    public ChatTurnOrchestrator(
            TbsWorldAdapter world,
            Supplier<LlmClient> llmClientSupplier,
            Supplier<OrchestratorSettings> settingsSupplier,
            LongSupplier clockMs,
            Random random
    ) {
        this.world = Objects.requireNonNull(world, "world");
        this.llmClientSupplier = Objects.requireNonNull(llmClientSupplier, "llmClientSupplier");
        this.settingsSupplier = Objects.requireNonNull(settingsSupplier, "settingsSupplier");
        this.clockMs = Objects.requireNonNull(clockMs, "clockMs");
        this.random = Objects.requireNonNull(random, "random");
    }

    public void onPlayerDeath(UUID playerId, long gameTime) {
        if (playerId == null) {
            return;
        }
        world.getMemory(playerId).markPlayerDied(gameTime);
    }

    public void onPlayerChat(UUID playerId, String rawText, long gameTime) {
        if (playerId == null || rawText == null || rawText.isBlank()) {
            return;
        }
        String trimmed = rawText.trim();
        if (trimmed.startsWith("/")) {
            return;
        }

        OrchestratorSettings settings = settingsSupplier.get();
        long sentAtMs = clockMs.getAsLong();
        TbsAiMemoryData memoryData = world.getMemory(playerId);

        // Native TBS chat responses take priority without advancing the AI reputation message gate
        if (settings.respectNativeResponses() && world.hasNativeChatResponse(playerId, trimmed)) {
            if (settings.memoryEnabled()) {
                memoryData.addEntry("player", trimmed, gameTime, false);
            }
            if (settings.debugLogging()) {
                TbsAiMod.LOGGER.debug("TBS native response matched for message '{}'. Bypassing LLM.", trimmed);
            }
            return;
        }

        memoryData.incrementMessagesSinceRepChange();

        // At most 1 in-flight LLM turn per player; keep only the latest queued message
        if (!inFlightPlayers.add(playerId)) {
            QueuedTurn previousPending = pendingMessages.put(playerId, new QueuedTurn(trimmed, gameTime, sentAtMs));
            if (previousPending != null && settings.memoryEnabled()) {
                supersededMessages.compute(playerId, (id, list) -> {
                    List<QueuedTurn> target = list != null ? list : new ArrayList<>();
                    target.add(previousPending);
                    while (target.size() > MAX_SUPERSEDED_PER_PLAYER) {
                        target.remove(0);
                    }
                    return target;
                });
            }
            if (settings.debugLogging()) {
                TbsAiMod.LOGGER.debug("Request in-flight for {}. Queued pending message.", playerId);
            }
            return;
        }

        processChatRequest(playerId, trimmed, gameTime, sentAtMs);
    }

    private void processChatRequest(UUID playerId, String message, long messageGameTime, long sentAtMs) {
        OrchestratorSettings settings = settingsSupplier.get();
        TbsAiMemoryData memoryData = world.getMemory(playerId);
        PlayerWorldSnapshot snapshot = world.captureWorldSnapshot(playerId);
        if (snapshot == null) {
            inFlightPlayers.remove(playerId);
            return;
        }

        boolean artifactAllowed = canCreateArtifact(memoryData, snapshot.gameTime(), settings);
        int requestMaxTokens = artifactAllowed ? settings.artifactMaxTokens() : settings.maxTokens();
        int delayMs = sampleReplyDelayMs(random);
        String userPrompt = buildUserPrompt(snapshot, message, memoryData, settings.memoryEnabled(), artifactAllowed);
        String systemPrompt = NullContract.buildSystemPrompt(settings.systemPromptOverride());

        try {
            llmClientSupplier.get().generate(systemPrompt, userPrompt, requestMaxTokens)
                    .whenComplete((response, throwable) -> world.executeOnServerThread(() -> {
                        try {
                            if (throwable != null) {
                                handleFailure(playerId, snapshot.playerName(), message, messageGameTime, memoryData, throwable);
                            } else if (response != null) {
                                int baseTicks = computeRemainingTicks(sentAtMs, delayMs, clockMs.getAsLong());
                                handleSuccess(playerId, snapshot.playerName(), message, messageGameTime, response, memoryData, baseTicks);
                            }
                        } finally {
                            finishTurnAndDrainPending(playerId);
                        }
                    }));
        } catch (Throwable syncFailure) {
            handleFailure(playerId, snapshot.playerName(), message, messageGameTime, memoryData, syncFailure);
            finishTurnAndDrainPending(playerId);
        }
    }

    private void finishTurnAndDrainPending(UUID playerId) {
        List<QueuedTurn> superseded = supersededMessages.remove(playerId);
        if (superseded != null && !superseded.isEmpty() && world.isPlayerActive(playerId)) {
            OrchestratorSettings settings = settingsSupplier.get();
            if (settings.memoryEnabled()) {
                TbsAiMemoryData memoryData = world.getMemory(playerId);
                for (QueuedTurn skipped : superseded) {
                    memoryData.addEntry("player", skipped.text(), skipped.gameTime(), false);
                }
            }
        }

        inFlightPlayers.remove(playerId);
        QueuedTurn nextMsg = pendingMessages.remove(playerId);
        if (nextMsg != null && world.isPlayerActive(playerId)) {
            if (inFlightPlayers.add(playerId)) {
                processChatRequest(playerId, nextMsg.text(), nextMsg.gameTime(), nextMsg.sentAtMs());
            }
        }
    }

    private void handleSuccess(
            UUID playerId,
            String playerName,
            String playerMessage,
            long playerMessageGameTime,
            LlmResponse response,
            TbsAiMemoryData memoryData,
            int baseTicks
    ) {
        if (!world.isPlayerActive(playerId)) {
            return;
        }

        OrchestratorSettings settings = settingsSupplier.get();
        long gameTime = world.getCurrentGameTime(playerId);

        List<String> rawMessages = response.messages();
        int lineCount = Math.min(rawMessages.size(), NullContract.MAX_REPLY_LINES);

        if (settings.memoryEnabled()) {
            memoryData.addEntry("player", playerMessage, playerMessageGameTime, false);
            for (int i = 0; i < lineCount; i++) {
                memoryData.addEntry("null", rawMessages.get(i), gameTime, false);
            }
        }

        // Trigger rolling summary with per-player in-flight guard
        if (settings.memoryEnabled()
                && memoryData.getEntriesSinceLastSummary() >= settings.summaryEvery()
                && inFlightSummaries.add(playerId)) {
            triggerSummary(playerId, memoryData, settings);
        }

        if (lineCount == 0) {
            return;
        }

        // Apply optional bounded TBS reputation change when rate limits allow
        if (response.reputationChange() != 0) {
            tryApplyReputationChange(playerId, playerName, gameTime, memoryData, response.reputationChange(), settings);
        }

        // Schedule Null's lines spaced by 24 ticks (1.2s)
        for (int lineIndex = 0; lineIndex < lineCount; lineIndex++) {
            int delayTicks = baseTicks + lineIndex * LINE_SPACING_TICKS;
            final String textToSend = rawMessages.get(lineIndex);
            scheduleTask(playerId, delayTicks, () -> {
                if (world.isPlayerActive(playerId)) {
                    world.sendNullChatLine(playerId, textToSend);
                }
            });
        }

        int lastLineDelay = (lineCount - 1) * LINE_SPACING_TICKS;

        // Schedule optional cave sound aligned with the last line
        int caveChance = settings.caveSoundChance();
        if (caveChance > 0) {
            scheduleTask(playerId, baseTicks + lastLineDelay, () -> {
                if (world.isPlayerActive(playerId) && random.nextInt(100) < caveChance) {
                    world.playCaveSound(playerId);
                }
            });
        }

        // Schedule optional catalog event 20 ticks after the last line
        String eventId = response.event();
        boolean scheduledEvent = false;
        if (eventId != null && NullContract.isValidEventId(eventId)) {
            scheduledEvent = true;
            int eventDelay = baseTicks + lastLineDelay + EVENT_AFTER_LAST_LINE_TICKS;
            scheduleTask(playerId, eventDelay, () -> {
                if (!world.isPlayerActive(playerId)) {
                    return;
                }
                tryExecuteEvent(playerId, world.getCurrentGameTime(playerId), eventId, false);
            });
        }

        // Schedule optional delayed contextual artifact (mutually exclusive with an event on the same turn)
        NullArtifact artifact = response.artifact();
        if (!scheduledEvent && artifact != null) {
            int artifactDelay = baseTicks + lastLineDelay + sampleArtifactDelayTicks(artifact.type(), random);
            scheduleTask(playerId, artifactDelay, () -> {
                if (!world.isPlayerActive(playerId)) {
                    return;
                }
                tryExecuteArtifact(playerId, world.getCurrentGameTime(playerId), artifact, false);
            });
        }
    }

    private void handleFailure(
            UUID playerId,
            String playerName,
            String playerMessage,
            long playerMessageGameTime,
            TbsAiMemoryData memoryData,
            Throwable throwable
    ) {
        String sanitizedError = TbsAiConfig.sanitize(throwable.getMessage());
        TbsAiMod.LOGGER.error("LLM request failed for player {}: {}", playerName, sanitizedError);

        if (world.isPlayerActive(playerId) && settingsSupplier.get().memoryEnabled()) {
            memoryData.addEntry("player", playerMessage, playerMessageGameTime, false);
        }

        if (random.nextInt(100) < 10 && world.isPlayerActive(playerId)) {
            world.sendNullChatLine(playerId, NullContract.randomFallbackPhrase(random));
        }
    }

    private void triggerSummary(UUID playerId, TbsAiMemoryData memoryData, OrchestratorSettings settings) {
        int entriesToSummarize = memoryData.getEntriesSinceLastSummary();
        int fetchCount = Math.max(settings.summaryEvery(), entriesToSummarize);
        List<MemoryEntry> entries = memoryData.getRecentEntries(fetchCount);
        String prompt = buildSummaryPrompt(memoryData.getSummary(), entries);

        try {
            llmClientSupplier.get().summarize(prompt).whenComplete((summary, throwable) ->
                    world.executeOnServerThread(() -> {
                        try {
                            if (throwable != null) {
                                TbsAiMod.LOGGER.warn("Failed generating rolling summary: {}. Will retry later.",
                                        TbsAiConfig.sanitize(throwable.getMessage()));
                                // Never underflow below 0 when summaryEvery < 10 (e.g. minimum 5)
                                memoryData.setEntriesSinceLastSummary(Math.max(0, settings.summaryEvery() - 10));
                            } else if (summary != null && !summary.isBlank()) {
                                memoryData.setSummary(summary.trim(), entriesToSummarize);
                                if (settings.debugLogging()) {
                                    TbsAiMod.LOGGER.debug("Updated rolling summary for player UUID {}", playerId);
                                }
                            }
                        } finally {
                            inFlightSummaries.remove(playerId);
                        }
                    }));
        } catch (Throwable syncFailure) {
            TbsAiMod.LOGGER.warn("Failed dispatching rolling summary: {}", TbsAiConfig.sanitize(syncFailure.getMessage()));
            memoryData.setEntriesSinceLastSummary(Math.max(0, settings.summaryEvery() - 10));
            inFlightSummaries.remove(playerId);
        }
    }

    private void tryApplyReputationChange(
            UUID playerId,
            String playerName,
            long gameTime,
            TbsAiMemoryData memoryData,
            int requestedDelta,
            OrchestratorSettings settings
    ) {
        if (!canChangeReputation(memoryData, gameTime)) {
            if (settings.debugLogging()) {
                TbsAiMod.LOGGER.debug(
                        "Skipping AI reputation change ({}) for {}: gate active (msgs={}, elapsedTicks={})",
                        requestedDelta,
                        playerName,
                        memoryData.getMessagesSinceRepChange(),
                        gameTime - memoryData.getLastRepChangeGameTime()
                );
            }
            return;
        }

        int boundedDelta = NullContract.clampReputationDelta(requestedDelta);
        Integer applied = world.applyReputationDelta(playerId, boundedDelta);
        if (applied != null) {
            memoryData.markReputationChanged(gameTime);
            if (settings.debugLogging()) {
                TbsAiMod.LOGGER.debug("AI adjusted TBS reputation for {} by {}", playerName, applied);
            }
        }
    }

    public EventOutcome tryExecuteEvent(UUID playerId, long gameTime, String eventId, boolean bypassRateLimits) {
        String normalizedId = NullContract.normalizeEventId(eventId);
        if (!NullContract.isValidEventId(normalizedId)) {
            return EventOutcome.UNKNOWN_ID;
        }

        OrchestratorSettings settings = settingsSupplier.get();
        TbsAiMemoryData memoryData = world.getMemory(playerId);

        if (!bypassRateLimits) {
            if (!settings.eventsEnabled()) {
                return EventOutcome.EVENTS_DISABLED;
            }
            if (!canTriggerEvent(memoryData, gameTime, settings)) {
                if (settings.debugLogging()) {
                    TbsAiMod.LOGGER.debug("Event {} rate-limited or on cooldown for player {}", normalizedId, playerId);
                }
                return EventOutcome.RATE_LIMITED;
            }
        }

        EventOutcome outcome = world.runCatalogEvent(playerId, normalizedId);
        if (outcome == EventOutcome.EXECUTED) {
            memoryData.recordEventExecution(normalizedId, gameTime, !bypassRateLimits);
            if (settings.debugLogging()) {
                TbsAiMod.LOGGER.debug("Successfully executed event {} for player {}", normalizedId, playerId);
            }
        } else if (outcome == EventOutcome.CANNOT_EXECUTE && settings.debugLogging()) {
            TbsAiMod.LOGGER.debug("Event {} cannot execute for player {}", normalizedId, playerId);
        }
        return outcome;
    }

    public ArtifactOutcome tryExecuteArtifact(UUID playerId, long gameTime, NullArtifact artifact, boolean bypassRateLimits) {
        if (artifact == null) {
            return ArtifactOutcome.INVALID;
        }

        OrchestratorSettings settings = settingsSupplier.get();
        TbsAiMemoryData memoryData = world.getMemory(playerId);

        if (!bypassRateLimits) {
            if (!settings.artifactsEnabled()) {
                return ArtifactOutcome.ARTIFACTS_DISABLED;
            }
            if (!canCreateArtifact(memoryData, gameTime, settings)) {
                if (settings.debugLogging()) {
                    TbsAiMod.LOGGER.debug("Artifact {} rate-limited or on cooldown for player {}", artifact.type().id(), playerId);
                }
                return ArtifactOutcome.RATE_LIMITED;
            }
        }

        ArtifactOutcome outcome = world.executeArtifact(playerId, artifact);
        if (outcome == ArtifactOutcome.EXECUTED) {
            memoryData.recordArtifactExecution(artifact.type().id(), gameTime, !bypassRateLimits);
            if (settings.debugLogging()) {
                TbsAiMod.LOGGER.debug("Successfully executed artifact {} for player {}", artifact.type().id(), playerId);
            }
        } else if (outcome == ArtifactOutcome.CANNOT_EXECUTE && settings.debugLogging()) {
            TbsAiMod.LOGGER.debug("Artifact {} cannot execute for player {}", artifact.type().id(), playerId);
        }
        return outcome;
    }

    public void onServerTick() {
        List<Runnable> readyToRun = new ArrayList<>();
        synchronized (scheduledTasks) {
            currentTick++;
            Iterator<ScheduledTask> it = scheduledTasks.iterator();
            while (it.hasNext()) {
                ScheduledTask task = it.next();
                if (currentTick >= task.targetTick) {
                    readyToRun.add(task.action);
                    it.remove();
                }
            }
        }

        for (Runnable action : readyToRun) {
            try {
                action.run();
            } catch (Throwable t) {
                TbsAiMod.LOGGER.error("Error executing scheduled server task: {}", t.getMessage(), t);
            }
        }
    }

    public void onPlayerLoggedOut(UUID playerId) {
        if (playerId == null) {
            return;
        }
        inFlightPlayers.remove(playerId);
        pendingMessages.remove(playerId);
        supersededMessages.remove(playerId);
        inFlightSummaries.remove(playerId);
        synchronized (scheduledTasks) {
            scheduledTasks.removeIf(task -> playerId.equals(task.playerId));
        }
    }

    public void onServerStopping() {
        inFlightPlayers.clear();
        pendingMessages.clear();
        supersededMessages.clear();
        inFlightSummaries.clear();
        synchronized (scheduledTasks) {
            scheduledTasks.clear();
            currentTick = 0L;
        }
    }

    private void scheduleTask(UUID playerId, int delayTicks, Runnable action) {
        synchronized (scheduledTasks) {
            long runTick = currentTick + Math.max(0, delayTicks);
            scheduledTasks.add(new ScheduledTask(playerId, runTick, action));
        }
    }

    public static boolean canChangeReputation(TbsAiMemoryData memoryData, long currentGameTime) {
        if (memoryData == null) {
            return false;
        }
        long lastChange = memoryData.getLastRepChangeGameTime();
        if (lastChange < 0L) {
            return true;
        }
        boolean cooldownMet = currentGameTime < lastChange
                || (currentGameTime - lastChange) >= NullContract.REPUTATION_COOLDOWN_TICKS;
        return cooldownMet
                && memoryData.getMessagesSinceRepChange() >= NullContract.REPUTATION_MIN_MESSAGES;
    }

    public static boolean canTriggerEvent(TbsAiMemoryData memoryData, long currentGameTime, OrchestratorSettings settings) {
        if (memoryData == null || settings == null || !settings.eventsEnabled()) {
            return false;
        }
        long cooldownTicks = (long) settings.eventCooldownMinutes() * 60L * 20L;
        long lastTime = memoryData.getLastEventGameTime();
        if (lastTime >= 0L && currentGameTime >= lastTime && (currentGameTime - lastTime) < cooldownTicks) {
            return false;
        }
        return memoryData.countEventsInRollingHour(currentGameTime) < settings.maxEventsPerHour();
    }

    public static boolean canCreateArtifact(TbsAiMemoryData memoryData, long currentGameTime, OrchestratorSettings settings) {
        if (memoryData == null || settings == null || !settings.artifactsEnabled()) {
            return false;
        }
        long cooldownTicks = (long) settings.artifactCooldownMinutes() * 60L * 20L;
        long lastTime = memoryData.getLastArtifactGameTime();
        if (lastTime >= 0L && currentGameTime >= lastTime && (currentGameTime - lastTime) < cooldownTicks) {
            return false;
        }
        return memoryData.countArtifactsInRollingHour(currentGameTime) < settings.maxArtifactsPerHour();
    }

    public static boolean isRecentDeath(TbsAiMemoryData memoryData, long currentGameTime) {
        if (memoryData == null) {
            return false;
        }
        long lastDeath = memoryData.getLastDeathGameTime();
        return lastDeath >= 0L
                && currentGameTime >= lastDeath
                && (currentGameTime - lastDeath) <= NullContract.RECENT_DEATH_WINDOW_TICKS;
    }

    public static String buildUserPrompt(PlayerWorldSnapshot snapshot, String currentMessage, TbsAiMemoryData memoryData) {
        return buildUserPrompt(snapshot, currentMessage, memoryData, true, true);
    }

    public static String buildUserPrompt(
            PlayerWorldSnapshot snapshot,
            String currentMessage,
            TbsAiMemoryData memoryData,
            boolean includeMemory
    ) {
        return buildUserPrompt(snapshot, currentMessage, memoryData, includeMemory, true);
    }

    public static String buildUserPrompt(
            PlayerWorldSnapshot snapshot,
            String currentMessage,
            TbsAiMemoryData memoryData,
            boolean includeMemory,
            boolean canCreateArtifact
    ) {
        StringBuilder sb = new StringBuilder();

        JsonObject worldState = new JsonObject();
        worldState.addProperty("player", snapshot.playerName());
        worldState.addProperty("reputation", snapshot.reputationTier());
        worldState.addProperty("reputation_score", NullContract.clampReputationScore(snapshot.reputationScore()));
        worldState.addProperty("can_change_reputation", canChangeReputation(memoryData, snapshot.gameTime()));
        if (!canCreateArtifact) {
            worldState.addProperty("can_create_artifact", false);
        }

        long day = snapshot.dayTime() / 24000L;
        long timeOfDay = Math.floorMod(snapshot.dayTime(), 24000L);
        String timeStr;
        if (timeOfDay < 1000L || timeOfDay >= 23000L) {
            timeStr = "dawn";
        } else if (timeOfDay < 12000L) {
            timeStr = "day";
        } else if (timeOfDay < 13000L) {
            timeStr = "dusk";
        } else {
            timeStr = "night";
        }
        worldState.addProperty("day", day);
        worldState.addProperty("time", timeStr);
        worldState.addProperty("dimension", snapshot.dimension());
        worldState.addProperty("health", Math.round(snapshot.health() * 10.0) / 10.0);
        worldState.addProperty("food", snapshot.food());
        worldState.addProperty("biome", snapshot.biome());
        worldState.addProperty("y", snapshot.y());
        if (snapshot.inCave()) {
            worldState.addProperty("in_cave", true);
        }
        worldState.addProperty("light", Math.max(0, Math.min(15, snapshot.light())));

        String weather = snapshot.weather();
        if (weather != null && !weather.isBlank() && !"clear".equalsIgnoreCase(weather) && !snapshot.inCave()) {
            worldState.addProperty("weather", weather);
        }

        if (snapshot.mainHand() != null && !snapshot.mainHand().isBlank()) {
            worldState.addProperty("main_hand", snapshot.mainHand());
        }
        if (snapshot.offHand() != null && !snapshot.offHand().isBlank()) {
            worldState.addProperty("off_hand", snapshot.offHand());
        }
        if (!snapshot.effects().isEmpty()) {
            JsonArray effectsArr = new JsonArray();
            for (String effect : snapshot.effects()) {
                if (effect != null && !effect.isBlank()) {
                    effectsArr.add(effect);
                }
            }
            if (!effectsArr.isEmpty()) {
                worldState.add("effects", effectsArr);
            }
        }
        if (snapshot.diedRecently() || isRecentDeath(memoryData, snapshot.gameTime())) {
            worldState.addProperty("died_recently", true);
        }

        JsonArray eventsArr = new JsonArray();
        List<String> recentEvents = memoryData.getRecentEvents();
        int startEv = Math.max(0, recentEvents.size() - 3);
        for (int i = startEv; i < recentEvents.size(); i++) {
            eventsArr.add(recentEvents.get(i));
        }
        worldState.add("recent_events", eventsArr);

        sb.append("CURRENT WORLD STATE:\n").append(worldState).append("\n\n");

        if (includeMemory) {
            String summary = memoryData.getSummary();
            if (summary != null && !summary.isBlank()) {
                sb.append("PREVIOUS ENCOUNTERS SUMMARY:\n").append(summary.trim()).append("\n\n");
            }

            List<MemoryEntry> recent = memoryData.getRecentEntries(40);
            if (!recent.isEmpty()) {
                sb.append("RECENT DIALOGUE HISTORY:\n");
                for (MemoryEntry entry : recent) {
                    sb.append(entry.role()).append(": ").append(entry.text()).append("\n");
                }
                sb.append("\n");
            }
        }

        sb.append("CURRENT PLAYER MESSAGE:\nplayer: ").append(currentMessage);
        return sb.toString();
    }

    public static String buildSummaryPrompt(String previousSummary, List<MemoryEntry> newEntries) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are maintaining an internal memory summary for the entity Null watching a player.\n");
        sb.append("Summarize the ongoing interaction in under 200 words. Focus on:\n");
        sb.append("- Player's key statements, fears, promises, actions, and attitude\n");
        sb.append("- Past paranormal events and their effects on the player\n");
        sb.append("- Null's disposition, threats, and relationship with this player\n\n");

        if (previousSummary != null && !previousSummary.isBlank()) {
            sb.append("PREVIOUS SUMMARY:\n").append(previousSummary.trim()).append("\n\n");
        }

        sb.append("NEW DIALOGUE ENTRIES:\n");
        for (MemoryEntry entry : newEntries) {
            sb.append(entry.role()).append(": ").append(entry.text()).append("\n");
        }

        sb.append("\nReturn ONLY the updated summary in English, concise and factual, maximum 200 words. No intro or outro.");
        return sb.toString();
    }

    public static int sampleReplyDelayMs(Random random) {
        return MIN_REPLY_DELAY_MS + random.nextInt(MAX_REPLY_DELAY_MS - MIN_REPLY_DELAY_MS + 1);
    }

    public static int sampleArtifactDelayTicks(NullArtifact.Type type, Random random) {
        if (type != null && type.isSubtle()) {
            return MIN_SUBTLE_ARTIFACT_DELAY_TICKS
                    + random.nextInt(MAX_SUBTLE_ARTIFACT_DELAY_TICKS - MIN_SUBTLE_ARTIFACT_DELAY_TICKS + 1);
        }
        return MIN_WORLD_ARTIFACT_DELAY_TICKS
                + random.nextInt(MAX_WORLD_ARTIFACT_DELAY_TICKS - MIN_WORLD_ARTIFACT_DELAY_TICKS + 1);
    }

    public static int computeRemainingTicks(long sentAtMs, long delayMs, long nowMs) {
        long elapsed = nowMs - sentAtMs;
        long remainingMs = delayMs - elapsed;
        if (remainingMs <= 0) {
            return 0;
        }
        return (int) ((remainingMs + 49) / 50);
    }
}
