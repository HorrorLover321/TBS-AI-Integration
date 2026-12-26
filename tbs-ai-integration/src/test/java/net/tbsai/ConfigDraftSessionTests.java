package net.tbsai;

import net.tbsai.client.ConfigDraftSession;
import net.tbsai.client.ConfigDraftSession.ConfigValues;
import net.tbsai.client.ConfigDraftSession.ModelScanCache;
import net.tbsai.client.ConfigDraftSession.ProbeResult;
import net.tbsai.client.ConfigDraftSession.ResettableField;
import net.tbsai.client.ConfigDraftSession.ScanResult;
import net.tbsai.config.ProviderType;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.llm.LlmClient;
import net.tbsai.llm.LlmResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Pure JUnit tests covering {@link ConfigDraftSession} without requiring a Minecraft client GUI.
 */
public class ConfigDraftSessionTests {

    private static LlmClient stubClient(
            CompletableFuture<LlmResponse> probeFuture,
            CompletableFuture<List<String>> scanFuture
    ) {
        return new LlmClient() {
            @Override
            public CompletableFuture<LlmResponse> generate(String systemPrompt, String userPrompt) {
                return probeFuture;
            }

            @Override
            public CompletableFuture<String> summarize(String summaryPrompt) {
                return CompletableFuture.completedFuture("");
            }

            @Override
            public CompletableFuture<List<String>> scanModels() {
                return scanFuture;
            }

            @Override
            public CompletableFuture<LlmResponse> testConnection() {
                return probeFuture;
            }
        };
    }

    @Test
    void testProviderSwitchPreservesCustomUrlAndSwapsOnlyDefaultModel() {
        ConfigValues initial = new ConfigValues(
                ProviderType.OPENAI_COMPATIBLE, "", "http://localhost:11434/v1",
                ProviderType.OPENAI_COMPATIBLE.getDefaultModel(),
                300, 800, true, 4, 20, true, 5, 10, ""
        );

        ConfigDraftSession session = new ConfigDraftSession(initial, (p, k, u, m, tok) -> stubClient(null, null), new ModelScanCache());
        assertTrue(session.isBaseUrlEditable());

        // Switching to preset locks URL and swaps untouched default model
        session.selectProvider(ProviderType.GROQ);
        assertFalse(session.isBaseUrlEditable());
        assertEquals(ProviderType.GROQ.getDefaultBaseUrl(), session.getBaseUrl());
        assertEquals(ProviderType.GROQ.getDefaultModel(), session.getModel());

        // Manual custom model must NOT be overwritten when switching again
        session.setModel("my-custom-model");
        session.selectProvider(ProviderType.OPENAI_COMPATIBLE);
        assertTrue(session.isBaseUrlEditable());
        assertEquals("http://localhost:11434/v1", session.getBaseUrl(), "Custom base URL must survive preset round-trip");
        assertEquals("my-custom-model", session.getModel(), "Custom model must not be overwritten");
    }

    @Test
    void testResetDirtyTrackingAndSingleSourceBoundClampingOnCommit() {
        ConfigValues saved = ConfigValues.defaults();
        ConfigDraftSession session = new ConfigDraftSession(saved, (p, k, u, m, tok) -> stubClient(null, null), new ModelScanCache());

        assertFalse(session.hasAnyModifiedResettable());

        // Set out-of-range values + one invalid number
        session.setTextValue(ResettableField.MAX_TOKENS, "99999");
        session.setTextValue(ResettableField.ARTIFACT_MAX_TOKENS, "99999");
        session.setTextValue(ResettableField.EVENT_COOLDOWN_MINUTES, "5000");
        session.setTextValue(ResettableField.MAX_EVENTS_PER_HOUR, "9999");
        session.setBooleanValue(ResettableField.EVENTS_ENABLED, false);
        session.setBooleanValue(ResettableField.ARTIFACTS_ENABLED, false);
        session.setTextValue(ResettableField.ARTIFACT_COOLDOWN_MINUTES, "5000");
        session.setTextValue(ResettableField.MAX_ARTIFACTS_PER_HOUR, "not-a-number");
        session.setTextValue(ResettableField.SYSTEM_PROMPT_OVERRIDE, "  Custom persona  ");

        assertTrue(session.hasAnyModifiedResettable());
        assertFalse(session.isAtDefault(ResettableField.ARTIFACT_MAX_TOKENS));

        ConfigValues committed = session.buildCommittedValues(saved);
        assertEquals(TbsAiConfig.MAX_MAX_TOKENS, committed.maxTokens());
        assertEquals(TbsAiConfig.MAX_ARTIFACT_MAX_TOKENS, committed.artifactMaxTokens());
        assertEquals(TbsAiConfig.MAX_EVENT_COOLDOWN_MINUTES, committed.eventCooldownMinutes());
        assertEquals(TbsAiConfig.MAX_MAX_EVENTS_PER_HOUR, committed.maxEventsPerHour());
        assertFalse(committed.eventsEnabled());
        assertFalse(committed.artifactsEnabled());
        assertEquals(TbsAiConfig.MAX_ARTIFACT_COOLDOWN_MINUTES, committed.artifactCooldownMinutes());
        assertEquals(saved.maxArtifactsPerHour(), committed.maxArtifactsPerHour(), "Invalid numeric input preserves previously saved value");
        assertEquals("Custom persona", committed.systemPromptOverride());

        // Reset one field, then reset all
        session.resetField(ResettableField.ARTIFACT_MAX_TOKENS);
        assertTrue(session.isAtDefault(ResettableField.ARTIFACT_MAX_TOKENS));
        assertTrue(session.hasAnyModifiedResettable());

        session.resetAllResettables();
        assertFalse(session.hasAnyModifiedResettable());
    }

    @Test
    void testModelScanCacheKeysByCustomUrlDeduplicatesAndRejectsStaleAutoFill() throws Exception {
        ModelScanCache cache = new ModelScanCache();
        AtomicInteger scanCreations = new AtomicInteger();
        CompletableFuture<List<String>> firstScanFuture = new CompletableFuture<>();
        CompletableFuture<List<String>> secondUrlFuture = CompletableFuture.completedFuture(List.of("ollama-llama3"));

        ConfigDraftSession session = new ConfigDraftSession(
                new ConfigValues(
                        ProviderType.OPENAI_COMPATIBLE, "sk-unsaved-secret-999", "http://host-a:11434",
                        "", 300, 800, true, 4, 20, true, 5, 10, ""
                ),
                (provider, key, url, model, tokens) -> {
                    scanCreations.incrementAndGet();
                    if (url.contains("host-a")) {
                        return stubClient(CompletableFuture.failedFuture(new RuntimeException("Auth failed for " + key)), firstScanFuture);
                    }
                    return stubClient(CompletableFuture.completedFuture(LlmResponse.empty(200, 42)), secondUrlFuture);
                },
                cache
        );

        // Two concurrent scans for the same provider+URL reuse the single in-flight future
        CompletableFuture<ScanResult> call1 = session.scanModels();
        CompletableFuture<ScanResult> call2 = session.scanModels();
        assertEquals(1, scanCreations.get(), "In-flight scan must be deduplicated");

        // User switches provider BEFORE host-a scan finishes
        session.selectProvider(ProviderType.GEMINI);
        session.setModel(""); // keep blank to prove stale scan does NOT overwrite it

        firstScanFuture.complete(List.of("host-a-model-1", "host-a-model-2"));
        ScanResult r1 = call1.get();
        call2.get();
        assertTrue(r1.success());
        assertFalse(r1.autoFilledModel(), "Stale scan from previous provider must NOT auto-fill new provider's blank model");
        assertEquals("", session.getModel());

        // Switching back to host-a finds the cached list, while host-b has an independent cache bucket
        session.selectProvider(ProviderType.OPENAI_COMPATIBLE);
        assertEquals(List.of("host-a-model-1", "host-a-model-2"), session.getCachedModels());

        session.setBaseUrl("http://host-b:11434/");
        assertTrue(session.getCachedModels().isEmpty(), "Different OPENAI_COMPATIBLE URL must use a separate cache key");

        // Switching back to OPENAI_COMPATIBLE populated its default model; scan must NOT overwrite non-blank model
        assertEquals(ProviderType.OPENAI_COMPATIBLE.getDefaultModel(), session.getModel());
        ScanResult nonBlankResult = session.scanModels().get();
        assertFalse(nonBlankResult.autoFilledModel(), "Scan must not overwrite non-blank model");
        assertEquals(ProviderType.OPENAI_COMPATIBLE.getDefaultModel(), session.getModel());

        // Clearing model makes a matching scan auto-fill the first discovered model
        session.setModel("");
        ScanResult hostBResult = session.scanModels().get();
        assertTrue(hostBResult.autoFilledModel(), "Matching active key with blank model must auto-fill");
        assertEquals("ollama-llama3", session.getModel());

        // Unsaved key error redaction on testConnection
        session.setBaseUrl("http://host-a:11434");
        ProbeResult probe = session.testConnection().get();
        assertFalse(probe.success());
        assertFalse(probe.errorMessage().contains("sk-unsaved-secret-999"), "Unsaved API key must be redacted");
        assertTrue(probe.errorMessage().contains("***"));
    }

    @Test
    void testScanKeyChangeStartsFreshRequestAndRedactsOriginatingKey() throws Exception {
        ModelScanCache cache = new ModelScanCache();
        AtomicInteger scanCalls = new AtomicInteger();
        CompletableFuture<List<String>> badKeyFuture = new CompletableFuture<>();
        CompletableFuture<List<String>> goodKeyFuture = new CompletableFuture<>();

        ConfigDraftSession session = new ConfigDraftSession(
                new ConfigValues(
                        ProviderType.GROQ, "BAD-KEY-1111", ProviderType.GROQ.getDefaultBaseUrl(),
                        ProviderType.GROQ.getDefaultModel(),
                        300, 800, true, 4, 20, true, 5, 10, ""
                ),
                (provider, key, url, model, tokens) -> {
                    int callNum = scanCalls.incrementAndGet();
                    return stubClient(
                            CompletableFuture.completedFuture(LlmResponse.empty(200, 10)),
                            callNum == 1 ? badKeyFuture : goodKeyFuture
                    );
                },
                cache
        );

        // Start scan with bad key, immediately fix key and scan again -> must launch a new scan, not join old one
        CompletableFuture<ScanResult> first = session.scanModels();
        session.setApiKey("GOOD-KEY-2222");
        CompletableFuture<ScanResult> second = session.scanModels();

        assertEquals(2, scanCalls.get(), "Changing API key must not join stale in-flight scan");

        badKeyFuture.completeExceptionally(new RuntimeException("HTTP 401 Invalid key BAD-KEY-1111"));
        goodKeyFuture.complete(List.of("openai/gpt-oss-120b"));

        ScanResult r1 = first.get();
        ScanResult r2 = second.get();
        assertFalse(r1.success());
        assertFalse(r1.errorMessage().contains("BAD-KEY-1111"), "Originating bad key must be redacted: " + r1.errorMessage());
        assertTrue(r2.success());
        assertEquals(List.of("openai/gpt-oss-120b"), r2.models());
    }

    @Test
    void testFormatErrorForDisplayExtractsJsonAndStripsControlCharacters() {
        ConfigDraftSession session = new ConfigDraftSession(
                new ConfigValues(
                        ProviderType.CHATGPT, "sk-secret-abc123", ProviderType.CHATGPT.getDefaultBaseUrl(),
                        ProviderType.CHATGPT.getDefaultModel(),
                        300, 800, true, 4, 20, true, 5, 10, ""
                ),
                (p, k, u, m, tok) -> stubClient(null, null),
                new ModelScanCache()
        );

        String openAiError = "OpenAI-compatible models HTTP 401: {\n"
                + "  \"error\": {\n"
                + "    \"message\": \"Missing bearer authentication in header\",\n"
                + "    \"type\": \"invalid_request_error\",\n"
                + "    \"param\": null,\n"
                + "    \"code\": null\n"
                + "  }\n"
                + "}";
        assertEquals(
                "OpenAI-compatible models HTTP 401: Missing bearer authentication in header",
                session.sanitizeError(openAiError)
        );

        String geminiWithSecret = "Gemini HTTP 400: {\n  \"error\": {\n    \"message\": \"Bad key sk-secret-abc123\\nline2\"\n  }\n}";
        String formattedGemini = session.sanitizeError(geminiWithSecret);
        assertEquals("Gemini HTTP 400: Bad key *** line2", formattedGemini);
        assertFalse(formattedGemini.contains("sk-secret-abc123"));
        assertFalse(formattedGemini.contains("\n"));

        assertEquals(
                "OpenAI-compatible HTTP 404: model 'foo' not found",
                ConfigDraftSession.formatErrorForDisplay("OpenAI-compatible HTTP 404: {\"error\":\"model 'foo' not found\"}")
        );
        assertEquals(
                "HTTP 422: invalid payload",
                ConfigDraftSession.formatErrorForDisplay("HTTP 422: {\"detail\":\"invalid payload\"}")
        );
        assertEquals(
                "HTTP 502: <html> <body>Bad Gateway</body> </html>",
                ConfigDraftSession.formatErrorForDisplay("HTTP 502: <html>\r\n\t<body>Bad\u0007 Gateway</body>\n</html>")
        );
        assertEquals(
                "HTTP 500: {not valid json",
                ConfigDraftSession.formatErrorForDisplay("HTTP 500: {not\nvalid\tjson")
        );
    }
}
