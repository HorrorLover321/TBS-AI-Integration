package net.tbsai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.nbt.CompoundTag;
import net.tbsai.event.ChatTurnOrchestrator;
import net.tbsai.event.EventOutcome;
import net.tbsai.event.OrchestratorSettings;
import net.tbsai.event.PlayerWorldSnapshot;
import net.tbsai.event.TbsWorldAdapter;
import net.tbsai.llm.LlmClient;
import net.tbsai.llm.LlmResponse;
import net.tbsai.memory.TbsAiMemoryData;
import net.tbsai.tbs.NullContract;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * End-to-end orchestration tests hitting {@link ChatTurnOrchestrator}'s interface directly
 * through an in-memory {@link TbsWorldAdapter} (no Minecraft server or mocks required).
 */
public class ChatTurnOrchestratorTests {

    private static final class InMemoryWorldAdapter implements TbsWorldAdapter {
        final Map<UUID, TbsAiMemoryData> memories = new HashMap<>();
        final Set<UUID> activePlayers = new HashSet<>();
        final Set<String> nativeTriggers = new HashSet<>();
        final List<String> sentLines = new ArrayList<>();
        final List<Long> sentLineTicks = new ArrayList<>();
        final List<Long> caveSoundTicks = new ArrayList<>();
        final List<String> executedEvents = new ArrayList<>();
        final List<Long> executedEventTicks = new ArrayList<>();
        final Map<String, EventOutcome> eventOverrides = new HashMap<>();

        long gameTime = 1000L;
        long dayTime = 18000L; // night
        int reputationScore = 50;
        long tickCounter = 0L;

        @Override
        public TbsAiMemoryData getMemory(UUID playerId) {
            return memories.computeIfAbsent(playerId, id -> new TbsAiMemoryData());
        }

        @Override
        public boolean isPlayerActive(UUID playerId) {
            return activePlayers.contains(playerId);
        }

        @Override
        public long getCurrentGameTime(UUID playerId) {
            return gameTime;
        }

        @Override
        public PlayerWorldSnapshot captureWorldSnapshot(UUID playerId) {
            String tier = reputationScore < 25 ? "BAD" : (reputationScore >= 76 ? "GOOD" : "NORMAL");
            return new PlayerWorldSnapshot(
                    playerId, "Steve", gameTime, dayTime,
                    "minecraft:overworld", 15.5, 14, "minecraft:dark_forest",
                    reputationScore, tier
            );
        }

        @Override
        public boolean hasNativeChatResponse(UUID playerId, String rawText) {
            return nativeTriggers.contains(rawText);
        }

        @Override
        public void sendNullChatLine(UUID playerId, String text) {
            sentLines.add(text);
            sentLineTicks.add(tickCounter);
        }

        @Override
        public void playCaveSound(UUID playerId) {
            caveSoundTicks.add(tickCounter);
        }

        @Override
        public Integer applyReputationDelta(UUID playerId, int boundedDelta) {
            int oldScore = NullContract.clampReputationScore(reputationScore);
            int newScore = NullContract.clampReputationScore(oldScore + boundedDelta);
            reputationScore = newScore;
            return newScore - oldScore;
        }

        @Override
        public EventOutcome runCatalogEvent(UUID playerId, String normalizedEventId) {
            EventOutcome outcome = eventOverrides.getOrDefault(normalizedEventId, EventOutcome.EXECUTED);
            if (outcome == EventOutcome.EXECUTED) {
                executedEvents.add(normalizedEventId);
                executedEventTicks.add(tickCounter);
            }
            return outcome;
        }

        @Override
        public void executeOnServerThread(Runnable task) {
            task.run();
        }
    }

    private static final class StubLlmClient implements LlmClient {
        final Deque<CompletableFuture<LlmResponse>> generateQueue = new ArrayDeque<>();
        final Deque<CompletableFuture<String>> summarizeQueue = new ArrayDeque<>();
        final List<String> capturedUserPrompts = new ArrayList<>();
        int generateCalls = 0;
        int summarizeCalls = 0;

        @Override
        public CompletableFuture<LlmResponse> generate(String systemPrompt, String userPrompt) {
            generateCalls++;
            capturedUserPrompts.add(userPrompt);
            CompletableFuture<LlmResponse> next = generateQueue.pollFirst();
            return next != null ? next : CompletableFuture.completedFuture(LlmResponse.empty(200, 10));
        }

        @Override
        public CompletableFuture<String> summarize(String summaryPrompt) {
            summarizeCalls++;
            CompletableFuture<String> next = summarizeQueue.pollFirst();
            return next != null ? next : CompletableFuture.completedFuture("Compact summary.");
        }

        @Override
        public CompletableFuture<List<String>> scanModels() {
            return CompletableFuture.completedFuture(List.of());
        }

        @Override
        public CompletableFuture<LlmResponse> testConnection() {
            return CompletableFuture.completedFuture(LlmResponse.empty(200, 10));
        }
    }

    private static void advanceTicks(ChatTurnOrchestrator orchestrator, InMemoryWorldAdapter world, int ticks) {
        for (int i = 0; i < ticks; i++) {
            world.tickCounter++;
            world.gameTime++;
            orchestrator.onServerTick();
        }
    }

    @Test
    void testNativeTbsBypassRecordsDialogueButDoesNotAdvanceReputationMessageGate() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);
        world.nativeTriggers.add("hello");

        StubLlmClient llm = new StubLlmClient();
        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, OrchestratorSettings::defaults, () -> 1000L, new Random(1L)
        );

        // Slash commands and blanks are completely ignored
        orchestrator.onPlayerChat(playerId, "   ", 100L);
        orchestrator.onPlayerChat(playerId, "/tbsai memory", 100L);
        assertEquals(0, world.getMemory(playerId).getEntryCount());

        // Native TBS match: saved in dialogue history, does NOT increment messagesSinceRepChange, skips LLM
        orchestrator.onPlayerChat(playerId, "hello", 200L);
        assertEquals(1, world.getMemory(playerId).getEntryCount());
        assertEquals(0, world.getMemory(playerId).getMessagesSinceRepChange());
        assertEquals(0, llm.generateCalls);

        // Non-native message reaches LLM and advances messagesSinceRepChange
        orchestrator.onPlayerChat(playerId, "who is there?", 220L);
        assertEquals(2, world.getMemory(playerId).getEntryCount());
        assertEquals(1, world.getMemory(playerId).getMessagesSinceRepChange());
        assertEquals(1, llm.generateCalls);
    }

    @Test
    void testInFlightSerializationAndLatestPendingOverwrite() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);

        StubLlmClient llm = new StubLlmClient();
        CompletableFuture<LlmResponse> firstFuture = new CompletableFuture<>();
        CompletableFuture<LlmResponse> secondFuture = new CompletableFuture<>();
        llm.generateQueue.add(firstFuture);
        llm.generateQueue.add(secondFuture);

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, OrchestratorSettings::defaults, () -> 10_000L, new Random(2L)
        );

        orchestrator.onPlayerChat(playerId, "first message", 100L);
        orchestrator.onPlayerChat(playerId, "dropped middle message", 110L);
        orchestrator.onPlayerChat(playerId, "latest pending message", 120L);

        assertEquals(1, llm.generateCalls, "Only 1 in-flight LLM call per player allowed");

        firstFuture.complete(new LlmResponse(List.of("Reply 1"), null, 0, 200, 50, ""));
        assertEquals(2, llm.generateCalls, "Latest pending message must automatically drain");
        assertTrue(llm.capturedUserPrompts.get(1).contains("CURRENT PLAYER MESSAGE:\nplayer: latest pending message"));

        secondFuture.complete(new LlmResponse(List.of("Reply 2"), null, 0, 200, 50, ""));
        assertEquals(2, llm.generateCalls);
    }

    @Test
    void testDelayedDeliverySchedulingReputationAndTwoLineCap() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);

        OrchestratorSettings settings = new OrchestratorSettings(
                true, true, 50,
                true, 100, 4, 20,
                100, "", false
        );

        StubLlmClient llm = new StubLlmClient();
        CompletableFuture<LlmResponse> future = new CompletableFuture<>();
        llm.generateQueue.add(future);

        AtomicLong clock = new AtomicLong(10_000L);
        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, () -> settings, clock::get, new Random(7L)
        );

        orchestrator.onPlayerChat(playerId, "show yourself", world.gameTime);

        // Advance clock by 10 seconds so remaining reply delay becomes 0 ticks
        clock.addAndGet(10_000L);
        future.complete(new LlmResponse(
                List.of("Line one", "Line two", "Line three should never schedule"),
                "null_scare",
                -15,
                200,
                120,
                ""
        ));

        // Reputation clamped to -10 and applied immediately
        assertEquals(40, world.reputationScore);
        assertEquals(world.gameTime, world.getMemory(playerId).getLastRepChangeGameTime());

        // Tick 1 executes baseTicks=0 (Line 1)
        advanceTicks(orchestrator, world, 1);
        assertEquals(List.of("Line one"), world.sentLines);
        assertTrue(world.caveSoundTicks.isEmpty());
        assertTrue(world.executedEvents.isEmpty());

        // Tick 24 executes Line 2 AND cave sound aligned with last line
        advanceTicks(orchestrator, world, 23);
        assertEquals(List.of("Line one", "Line two"), world.sentLines);
        assertEquals(1, world.caveSoundTicks.size());
        assertEquals(24L, world.caveSoundTicks.get(0));
        assertTrue(world.executedEvents.isEmpty());

        // Tick 44 (20 ticks after last line) executes the event
        advanceTicks(orchestrator, world, 20);
        assertEquals(List.of("null_scare"), world.executedEvents);
        assertEquals(44L, world.executedEventTicks.get(0));
        assertEquals(List.of("Line one", "Line two"), world.sentLines, "Line cap must stay at 2");
    }

    @Test
    void testEventRateLimitsPersistAcrossLogoutAndNbtRoundTripAndCommandOutcomes() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);

        OrchestratorSettings settings = new OrchestratorSettings(
                true, true, 50,
                true, 100, 4, 2, // 4 min cooldown (4800 ticks), max 2 events / hour
                0, "", false
        );

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, StubLlmClient::new, () -> settings, () -> 1000L, new Random(3L)
        );

        // Unknown event ID
        assertEquals(EventOutcome.UNKNOWN_ID, orchestrator.tryExecuteEvent(playerId, 1000L, "not_in_catalog", false));

        // First event executes and records persisted rate-limit state
        assertEquals(EventOutcome.EXECUTED, orchestrator.tryExecuteEvent(playerId, 1000L, "null_scare", false));

        // Simulate logout + NBT reload into a fresh orchestrator: cooldown must SURVIVE relog!
        orchestrator.onPlayerLoggedOut(playerId);
        CompoundTag savedTag = world.getMemory(playerId).save(new CompoundTag(), null);
        world.memories.put(playerId, TbsAiMemoryData.load(savedTag, null));

        assertEquals(EventOutcome.RATE_LIMITED, orchestrator.tryExecuteEvent(playerId, 1000L + 4799L, "behind_you", false),
                "Persisted cooldown must survive logout/relog");

        // After 4800 ticks cooldown expires -> 2nd event succeeds
        assertEquals(EventOutcome.EXECUTED, orchestrator.tryExecuteEvent(playerId, 1000L + 4800L, "behind_you", false));

        // After another 4800 ticks, cooldown is clear but rolling 1-hour limit (2) still blocks
        assertEquals(EventOutcome.RATE_LIMITED, orchestrator.tryExecuteEvent(playerId, 1000L + 9600L, "cave", false));

        // After 72001 ticks from first event, rolling window evicts the first timestamp -> allowed again
        assertEquals(EventOutcome.EXECUTED, orchestrator.tryExecuteEvent(playerId, 1000L + 72001L, "cave", false));

        // Command-forced execution bypasses cooldown and returns granular world outcomes
        world.eventOverrides.put("bsod", EventOutcome.CANNOT_EXECUTE);
        assertEquals(EventOutcome.CANNOT_EXECUTE, orchestrator.tryExecuteEvent(playerId, 1000L + 72002L, "bsod", true));
        world.eventOverrides.put("eyes", EventOutcome.NOT_REGISTERED);
        assertEquals(EventOutcome.NOT_REGISTERED, orchestrator.tryExecuteEvent(playerId, 1000L + 72002L, "eyes", true));
    }

    @Test
    void testSummaryGuardsConcurrentCallsAndNeverUnderflowsNegativeOnMinSummaryEvery() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);

        // Minimum valid summaryEvery = 5 (previously caused 5 - 10 = -5 underflow on failure!)
        OrchestratorSettings settings = new OrchestratorSettings(
                true, true, 5,
                false, 0, 4, 20,
                0, "", false
        );

        StubLlmClient llm = new StubLlmClient();
        CompletableFuture<String> summaryInFlight = new CompletableFuture<>();
        llm.summarizeQueue.add(summaryInFlight);

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, () -> settings, () -> 10_000L, new Random(5L)
        );

        // Pre-fill 4 entries so the next player+null turn crosses summaryEvery=5
        TbsAiMemoryData memory = world.getMemory(playerId);
        for (int i = 0; i < 4; i++) {
            memory.addEntry("player", "m" + i, 100L + i);
        }

        llm.generateQueue.add(CompletableFuture.completedFuture(new LlmResponse(List.of("Null 1"), null, 0, 200, 10, "")));
        orchestrator.onPlayerChat(playerId, "trigger 1", 200L);
        assertEquals(1, llm.summarizeCalls, "Summary must start once threshold reached");

        // Second turn while summary is STILL in-flight must NOT launch a duplicate concurrent summary
        llm.generateQueue.add(CompletableFuture.completedFuture(new LlmResponse(List.of("Null 2"), null, 0, 200, 10, "")));
        orchestrator.onPlayerChat(playerId, "trigger 2", 220L);
        assertEquals(1, llm.summarizeCalls, "Concurrent summary call for same player must be blocked");

        // Complete summary with failure -> entriesSinceLastSummary must clamp to >= 0 (never -5!)
        summaryInFlight.completeExceptionally(new RuntimeException("HTTP 500"));
        assertTrue(memory.getEntriesSinceLastSummary() >= 0,
                "Summary failure backoff must never go negative: " + memory.getEntriesSinceLastSummary());
        assertEquals(0, memory.getEntriesSinceLastSummary());
    }

    @Test
    void testBuildUserPromptAssemblesExactWorldStateJsonAndLogoutCancelsTasks() {
        UUID playerId = UUID.randomUUID();
        TbsAiMemoryData memory = new TbsAiMemoryData();
        memory.setSummary("Player fears caves.");
        memory.addRecentEvent("cave");
        memory.addRecentEvent("eyes");
        memory.addRecentEvent("null_scare");
        memory.addRecentEvent("behind_you");
        memory.addEntry("player", "hello?", 500L);

        PlayerWorldSnapshot nightSnap = new PlayerWorldSnapshot(
                playerId, "Alex", 1000L, 24000L * 3 + 18000L,
                "minecraft:overworld", 12.34, 15, "minecraft:plains", 20, "BAD"
        );
        String prompt = ChatTurnOrchestrator.buildUserPrompt(nightSnap, "stop following me", memory);

        assertTrue(prompt.contains("PREVIOUS ENCOUNTERS SUMMARY:\nPlayer fears caves."));
        assertTrue(prompt.contains("CURRENT PLAYER MESSAGE:\nplayer: stop following me"));

        // Extract JSON line right after CURRENT WORLD STATE:
        String jsonLine = prompt.split("\n")[1];
        JsonObject ws = JsonParser.parseString(jsonLine).getAsJsonObject();
        assertEquals("Alex", ws.get("player").getAsString());
        assertEquals("BAD", ws.get("reputation").getAsString());
        assertEquals(20, ws.get("reputation_score").getAsInt());
        assertTrue(ws.get("can_change_reputation").getAsBoolean());
        assertEquals(3L, ws.get("day").getAsLong());
        assertEquals("night", ws.get("time").getAsString());
        assertEquals(12.3, ws.get("health").getAsDouble(), 1e-6);
        assertEquals(3, ws.getAsJsonArray("recent_events").size(), "At most last 3 recent events included");
        assertEquals("eyes", ws.getAsJsonArray("recent_events").get(0).getAsString());

        // Logout cancels queued tasks
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);
        StubLlmClient llm = new StubLlmClient();
        llm.generateQueue.add(CompletableFuture.completedFuture(new LlmResponse(List.of("Late line"), null, 0, 200, 10, "")));

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, OrchestratorSettings::defaults, () -> 1000L, new Random(1L)
        );
        orchestrator.onPlayerChat(playerId, "hi", 100L);
        world.activePlayers.remove(playerId);
        orchestrator.onPlayerLoggedOut(playerId);
        advanceTicks(orchestrator, world, 200);
        assertTrue(world.sentLines.isEmpty(), "Logged-out player must receive no scheduled lines");
    }

    @Test
    void testMemoryDisabledSkipsHistoryStorageAndPromptContext() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);
        TbsAiMemoryData memory = world.getMemory(playerId);
        memory.setSummary("Pre-existing summary.");

        OrchestratorSettings disabledMemory = new OrchestratorSettings(
                true, false, 5,
                false, 0, 4, 20,
                0, "", false
        );

        StubLlmClient llm = new StubLlmClient();
        llm.generateQueue.add(CompletableFuture.completedFuture(new LlmResponse(List.of("Reply 1"), null, 0, 200, 10, "")));
        llm.generateQueue.add(CompletableFuture.completedFuture(new LlmResponse(List.of("Reply 2"), null, 0, 200, 10, "")));

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, () -> disabledMemory, () -> 1000L, new Random(1L)
        );

        orchestrator.onPlayerChat(playerId, "first hello", 100L);
        orchestrator.onPlayerChat(playerId, "second hello", 120L);

        assertEquals(0, memory.getEntryCount(), "memoryEnabled=false must not record dialogue entries");
        assertEquals(0, llm.summarizeCalls, "memoryEnabled=false must not trigger summary");
        assertFalse(llm.capturedUserPrompts.get(1).contains("RECENT DIALOGUE HISTORY:"));
        assertFalse(llm.capturedUserPrompts.get(1).contains("PREVIOUS ENCOUNTERS SUMMARY:"));
    }

    @Test
    void testNoDuplicateCurrentMessageAndChronologicalInFlightOrdering() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);

        StubLlmClient llm = new StubLlmClient();
        CompletableFuture<LlmResponse> fA = new CompletableFuture<>();
        CompletableFuture<LlmResponse> fC = new CompletableFuture<>();
        llm.generateQueue.add(fA);
        llm.generateQueue.add(fC);

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, OrchestratorSettings::defaults, () -> 10_000L, new Random(4L)
        );

        orchestrator.onPlayerChat(playerId, "msg A", 100L);
        String promptA = llm.capturedUserPrompts.get(0);
        int occurrencesA = promptA.split("msg A", -1).length - 1;
        assertEquals(1, occurrencesA, "Current message must not be duplicated in history and current message");

        orchestrator.onPlayerChat(playerId, "msg B", 110L);
        orchestrator.onPlayerChat(playerId, "msg C", 120L);

        fA.complete(new LlmResponse(List.of("Reply A"), null, 0, 200, 20, ""));
        String promptC = llm.capturedUserPrompts.get(1);
        int occurrencesC = promptC.split("msg C", -1).length - 1;
        assertEquals(1, occurrencesC, "Pending message C must appear once in prompt C");
        assertTrue(promptC.contains("player: msg A\nnull: Reply A\nplayer: msg B"),
                "History before msg C must preserve chronological order: " + promptC);

        fC.complete(new LlmResponse(List.of("Reply C"), null, 0, 200, 20, ""));

        List<String> chronological = world.getMemory(playerId).getRecentEntries(10).stream()
                .map(e -> e.role() + ":" + e.text())
                .toList();
        assertEquals(
                List.of("player:msg A", "null:Reply A", "player:msg B", "player:msg C", "null:Reply C"),
                chronological
        );
    }

    @Test
    void testAsyncSummaryPreservesEntriesAddedWhileInFlightAndBackwardGameTimeUnblocksGates() {
        UUID playerId = UUID.randomUUID();
        InMemoryWorldAdapter world = new InMemoryWorldAdapter();
        world.activePlayers.add(playerId);

        OrchestratorSettings settings = new OrchestratorSettings(
                true, true, 5,
                true, 100, 4, 1,
                0, "", false
        );

        StubLlmClient llm = new StubLlmClient();
        CompletableFuture<String> summaryInFlight = new CompletableFuture<>();
        llm.summarizeQueue.add(summaryInFlight);

        ChatTurnOrchestrator orchestrator = new ChatTurnOrchestrator(
                world, () -> llm, () -> settings, () -> 10_000L, new Random(9L)
        );

        TbsAiMemoryData memory = world.getMemory(playerId);
        for (int i = 0; i < 4; i++) {
            memory.addEntry("player", "seed " + i, 100L + i);
        }
        llm.generateQueue.add(CompletableFuture.completedFuture(new LlmResponse(List.of("Null 1"), null, 0, 200, 10, "")));
        orchestrator.onPlayerChat(playerId, "trigger summary", 200L);
        assertEquals(6, memory.getEntriesSinceLastSummary());
        assertEquals(1, llm.summarizeCalls);

        // Add 4 more entries while summary is still in flight (total 10)
        for (int i = 0; i < 4; i++) {
            memory.addEntry("player", "during summary " + i, 300L + i);
        }
        assertEquals(10, memory.getEntriesSinceLastSummary());

        summaryInFlight.complete("Updated summary.");
        assertEquals(4, memory.getEntriesSinceLastSummary(),
                "Entries added while async summary was in flight must not be lost");

        // Backward gameTime jump (50000 -> 1000) must not trap reputation or event rate limits
        memory.markReputationChanged(50_000L);
        for (int i = 0; i < NullContract.REPUTATION_MIN_MESSAGES; i++) {
            memory.incrementMessagesSinceRepChange();
        }
        assertTrue(ChatTurnOrchestrator.canChangeReputation(memory, 1000L));

        memory.recordEventExecution("null_scare", 50_000L, true);
        assertTrue(ChatTurnOrchestrator.canTriggerEvent(memory, 1000L, settings));
    }
}
