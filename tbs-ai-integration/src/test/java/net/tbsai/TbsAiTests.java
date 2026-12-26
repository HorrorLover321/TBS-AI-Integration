package net.tbsai;

import net.minecraft.nbt.CompoundTag;
import net.tbsai.config.ProviderType;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.event.ChatTurnOrchestrator;
import net.tbsai.llm.GeminiDialect;
import net.tbsai.llm.HttpLlmClient;
import net.tbsai.llm.LlmClient;
import net.tbsai.llm.LlmManager;
import net.tbsai.llm.LlmResponse;
import net.tbsai.llm.NullArtifact;
import net.tbsai.llm.OpenAiDialect;
import net.tbsai.memory.MemoryEntry;
import net.tbsai.memory.TbsAiMemoryData;
import net.tbsai.tbs.NullContract;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

public class TbsAiTests {

    @Test
    void testCatalogHasExact90Events() {
        assertEquals(90, NullContract.getEventCatalog().size(), "Catalog must contain exactly 90 random events");
        assertEquals(18, NullContract.getDestructiveEvents().size(), "Destructive subset must contain exactly 18 events");
        assertTrue(NullContract.getEventCatalog().containsAll(NullContract.getDestructiveEvents()),
                "Every destructive event must exist in the 90-ID catalog");

        assertTrue(NullContract.isValidEventId("null_scare"));
        assertTrue(NullContract.isValidEventId("behind_you"));
        assertTrue(NullContract.isValidEventId("bsod"));
        assertTrue(NullContract.isValidEventId("bad_sun"));
        assertTrue(NullContract.isDestructiveEvent("explode_base"));
        assertFalse(NullContract.isDestructiveEvent("null_scare"));
        assertFalse(NullContract.isValidEventId("story_event_custom"));
        assertFalse(NullContract.isValidEventId("unknown_event"));
        assertFalse(NullContract.isValidEventId(null));
    }

    @Test
    void testLlmResponseJsonParsing() {
        String json = """
                {
                  "messages": [
                    "I see you.",
                    "Why are you here?",
                    "Third line must be dropped."
                  ],
                  "event": "null_scare"
                }
                """;
        LlmResponse resp = NullContract.parseResponse(json, 200, 150);
        assertEquals(2, resp.messages().size());
        assertEquals("I see you.", resp.messages().get(0));
        assertEquals("Why are you here?", resp.messages().get(1));
        assertEquals("null_scare", resp.event());
        assertNull(resp.artifact());
    }

    @Test
    void testLlmResponseArtifactParsingForAllFiveTypes() {
        // 1. Sign
        LlmResponse signResp = LlmResponse.parse("""
                {
                  "messages": ["Look behind you."],
                  "event": null,
                  "reputation_change": 0,
                  "artifact": {
                    "type": "sign",
                    "lines": ["TURN AROUND", "NOT ALONE", "LINE 3", "LINE 4", "LINE 5 DROPPED"]
                  }
                }
                """, 200, 90);
        assertNotNull(signResp.artifact());
        assertEquals(NullArtifact.Type.SIGN, signResp.artifact().type());
        assertEquals(List.of("TURN AROUND", "NOT ALONE", "LINE 3", "LINE 4"), signResp.artifact().lines());

        // 2. Book (encrypted)
        LlmResponse bookResp = LlmResponse.parse("""
                {
                  "messages": ["Read it."],
                  "event": null,
                  "artifact": {
                    "type": "book",
                    "title": "err.log",
                    "author": "xXram2dieXx",
                    "pages": ["You came back to the cave.", "Nothing can be changed."],
                    "encrypted": true
                  }
                }
                """, 200, 95);
        assertNotNull(bookResp.artifact());
        assertEquals(NullArtifact.Type.BOOK, bookResp.artifact().type());
        assertEquals("err.log", bookResp.artifact().title());
        assertEquals("xXram2dieXx", bookResp.artifact().author());
        assertTrue(bookResp.artifact().encrypted());
        assertEquals(2, bookResp.artifact().lines().size());

        // 3. Actionbar
        LlmResponse barResp = LlmResponse.parse("""
                {
                  "messages": ["Quiet."],
                  "artifact": {
                    "type": "actionbar",
                    "text": "  It hears you breathing.  "
                  }
                }
                """, 200, 80);
        assertNotNull(barResp.artifact());
        assertEquals(NullArtifact.Type.ACTIONBAR, barResp.artifact().type());
        assertEquals("It hears you breathing.", barResp.artifact().text());

        // 4. Fake advancement with player/null subject and challenge frame
        LlmResponse advNull = LlmResponse.parse("""
                {
                  "messages": ["Too late."],
                  "artifact": {
                    "type": "fake_advancement",
                    "subject": "null",
                    "title": "Found You",
                    "description": "The end is null.",
                    "frame": "challenge"
                  }
                }
                """, 200, 80);
        assertNotNull(advNull.artifact());
        assertEquals(NullArtifact.Type.FAKE_ADVANCEMENT, advNull.artifact().type());
        assertEquals("null", advNull.artifact().subject());
        assertEquals("Found You", advNull.artifact().title());
        assertEquals("The end is null.", advNull.artifact().text());
        assertEquals("challenge", advNull.artifact().frame());

        LlmResponse advDefault = LlmResponse.parse("""
                {
                  "messages": ["Here."],
                  "artifact": {
                    "type": "fake_advancement",
                    "title": "No Way Out"
                  }
                }
                """, 200, 80);
        assertNotNull(advDefault.artifact());
        assertEquals("player", advDefault.artifact().subject());
        assertEquals("task", advDefault.artifact().frame());
        assertFalse(advDefault.artifact().text().isBlank());

        // 5. System popup with HTML/control-char sanitization
        LlmResponse popupResp = LlmResponse.parse("""
                {
                  "messages": ["Do not sleep."],
                  "artifact": {
                    "type": "system_popup",
                    "title": "LWJGL Alert",
                    "text": "<html>You cannot sleep here\\nnow.</html>"
                  }
                }
                """, 200, 80);
        assertNotNull(popupResp.artifact());
        assertEquals(NullArtifact.Type.SYSTEM_POPUP, popupResp.artifact().type());
        assertEquals("LWJGL Alert", popupResp.artifact().title());
        assertFalse(popupResp.artifact().text().contains("<"));
        assertFalse(popupResp.artifact().text().contains(">"));
        assertFalse(popupResp.artifact().text().contains("\n"));

        // Unknown / empty artifacts become null without breaking messages
        LlmResponse unknownArt = LlmResponse.parse("""
                {"messages": ["Still watching."], "artifact": {"type": "meteor_strike", "text": "boom"}}
                """, 200, 50);
        assertEquals(List.of("Still watching."), unknownArt.messages());
        assertNull(unknownArt.artifact());

        LlmResponse emptySign = LlmResponse.parse("""
                {"messages": ["Still watching."], "artifact": {"type": "sign", "lines": []}}
                """, 200, 50);
        assertNull(emptySign.artifact());
    }

    @Test
    void testEncryptBookPagesCoversAllThreeCipherModesDeterministically() {
        List<String> plain = List.of("The end is null. Can you see me?");

        List<String> hex = NullContract.encryptBookPages(plain, 0L);
        List<String> bin = NullContract.encryptBookPages(plain, 1L);
        List<String> caesar = NullContract.encryptBookPages(plain, 2L);

        assertEquals(1, hex.size());
        assertTrue(hex.get(0).startsWith("[0.1]\n"), "Mode 0 should emit hex dump with [0.1] header");
        assertNotEquals(plain.get(0), hex.get(0));

        assertEquals(1, bin.size());
        assertTrue(bin.get(0).matches("[01 \\n]+"), "Mode 1 should emit 8-bit binary chunks: " + bin.get(0));

        assertEquals(1, caesar.size());
        assertNotEquals(plain.get(0), caesar.get(0));
        assertEquals(caesar, NullContract.encryptBookPages(plain, 2L), "Cipher must be deterministic for same seed");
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

        String singleLineFenced = "```json {\"messages\":[\"I see you\"],\"event\":\"null_scare\",\"reputation_change\":-2}```";
        LlmResponse singleLine = LlmResponse.parse(singleLineFenced, 200, 80);
        assertEquals(List.of("I see you"), singleLine.messages());
        assertEquals("null_scare", singleLine.event());
        assertEquals(-2, singleLine.reputationChange());

        String truncatedJson = "{\n  \"messages\": [";
        LlmResponse truncated = LlmResponse.parse(truncatedJson, 200, 90);
        assertTrue(truncated.messages().isEmpty(), "Truncated JSON must never leak fragments into chat");
        assertNull(truncated.event());
        assertNull(truncated.artifact());
    }

    @Test
    void testLlmResponseInvalidJsonFallback() {
        String raw = "I hear you in the dark.\nNothing can be changed.\nAnother line.";
        LlmResponse resp = LlmResponse.parse(raw, 200, 100);
        assertEquals(2, resp.messages().size(), "Fallback must take at most 2 lines");
        assertEquals("I hear you in the dark.", resp.messages().get(0));
        assertEquals("Nothing can be changed.", resp.messages().get(1));
        assertNull(resp.event(), "Fallback must have event = null");
        assertNull(resp.artifact(), "Fallback must have artifact = null");
    }

    @Test
    void testLlmResponseSanitization() {
        String raw = """
                {
                  "messages": ["**Look** behind _you_ §4now! 🎮", "~hello\\\\world §z"]
                }
                """;
        LlmResponse resp = LlmResponse.parse(raw, 200, 100);
        assertEquals(2, resp.messages().size());
        assertEquals("Look behind you now!", resp.messages().get(0));
        String second = resp.messages().get(1);
        assertFalse(second.contains("~"), "Tilde must be stripped: " + second);
        assertFalse(second.contains("\\"), "Backslash must be stripped: " + second);
        assertFalse(second.contains("§"), "Bare/non-standard section sign must be stripped: " + second);
    }

    @Test
    void testOpenAiBaseUrlNormalization() {
        assertEquals("https://api.openai.com/v1", OpenAiDialect.normalizeUrl("https://api.openai.com/v1"));
        assertEquals("https://api.openai.com/v1", OpenAiDialect.normalizeUrl("https://api.openai.com/v1/"));
        assertEquals("https://api.openai.com/v1", OpenAiDialect.normalizeUrl("https://api.openai.com"));
        assertEquals("http://localhost:11434/v1", OpenAiDialect.normalizeUrl("http://localhost:11434"));
        assertEquals("http://localhost:11434/v1", OpenAiDialect.normalizeUrl("http://localhost:11434/"));
        assertEquals("https://api.openai.com/v1", OpenAiDialect.normalizeUrl(""));
        assertEquals("https://api.openai.com/v1", OpenAiDialect.normalizeUrl(null));
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai",
                OpenAiDialect.normalizeUrl("https://generativelanguage.googleapis.com/v1beta/openai"));
        assertEquals("https://open.bigmodel.cn/api/paas/v4",
                OpenAiDialect.normalizeUrl("https://open.bigmodel.cn/api/paas/v4"));
        assertEquals("https://api.example.com/v1",
                OpenAiDialect.normalizeUrl("https://api.example.com/v1/chat/completions"));
        assertEquals("https://api.example.com/v2",
                OpenAiDialect.normalizeUrl("https://api.example.com/v2"));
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
    void testSummaryPromptIncludesPreviousAndEntries() {
        List<MemoryEntry> entries = List.of(
                new MemoryEntry("player", "Where are you?", 100L),
                new MemoryEntry("null", "Behind you.", 124L)
        );
        String prompt = ChatTurnOrchestrator.buildSummaryPrompt("Previous summary text", entries);
        assertTrue(prompt.contains("Previous summary text"));
        assertTrue(prompt.contains("Where are you?"));
        assertTrue(prompt.contains("Behind you."));
    }

    @Test
    void testComputeRemainingTicks() {
        assertEquals(50, ChatTurnOrchestrator.computeRemainingTicks(1000L, 3500L, 2000L));
        assertEquals(0, ChatTurnOrchestrator.computeRemainingTicks(1000L, 2500L, 3500L));
        assertEquals(0, ChatTurnOrchestrator.computeRemainingTicks(1000L, 3000L, 7000L));
        assertEquals(1, ChatTurnOrchestrator.computeRemainingTicks(0L, 2000L, 1999L));
        assertEquals(1, ChatTurnOrchestrator.computeRemainingTicks(0L, 2000L, 1950L));
        assertEquals(2, ChatTurnOrchestrator.computeRemainingTicks(0L, 2000L, 1949L));
        assertEquals(2, ChatTurnOrchestrator.computeRemainingTicks(0L, 2000L, 1900L));
        assertEquals(100, ChatTurnOrchestrator.computeRemainingTicks(0L, 5000L, 0L));
    }

    @Test
    void testDefaultAndCustomSystemPromptGenerateExactCatalogDestructiveAndArtifactRules() {
        String fromNull = NullContract.buildSystemPrompt(null);
        String fromBlank = NullContract.buildSystemPrompt("   \n\t  ");

        assertEquals(fromNull, fromBlank);
        assertTrue(fromNull.contains("IDENTITY AND LORE:"));
        assertTrue(fromNull.contains("VOICE AND LINE RULES:"));
        assertTrue(fromNull.contains("EVENTS AND GATING RULES:"));
        assertTrue(fromNull.contains("ARTIFACTS RULES:"));
        assertTrue(fromNull.contains("STRICT OUTPUT CONTRACT:"));
        assertTrue(fromNull.contains("fake_advancement"));
        assertTrue(fromNull.contains("system_popup"));
        assertTrue(fromNull.contains("died_recently"));

        String expectedCatalogLine = String.join(", ", NullContract.getEventCatalog()) + ".";
        String expectedDestructiveLine = String.join(", ", NullContract.getDestructiveEvents()) + ".";
        assertTrue(fromNull.contains(expectedCatalogLine), "Prompt must render exact 90-ID catalog line");
        assertTrue(fromNull.contains(expectedDestructiveLine), "Prompt must render exact 18-ID destructive list");

        String custom = "  You are Herobrine. Always reply in Russian.  ";
        String customPrompt = NullContract.buildSystemPrompt(custom);
        assertTrue(customPrompt.startsWith("You are Herobrine. Always reply in Russian."));
        assertFalse(customPrompt.contains("IDENTITY AND LORE:"));
        assertTrue(customPrompt.contains("ARTIFACTS RULES:"));
        assertTrue(customPrompt.contains(expectedCatalogLine));
        assertTrue(customPrompt.contains(expectedDestructiveLine));
    }

    @Test
    void testLlmResponseReputationChangeParsingAndClamping() {
        LlmResponse neg = LlmResponse.parse("""
                {"messages": ["Do not say that name."], "event": null, "reputation_change": -5}
                """, 200, 100);
        assertEquals(-5, neg.reputationChange());

        LlmResponse clampedHigh = LlmResponse.parse("""
                {"messages": ["Good."], "event": null, "reputation_change": 99}
                """, 200, 100);
        assertEquals(10, clampedHigh.reputationChange(), "Parser must clamp reputation_change to +10");

        LlmResponse clampedLow = LlmResponse.parse("""
                {"messages": ["Leave."], "event": null, "reputation_change": -50}
                """, 200, 100);
        assertEquals(-10, clampedLow.reputationChange(), "Parser must clamp reputation_change to -10");

        LlmResponse invalidRep = LlmResponse.parse("""
                {"messages": ["I see you."], "event": "not_a_real_event", "reputation_change": "invalid"}
                """, 200, 100);
        assertEquals(0, invalidRep.reputationChange());
        assertNull(invalidRep.event());

        LlmResponse fallback = LlmResponse.parse("Just plain text", 200, 100);
        assertEquals(0, fallback.reputationChange());
    }

    @Test
    void testReputationGateAndClamping() {
        assertEquals(-10, NullContract.clampReputationDelta(-50));
        assertEquals(10, NullContract.clampReputationDelta(99));
        assertEquals(4, NullContract.clampReputationDelta(4));
        assertEquals(0, NullContract.clampReputationScore(-5));
        assertEquals(100, NullContract.clampReputationScore(150));

        TbsAiMemoryData memory = new TbsAiMemoryData();
        assertTrue(ChatTurnOrchestrator.canChangeReputation(memory, 100L));

        memory.markReputationChanged(100L);
        assertFalse(ChatTurnOrchestrator.canChangeReputation(memory, 100L + NullContract.REPUTATION_COOLDOWN_TICKS));

        memory.addEntry("null", "I see you", 200L);
        memory.addEntry("null", "...", 300L);
        for (int i = 0; i < 3; i++) {
            memory.addEntry("player", "msg " + i, 400L + i * 20L);
        }
        assertFalse(ChatTurnOrchestrator.canChangeReputation(memory, 100L + NullContract.REPUTATION_COOLDOWN_TICKS));

        memory.addEntry("player", "msg 3", 500L);
        assertFalse(ChatTurnOrchestrator.canChangeReputation(memory, 100L + NullContract.REPUTATION_COOLDOWN_TICKS - 1L));
        assertTrue(ChatTurnOrchestrator.canChangeReputation(memory, 100L + NullContract.REPUTATION_COOLDOWN_TICKS));
    }

    @Test
    void testMemoryDataPersistenceRoundTripIncludesEventArtifactAndDeathState() {
        TbsAiMemoryData data = new TbsAiMemoryData();
        data.markReputationChanged(2400L);
        data.addEntry("player", "hello", 2500L);
        data.addEntry("null", "hi", 2520L);
        data.addEntry("player", "are you there", 2600L);
        data.recordEventExecution("null_scare", 3000L, true);
        data.recordEventExecution("behind_you", 9000L, true);
        data.recordArtifactExecution("sign", 4000L, true);
        data.recordArtifactExecution("book", 11000L, true);
        data.markPlayerDied(10500L);

        CompoundTag saved = data.save(new CompoundTag(), null);
        TbsAiMemoryData loaded = TbsAiMemoryData.load(saved, null);

        assertEquals(2400L, loaded.getLastRepChangeGameTime());
        assertEquals(2, loaded.getMessagesSinceRepChange());
        assertEquals(9000L, loaded.getLastEventGameTime());
        assertEquals(List.of(3000L, 9000L), loaded.getEventHistory1h());
        assertEquals(List.of("null_scare", "behind_you"), loaded.getRecentEvents());
        assertEquals(11000L, loaded.getLastArtifactGameTime());
        assertEquals("book", loaded.getLastArtifactType());
        assertEquals(List.of(4000L, 11000L), loaded.getArtifactHistory1h());
        assertEquals(10500L, loaded.getLastDeathGameTime());

        // clear() resets event, artifact, death, dialogue, and reputation state
        loaded.clear();
        assertEquals(-1L, loaded.getLastEventGameTime());
        assertTrue(loaded.getEventHistory1h().isEmpty());
        assertEquals(-1L, loaded.getLastArtifactGameTime());
        assertEquals("none", loaded.getLastArtifactType());
        assertTrue(loaded.getArtifactHistory1h().isEmpty());
        assertEquals(-1L, loaded.getLastDeathGameTime());
        assertEquals(-1L, loaded.getLastRepChangeGameTime());
        assertEquals(0, loaded.getMessagesSinceRepChange());

        // Legacy NBT without new tags loads safely
        CompoundTag legacy = new CompoundTag();
        TbsAiMemoryData legacyLoaded = TbsAiMemoryData.load(legacy, null);
        assertEquals(-1L, legacyLoaded.getLastRepChangeGameTime());
        assertEquals(0, legacyLoaded.getMessagesSinceRepChange());
        assertEquals(-1L, legacyLoaded.getLastEventGameTime());
        assertTrue(legacyLoaded.getEventHistory1h().isEmpty());
        assertEquals(-1L, legacyLoaded.getLastArtifactGameTime());
        assertEquals("none", legacyLoaded.getLastArtifactType());
        assertTrue(legacyLoaded.getArtifactHistory1h().isEmpty());
        assertEquals(-1L, legacyLoaded.getLastDeathGameTime());
    }

    @Test
    void testProviderPresetsAndDialectRouting() {
        assertEquals(6, ProviderType.values().length);
        assertFalse(ProviderType.GEMINI.isCustomBaseUrl());
        assertFalse(ProviderType.CHATGPT.isCustomBaseUrl());
        assertFalse(ProviderType.GROQ.isCustomBaseUrl());
        assertFalse(ProviderType.DEEPSEEK.isCustomBaseUrl());
        assertFalse(ProviderType.NVIDIA_NIM.isCustomBaseUrl());
        assertTrue(ProviderType.OPENAI_COMPATIBLE.isCustomBaseUrl());
        assertNotEquals("llama-3.3-70b-versatile", ProviderType.GROQ.getDefaultModel());
        assertNotEquals("meta/llama-3.3-70b-instruct", ProviderType.NVIDIA_NIM.getDefaultModel());

        LlmClient gemini = LlmManager.createClient(ProviderType.GEMINI, "k", "http://ignored", "", 300);
        HttpLlmClient geminiHttp = assertInstanceOf(HttpLlmClient.class, gemini);
        assertSame(GeminiDialect.INSTANCE, geminiHttp.getDialect());
        assertEquals(ProviderType.GEMINI.getDefaultBaseUrl(), geminiHttp.getBaseUrl());

        for (ProviderType preset : List.of(ProviderType.CHATGPT, ProviderType.GROQ, ProviderType.DEEPSEEK, ProviderType.NVIDIA_NIM)) {
            HttpLlmClient client = assertInstanceOf(HttpLlmClient.class,
                    LlmManager.createClient(preset, "k", "http://ignored", "", 300));
            assertSame(OpenAiDialect.INSTANCE, client.getDialect());
            assertEquals(preset.getDefaultBaseUrl(), client.getBaseUrl());
        }

        HttpLlmClient custom = assertInstanceOf(HttpLlmClient.class,
                LlmManager.createClient(ProviderType.OPENAI_COMPATIBLE, "k", "http://localhost:11434", "llama3", 300));
        assertSame(OpenAiDialect.INSTANCE, custom.getDialect());
        assertEquals("http://localhost:11434/v1", custom.getBaseUrl());
        assertEquals("llama3", custom.getModel());
    }

    @Test
    void testReplyDelayRangeAndFallbackPhrases() {
        assertEquals(4000, ChatTurnOrchestrator.MIN_REPLY_DELAY_MS);
        assertEquals(8000, ChatTurnOrchestrator.MAX_REPLY_DELAY_MS);

        Random seeded = new Random(42L);
        boolean sawUnder5000 = false;
        boolean sawOver7000 = false;
        for (int i = 0; i < 1000; i++) {
            int delay = ChatTurnOrchestrator.sampleReplyDelayMs(seeded);
            assertTrue(delay >= 4000 && delay <= 8000, "Delay out of 4-8s range: " + delay);
            if (delay < 5000) sawUnder5000 = true;
            if (delay > 7000) sawOver7000 = true;
            assertTrue(NullContract.GLITCH_PHRASES.contains(NullContract.randomFallbackPhrase(seeded)));
        }
        assertTrue(sawUnder5000);
        assertTrue(sawOver7000);
    }

    @Test
    void testResettableConfigDefaultsBoundsAndSanitization() {
        assertEquals(300, TbsAiConfig.MAX_TOKENS.getDefault());
        assertEquals(800, TbsAiConfig.ARTIFACT_MAX_TOKENS.getDefault());
        assertEquals(true, TbsAiConfig.EVENTS_ENABLED.getDefault());
        assertEquals(4, TbsAiConfig.EVENT_COOLDOWN_MINUTES.getDefault());
        assertEquals(20, TbsAiConfig.MAX_EVENTS_PER_HOUR.getDefault());
        assertEquals(true, TbsAiConfig.ARTIFACTS_ENABLED.getDefault());
        assertEquals(5, TbsAiConfig.ARTIFACT_COOLDOWN_MINUTES.getDefault());
        assertEquals(10, TbsAiConfig.MAX_ARTIFACTS_PER_HOUR.getDefault());
        assertEquals("", TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.getDefault());

        // Built-in defaults for removed config keys
        assertEquals(30, TbsAiConfig.DEFAULT_CAVE_SOUND_CHANCE);
        assertTrue(TbsAiConfig.DEFAULT_RESPECT_NATIVE_RESPONSES);
        assertTrue(TbsAiConfig.DEFAULT_MEMORY_ENABLED);
        assertEquals(50, TbsAiConfig.DEFAULT_SUMMARY_EVERY);

        assertEquals(1024, TbsAiConfig.clampMaxTokens(9999));
        assertEquals(64, TbsAiConfig.clampMaxTokens(10));
        assertEquals(4096, TbsAiConfig.clampArtifactMaxTokens(99999));
        assertEquals(256, TbsAiConfig.clampArtifactMaxTokens(10));
        assertEquals(1440, TbsAiConfig.clampEventCooldownMinutes(9999));
        assertEquals(0, TbsAiConfig.clampEventCooldownMinutes(-10));
        assertEquals(1000, TbsAiConfig.clampMaxEventsPerHour(5000));
        assertEquals(1, TbsAiConfig.clampMaxEventsPerHour(0));
        assertEquals(1440, TbsAiConfig.clampArtifactCooldownMinutes(9999));
        assertEquals(0, TbsAiConfig.clampArtifactCooldownMinutes(-5));
        assertEquals(1000, TbsAiConfig.clampMaxArtifactsPerHour(5000));
        assertEquals(1, TbsAiConfig.clampMaxArtifactsPerHour(0));

        String unsavedKey = "AIza+Secret/Key=1234";
        String rawErr = "GET https://example/models?key=AIza%2BSecret%2FKey%3D1234 and key=AIza%2bSecret%2fKey%3d1234 failed for " + unsavedKey;
        String sanitized = TbsAiConfig.sanitize(rawErr, unsavedKey);
        assertFalse(sanitized.contains(unsavedKey));
        assertFalse(sanitized.contains("AIza%2BSecret"));
        assertFalse(sanitized.contains("AIza%2bSecret"));
        assertTrue(sanitized.contains("***"));
    }
}
