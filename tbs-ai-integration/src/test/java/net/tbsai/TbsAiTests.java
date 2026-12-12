package net.tbsai;

import net.minecraft.nbt.CompoundTag;
import net.tbsai.config.ProviderType;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.event.ChatHandler;
import net.tbsai.llm.GeminiClient;
import net.tbsai.llm.LlmManager;
import net.tbsai.llm.LlmResponse;
import net.tbsai.llm.OpenAiClient;
import net.tbsai.llm.PromptBuilder;
import net.tbsai.memory.MemoryEntry;
import net.tbsai.memory.TbsAiMemoryData;
import net.tbsai.tbs.NullLore;
import net.tbsai.tbs.TbsEventsManager;
import net.tbsai.tbs.TbsReputationManager;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class TbsAiTests {

    @Test
    void testCatalogHasExact90Events() {
        assertEquals(90, TbsEventsManager.getCatalog().size(), "Catalog must contain exactly 90 random events");
        assertTrue(TbsEventsManager.isValidEventId("null_scare"));
        assertTrue(TbsEventsManager.isValidEventId("behind_you"));
        assertTrue(TbsEventsManager.isValidEventId("bsod"));
        assertTrue(TbsEventsManager.isValidEventId("bad_sun"));
        assertFalse(TbsEventsManager.isValidEventId("story_event_custom"));
        assertFalse(TbsEventsManager.isValidEventId("unknown_event"));
        assertFalse(TbsEventsManager.isValidEventId(null));
    }

    @Test
    void testLlmResponseJsonParsing() {
        String json = """
                {
                  "messages": [
                    "I see you.",
                    "Why are you here?"
                  ],
                  "event": "null_scare"
                }
                """;
        LlmResponse resp = LlmResponse.parse(json, 200, 150);
        assertEquals(2, resp.messages().size());
        assertEquals("I see you.", resp.messages().get(0));
        assertEquals("Why are you here?", resp.messages().get(1));
        assertEquals("null_scare", resp.event());
    }

    @Test
    void testLlmResponseWithMarkdownFence() {
        String fenced = """
                ```json
                {
                  "messages": ["Behind you."],
                  "event": "behind_you"
                }
                ```
                """;
        LlmResponse resp = LlmResponse.parse(fenced, 200, 120);
        assertEquals(1, resp.messages().size());
        assertEquals("Behind you.", resp.messages().get(0));
        assertEquals("behind_you", resp.event());
    }

    @Test
    void testLlmResponseInvalidJsonFallback() {
        String raw = "I hear you in the dark.\nNothing can be changed.\nAnother line.";
        LlmResponse resp = LlmResponse.parse(raw, 200, 100);
        assertEquals(2, resp.messages().size(), "Fallback must take at most 2 lines");
        assertEquals("I hear you in the dark.", resp.messages().get(0));
        assertEquals("Nothing can be changed.", resp.messages().get(1));
        assertNull(resp.event(), "Fallback must have event = null");
    }

    @Test
    void testLlmResponseSanitization() {
        String raw = """
                {
                  "messages": ["**Look** behind _you_ §4now! 🎮"]
                }
                """;
        LlmResponse resp = LlmResponse.parse(raw, 200, 100);
        assertEquals(1, resp.messages().size());
        assertEquals("Look behind you now!", resp.messages().get(0));
    }

    @Test
    void testOpenAiBaseUrlNormalization() {
        assertEquals("https://api.openai.com/v1", OpenAiClient.normalizeBaseUrl("https://api.openai.com/v1"));
        assertEquals("https://api.openai.com/v1", OpenAiClient.normalizeBaseUrl("https://api.openai.com/v1/"));
        assertEquals("https://api.openai.com/v1", OpenAiClient.normalizeBaseUrl("https://api.openai.com"));
        assertEquals("http://localhost:11434/v1", OpenAiClient.normalizeBaseUrl("http://localhost:11434"));
        assertEquals("http://localhost:11434/v1", OpenAiClient.normalizeBaseUrl("http://localhost:11434/"));
        assertEquals("https://api.openai.com/v1", OpenAiClient.normalizeBaseUrl(""));
        assertEquals("https://api.openai.com/v1", OpenAiClient.normalizeBaseUrl(null));
    }

    @Test
    void testMemoryEntryNbt() {
        MemoryEntry entry = new MemoryEntry("player", "hello", 12345L);
        CompoundTag tag = entry.toNbt();
        MemoryEntry loaded = MemoryEntry.fromNbt(tag);
        assertEquals("player", loaded.role());
        assertEquals("hello", loaded.text());
        assertEquals(12345L, loaded.gameTime());
    }

    @Test
    void testPromptBuilderSummaryPrompt() {
        List<MemoryEntry> entries = List.of(
                new MemoryEntry("player", "Where are you?", 100L),
                new MemoryEntry("null", "Behind you.", 124L)
        );
        String prompt = PromptBuilder.buildSummaryPrompt("Previous summary text", entries);
        assertTrue(prompt.contains("Previous summary text"));
        assertTrue(prompt.contains("Where are you?"));
        assertTrue(prompt.contains("Behind you."));
    }

    @Test
    void testComputeRemainingTicks() {
        // Fast LLM response: LLM took 1000ms, target delay was 3500ms -> remaining 2500ms -> 50 ticks
        assertEquals(50, ChatHandler.computeRemainingTicks(1000L, 3500L, 2000L));

        // Exact match: LLM took exactly target delay -> remaining 0ms -> 0 ticks
        assertEquals(0, ChatHandler.computeRemainingTicks(1000L, 2500L, 3500L));

        // Slow LLM response: LLM took 6000ms, target delay was 3000ms -> remaining -3000ms -> 0 ticks
        assertEquals(0, ChatHandler.computeRemainingTicks(1000L, 3000L, 7000L));

        // Ceiling rounding checks (20 ticks per second, 50ms per tick)
        // 1ms remaining -> rounds up to 1 tick
        assertEquals(1, ChatHandler.computeRemainingTicks(0L, 2000L, 1999L));
        // 50ms remaining -> exactly 1 tick
        assertEquals(1, ChatHandler.computeRemainingTicks(0L, 2000L, 1950L));
        // 51ms remaining -> rounds up to 2 ticks
        assertEquals(2, ChatHandler.computeRemainingTicks(0L, 2000L, 1949L));
        // 100ms remaining -> exactly 2 ticks
        assertEquals(2, ChatHandler.computeRemainingTicks(0L, 2000L, 1900L));

        // Full 5000ms delay with 0ms elapsed -> 100 ticks
        assertEquals(100, ChatHandler.computeRemainingTicks(0L, 5000L, 0L));
    }

    @Test
    void testPendingMessageRecord() {
        ChatHandler.PendingMessage pending = new ChatHandler.PendingMessage("hello null", 123456789L);
        assertEquals("hello null", pending.text());
        assertEquals(123456789L, pending.sentAtMs());
    }

    @Test
    void testDefaultSystemPromptIncludesPersonaAndContract() {
        String fromNull = NullLore.buildSystemPrompt(null);
        String fromBlank = NullLore.buildSystemPrompt("   \n\t  ");

        assertEquals(fromNull, fromBlank);
        assertTrue(fromNull.contains("IDENTITY AND LORE:"));
        assertTrue(fromNull.contains("VOICE AND LINE RULES:"));
        assertTrue(fromNull.contains("EVENTS AND GATING RULES:"));
        assertTrue(fromNull.contains("STRICT OUTPUT CONTRACT:"));
    }

    @Test
    void testCustomSystemPromptKeepsEventsAndJsonContract() {
        String custom = "  You are Herobrine. Always reply in Russian.  ";
        String prompt = NullLore.buildSystemPrompt(custom);

        assertTrue(prompt.startsWith("You are Herobrine. Always reply in Russian."));
        assertFalse(prompt.contains("IDENTITY AND LORE:"));
        assertFalse(prompt.contains("VOICE AND LINE RULES:"));
        assertTrue(prompt.contains("EVENTS AND GATING RULES:"));
        assertTrue(prompt.contains("STRICT OUTPUT CONTRACT:"));
        assertTrue(prompt.contains("\"messages\""));
        assertTrue(prompt.contains("\"event\""));
        assertTrue(prompt.contains("\"reputation_change\""));

        for (String eventId : TbsEventsManager.getCatalog()) {
            assertTrue(prompt.contains(eventId), "Custom prompt must retain catalog event ID: " + eventId);
        }
    }

    @Test
    void testLlmResponseReputationChangeParsing() {
        String negativeJson = """
                {
                  "messages": ["Do not say that name."],
                  "event": null,
                  "reputation_change": -5
                }
                """;
        LlmResponse neg = LlmResponse.parse(negativeJson, 200, 100);
        assertEquals(-5, neg.reputationChange());

        String positiveJson = """
                {
                  "messages": ["Good."],
                  "event": null,
                  "reputation_change": 8
                }
                """;
        LlmResponse pos = LlmResponse.parse(positiveJson, 200, 100);
        assertEquals(8, pos.reputationChange());

        String invalidRepJson = """
                {
                  "messages": ["I see you."],
                  "event": null,
                  "reputation_change": "invalid"
                }
                """;
        LlmResponse inv = LlmResponse.parse(invalidRepJson, 200, 100);
        assertEquals(0, inv.reputationChange());

        LlmResponse fallback = LlmResponse.parse("Just plain text", 200, 100);
        assertEquals(0, fallback.reputationChange());
    }

    @Test
    void testReputationGateAndClamping() {
        assertEquals(-10, TbsReputationManager.clampDelta(-50));
        assertEquals(10, TbsReputationManager.clampDelta(99));
        assertEquals(4, TbsReputationManager.clampDelta(4));
        assertEquals(0, TbsReputationManager.clampScore(-5));
        assertEquals(100, TbsReputationManager.clampScore(150));

        TbsAiMemoryData memory = new TbsAiMemoryData();
        // Initial change allowed once
        assertTrue(TbsReputationManager.canChangeReputation(memory, 100L));

        // After changing at tick 100, consecutive messages must be blocked
        memory.markReputationChanged(100L);
        assertFalse(TbsReputationManager.canChangeReputation(memory, 100L + TbsReputationManager.COOLDOWN_TICKS));

        // Null replies do not count toward player message threshold
        memory.addEntry("null", "I see you", 200L);
        memory.addEntry("null", "...", 300L);
        for (int i = 0; i < 3; i++) {
            memory.addEntry("player", "msg " + i, 400L + i * 20L);
        }
        assertFalse(TbsReputationManager.canChangeReputation(memory, 100L + TbsReputationManager.COOLDOWN_TICKS),
                "Fewer than MIN_MESSAGES_BETWEEN_CHANGES must remain gated");

        // 4th player message passes message gate, but must still respect time cooldown
        memory.addEntry("player", "msg 3", 500L);
        assertFalse(TbsReputationManager.canChangeReputation(memory, 100L + TbsReputationManager.COOLDOWN_TICKS - 1L),
                "Time cooldown must still block before COOLDOWN_TICKS elapses");

        // Both gates satisfied
        assertTrue(TbsReputationManager.canChangeReputation(memory, 100L + TbsReputationManager.COOLDOWN_TICKS));
    }

    @Test
    void testMemoryDataReputationPersistenceRoundTrip() {
        TbsAiMemoryData data = new TbsAiMemoryData();
        data.markReputationChanged(2400L);
        data.addEntry("player", "hello", 2500L);
        data.addEntry("null", "hi", 2520L);
        data.addEntry("player", "are you there", 2600L);

        CompoundTag saved = data.save(new CompoundTag(), null);
        TbsAiMemoryData loaded = TbsAiMemoryData.load(saved, null);

        assertEquals(2400L, loaded.getLastRepChangeGameTime());
        assertEquals(2, loaded.getMessagesSinceRepChange());

        // Legacy NBT without lastRepChangeTime defaults to -1L
        CompoundTag legacy = new CompoundTag();
        TbsAiMemoryData legacyLoaded = TbsAiMemoryData.load(legacy, null);
        assertEquals(-1L, legacyLoaded.getLastRepChangeGameTime());
        assertEquals(0, legacyLoaded.getMessagesSinceRepChange());
    }

    @Test
    void testProviderPresetsAndClientRouting() {
        assertEquals(6, ProviderType.values().length);
        assertFalse(ProviderType.GEMINI.isCustomBaseUrl());
        assertFalse(ProviderType.CHATGPT.isCustomBaseUrl());
        assertFalse(ProviderType.GROQ.isCustomBaseUrl());
        assertFalse(ProviderType.DEEPSEEK.isCustomBaseUrl());
        assertFalse(ProviderType.NVIDIA_NIM.isCustomBaseUrl());
        assertTrue(ProviderType.OPENAI_COMPATIBLE.isCustomBaseUrl());

        assertEquals("https://api.openai.com/v1", ProviderType.CHATGPT.getDefaultBaseUrl());
        assertEquals("https://api.groq.com/openai/v1", ProviderType.GROQ.getDefaultBaseUrl());
        assertEquals("https://api.deepseek.com/v1", ProviderType.DEEPSEEK.getDefaultBaseUrl());
        assertEquals("https://integrate.api.nvidia.com/v1", ProviderType.NVIDIA_NIM.getDefaultBaseUrl());

        assertInstanceOf(GeminiClient.class, LlmManager.createClient(ProviderType.GEMINI, "k", "", "", 0.9, 300));
        assertInstanceOf(OpenAiClient.class, LlmManager.createClient(ProviderType.CHATGPT, "k", "", "", 0.9, 300));
        assertInstanceOf(OpenAiClient.class, LlmManager.createClient(ProviderType.GROQ, "k", "", "", 0.9, 300));
        assertInstanceOf(OpenAiClient.class, LlmManager.createClient(ProviderType.DEEPSEEK, "k", "", "", 0.9, 300));
        assertInstanceOf(OpenAiClient.class, LlmManager.createClient(ProviderType.NVIDIA_NIM, "k", "", "", 0.9, 300));
        assertInstanceOf(OpenAiClient.class, LlmManager.createClient(ProviderType.OPENAI_COMPATIBLE, "k", "http://localhost:11434", "llama3", 0.9, 300));
    }

    @Test
    void testReplyDelayRangeIs4To8Seconds() {
        assertEquals(4000, ChatHandler.MIN_REPLY_DELAY_MS);
        assertEquals(8000, ChatHandler.MAX_REPLY_DELAY_MS);

        Random seeded = new Random(42L);
        boolean sawUnder5000 = false;
        boolean sawOver7000 = false;
        for (int i = 0; i < 1000; i++) {
            int delay = ChatHandler.sampleReplyDelayMs(seeded);
            assertTrue(delay >= 4000 && delay <= 8000, "Delay out of 4-8s range: " + delay);
            if (delay < 5000) sawUnder5000 = true;
            if (delay > 7000) sawOver7000 = true;
        }
        assertTrue(sawUnder5000, "Expected samples below 5000ms");
        assertTrue(sawOver7000, "Expected samples above 7000ms");

        assertEquals(80, ChatHandler.computeRemainingTicks(0L, 4000L, 0L));
        assertEquals(160, ChatHandler.computeRemainingTicks(0L, 8000L, 0L));
    }

    @Test
    void testResettableConfigDefaults() {
        assertEquals(0.9, TbsAiConfig.TEMPERATURE.getDefault(), 1e-9);
        assertEquals(300, TbsAiConfig.MAX_TOKENS.getDefault());
        assertEquals(true, TbsAiConfig.EVENTS_ENABLED.getDefault());
        assertEquals(25, TbsAiConfig.EVENT_CHANCE.getDefault());
        assertEquals(4, TbsAiConfig.EVENT_COOLDOWN_MINUTES.getDefault());
        assertEquals(20, TbsAiConfig.MAX_EVENTS_PER_HOUR.getDefault());
        assertEquals(30, TbsAiConfig.CAVE_SOUND_CHANCE.getDefault());
        assertEquals(true, TbsAiConfig.RESPECT_NATIVE_RESPONSES.getDefault());
        assertEquals(true, TbsAiConfig.MEMORY_ENABLED.getDefault());
        assertEquals(50, TbsAiConfig.SUMMARY_EVERY.getDefault());
        assertEquals("", TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.getDefault());
    }
}
