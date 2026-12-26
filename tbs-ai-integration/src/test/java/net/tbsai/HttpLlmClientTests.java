package net.tbsai;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import net.tbsai.llm.GeminiDialect;
import net.tbsai.llm.HttpLlmClient;
import net.tbsai.llm.LlmResponse;
import net.tbsai.llm.OpenAiDialect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Local-substitutable HTTP tests running real {@link java.net.http.HttpClient} requests
 * through {@link HttpLlmClient} against an ephemeral loopback {@link HttpServer}.
 */
public class HttpLlmClientTests {

    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void sendJson(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    @Test
    void testOpenAiGenerateRetriesWithoutResponseFormatAndSupportsMaxTokensOverride() throws Exception {
        List<JsonObject> capturedBodies = new CopyOnWriteArrayList<>();
        List<String> authHeaders = new CopyOnWriteArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        server.createContext("/v1/chat/completions", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedBodies.add(JsonParser.parseString(body).getAsJsonObject());
            authHeaders.add(ex.getRequestHeaders().getFirst("Authorization"));

            int attempt = calls.incrementAndGet();
            if (attempt == 1) {
                sendJson(ex, 400, "{\"error\":\"response_format json_object is unsupported\"}");
            } else {
                sendJson(ex, 200, """
                        {
                          "choices": [{
                            "message": {
                              "content": "{\\"messages\\":[\\"I see you.\\"],\\"event\\":\\"null_scare\\",\\"reputation_change\\":-25}"
                            }
                          }]
                        }
                        """);
            }
        });

        HttpLlmClient client = new HttpLlmClient(OpenAiDialect.INSTANCE, "sk-test-secret", baseUrl, "nim-model", 256, 0L);
        LlmResponse resp = client.generate("SYS", "USR", 900).get();

        assertEquals(2, calls.get());
        assertTrue(capturedBodies.get(0).has("response_format"), "First attempt must include response_format");
        assertFalse(capturedBodies.get(1).has("response_format"), "Fallback retry must omit response_format");
        assertFalse(capturedBodies.get(0).has("temperature"), "Temperature must be omitted from requests");
        assertEquals(900, capturedBodies.get(0).get("max_tokens").getAsInt(), "Artifact maxTokens override must be sent");
        assertEquals(900, capturedBodies.get(1).get("max_tokens").getAsInt(), "Retry must preserve maxTokens override");
        assertEquals("Bearer sk-test-secret", authHeaders.get(0));
        assertEquals(200, resp.httpStatusCode());
        assertEquals(List.of("I see you."), resp.messages());
        assertEquals("null_scare", resp.event());
        assertEquals(-10, resp.reputationChange(), "Response delta must be clamped at parse time");
    }

    @Test
    void testOpenAiRetriesOn429AndScansSortedModels() throws Exception {
        AtomicInteger chatCalls = new AtomicInteger();
        server.createContext("/v1/chat/completions", ex -> {
            if (chatCalls.incrementAndGet() == 1) {
                sendJson(ex, 429, "{\"error\":\"rate limit\"}");
            } else {
                sendJson(ex, 200, "{\"choices\":[{\"message\":{\"content\":\"Summary text\"}}]}");
            }
        });
        server.createContext("/v1/models", ex -> sendJson(ex, 200, """
                {"data":[{"id":"z-model"},{"id":"a-model"},{"id":"m-model"}]}
                """));

        HttpLlmClient client = new HttpLlmClient(OpenAiDialect.INSTANCE, "sk-retry-key", baseUrl, "gpt-4o-mini", 300, 5L);
        assertEquals("Summary text", client.summarize("summarize please").get());
        assertEquals(2, chatCalls.get());

        List<String> models = client.scanModels().get();
        assertEquals(List.of("a-model", "m-model", "z-model"), models);
    }

    @Test
    void testGeminiGenerateRetryScanModelsAndCanonicalProbe() throws Exception {
        List<String> queries = new CopyOnWriteArrayList<>();
        List<JsonObject> bodies = new CopyOnWriteArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        server.createContext("/v1beta/models/gemini-test:generateContent", ex -> {
            queries.add(ex.getRequestURI().getRawQuery());
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            bodies.add(JsonParser.parseString(body).getAsJsonObject());
            if (calls.incrementAndGet() == 1) {
                sendJson(ex, 503, "{\"error\":\"temporary overload\"}");
            } else {
                sendJson(ex, 200, """
                        {
                          "candidates": [{
                            "content": {
                              "parts": [
                                {"text": "{\\"messages\\":[\\"I see you\\"],"},
                                {"text": "\\"event\\":null,\\"reputation_change\\":0,\\"artifact\\":null}"}
                              ]
                            }
                          }]
                        }
                        """);
            }
        });

        server.createContext("/v1beta/models", ex -> sendJson(ex, 200, """
                {
                  "models": [
                    {"name": "models/gemini-2.5-pro", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/embedding-001", "supportedGenerationMethods": ["embedContent"]},
                    {"name": "models/gemini-2.0-flash", "supportedGenerationMethods": ["generateContent", "countTokens"]}
                  ]
                }
                """));

        HttpLlmClient client = new HttpLlmClient(
                GeminiDialect.INSTANCE,
                "AIzaTestKey1234",
                baseUrl + "/v1beta",
                "gemini-test",
                200,
                5L
        );

        LlmResponse probe = client.testConnection().get();
        assertEquals(2, calls.get());
        assertEquals("key=AIzaTestKey1234", queries.get(0));
        assertEquals(200, probe.httpStatusCode());
        assertEquals(List.of("I see you"), probe.messages());

        JsonObject genConfig = bodies.get(0).getAsJsonObject("generationConfig");
        assertFalse(genConfig.has("temperature"), "Temperature must be omitted from Gemini generationConfig");
        assertEquals(200, genConfig.get("maxOutputTokens").getAsInt());

        // Verify canonical probe includes reputation_change and artifact
        String probeUserText = bodies.get(0)
                .getAsJsonArray("contents").get(0).getAsJsonObject()
                .getAsJsonArray("parts").get(0).getAsJsonObject()
                .get("text").getAsString();
        assertTrue(probeUserText.contains("\"reputation_change\": 0"));
        assertTrue(probeUserText.contains("\"artifact\": null"));

        List<String> models = client.scanModels().get();
        assertEquals(List.of("gemini-2.0-flash", "gemini-2.5-pro"), models);
    }

    @Test
    void testGeminiRedactsUnsavedApiKeyInErrorsAndRejectsMissingKey() {
        String secretKey = "AIza+Secret/Unsaved=999";
        server.createContext("/v1beta/models/gemini-test:generateContent", ex ->
                sendJson(ex, 401, "{\"error\":\"Invalid key " + secretKey + " in URL ?key=AIza%2BSecret%2FUnsaved%3D999\"}")
        );

        HttpLlmClient client = new HttpLlmClient(
                GeminiDialect.INSTANCE,
                secretKey,
                baseUrl + "/v1beta",
                "gemini-test",
                300,
                0L
        );

        ExecutionException err = assertThrows(ExecutionException.class, () -> client.generate("sys", "hi").get());
        String msg = err.getCause().getMessage();
        assertFalse(msg.contains(secretKey), "Raw unsaved key must be redacted: " + msg);
        assertFalse(msg.contains("AIza%2BSecret"), "URL-encoded key must be redacted: " + msg);
        assertTrue(msg.contains("***"));

        HttpLlmClient missingKeyClient = new HttpLlmClient(
                GeminiDialect.INSTANCE, "", baseUrl + "/v1beta", "gemini-test", 300, 0L
        );
        ExecutionException missingErr = assertThrows(ExecutionException.class, () -> missingKeyClient.scanModels().get());
        assertInstanceOf(IllegalStateException.class, missingErr.getCause());
    }

    @Test
    void testHttp200InvalidHtmlErrorJsonAndNullContentFailInsteadOfSilentSuccess() {
        server.createContext("/html/chat/completions", ex -> {
            byte[] bytes = "<html><body>502 Bad Gateway</body></html>".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html");
            ex.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.createContext("/errjson/chat/completions", ex ->
                sendJson(ex, 200, "{\"error\":{\"message\":\"quota exceeded\"}}")
        );
        server.createContext("/nullcontent/chat/completions", ex ->
                sendJson(ex, 200, """
                        {
                          "choices": [{
                            "finish_reason": "length",
                            "message": {
                              "role": "assistant",
                              "content": null,
                              "reasoning_content": "Let me think..."
                            }
                          }]
                        }
                        """)
        );
        server.createContext("/truncated/chat/completions", ex ->
                sendJson(ex, 200, """
                        {
                          "choices": [{
                            "finish_reason": "length",
                            "message": {
                              "role": "assistant",
                              "content": "{\\n  \\"messages\\": ["
                            }
                          }]
                        }
                        """)
        );

        HttpLlmClient htmlClient = new HttpLlmClient(OpenAiDialect.INSTANCE, "k", baseUrl + "/html", "m", 300, 0L);
        assertThrows(ExecutionException.class, () -> htmlClient.testConnection().get());

        HttpLlmClient errClient = new HttpLlmClient(OpenAiDialect.INSTANCE, "k", baseUrl + "/errjson", "m", 300, 0L);
        ExecutionException errEx = assertThrows(ExecutionException.class, () -> errClient.testConnection().get());
        assertTrue(errEx.getCause().getMessage().contains("quota exceeded"));

        HttpLlmClient nullClient = new HttpLlmClient(OpenAiDialect.INSTANCE, "k", baseUrl + "/nullcontent", "m", 300, 0L);
        ExecutionException nullEx = assertThrows(ExecutionException.class, () -> nullClient.testConnection().get());
        assertTrue(nullEx.getCause().getMessage().toLowerCase().contains("reasoning"));

        HttpLlmClient truncatedClient = new HttpLlmClient(OpenAiDialect.INSTANCE, "k", baseUrl + "/truncated", "m", 300, 0L);
        assertThrows(ExecutionException.class, () -> truncatedClient.testConnection().get());
    }

    @Test
    void testGeminiThinkingConfigAndThoughtPartFilteringAndMaxTokensOverride() throws Exception {
        List<JsonObject> capturedBodies = new CopyOnWriteArrayList<>();
        AtomicInteger calls = new AtomicInteger();

        server.createContext("/v1beta/models/gemini-3.5-flash:generateContent", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            capturedBodies.add(JsonParser.parseString(body).getAsJsonObject());
            if (calls.incrementAndGet() == 1) {
                sendJson(ex, 400, "{\"error\":{\"code\":400,\"message\":\"Unknown field thinkingConfig\"}}");
            } else {
                sendJson(ex, 200, """
                        {
                          "candidates": [{
                            "content": {
                              "parts": [
                                {"text": "Let me think about Null's response...", "thought": true},
                                {"text": null},
                                {"text": "{\\"messages\\":[\\"I see you\\"],\\"event\\":\\"null_scare\\",\\"reputation_change\\":-3}"}
                              ]
                            }
                          }]
                        }
                        """);
            }
        });

        HttpLlmClient client = new HttpLlmClient(
                GeminiDialect.INSTANCE, "AIzaKey1234", baseUrl + "/v1beta", "gemini-3.5-flash", 300, 0L
        );

        LlmResponse resp = client.generate("SYS", "USR", 1024).get();
        assertEquals(2, calls.get());

        JsonObject firstGenConfig = capturedBodies.get(0).getAsJsonObject("generationConfig");
        assertTrue(firstGenConfig.has("thinkingConfig"), "Gemini 3.5 flash should send thinkingConfig");
        assertEquals("MINIMAL", firstGenConfig.getAsJsonObject("thinkingConfig").get("thinkingLevel").getAsString());
        assertFalse(firstGenConfig.has("temperature"));
        assertEquals(1024, firstGenConfig.get("maxOutputTokens").getAsInt());

        JsonObject retryGenConfig = capturedBodies.get(1).getAsJsonObject("generationConfig");
        assertFalse(retryGenConfig.has("thinkingConfig"), "Fallback retry must omit thinkingConfig");
        assertEquals("application/json", retryGenConfig.get("responseMimeType").getAsString());
        assertEquals(1024, retryGenConfig.get("maxOutputTokens").getAsInt());

        assertEquals(List.of("I see you"), resp.messages());
        assertEquals("null_scare", resp.event());
        assertEquals(-3, resp.reputationChange());
    }

    @Test
    void testScanModelsSkipsNullEntriesAndFollowsHttpRedirects() throws Exception {
        server.createContext("/old/models", ex -> {
            ex.getResponseHeaders().add("Location", baseUrl + "/new/models");
            ex.sendResponseHeaders(302, -1);
            ex.close();
        });
        server.createContext("/new/models", ex -> sendJson(ex, 200, """
                {"data":[{"id":null},{"id":"valid-model"},{"id":123},{"id":"alpha-model"}]}
                """));

        server.createContext("/old/chat/completions", ex -> {
            ex.getResponseHeaders().add("Location", baseUrl + "/new/chat/completions");
            ex.sendResponseHeaders(307, -1);
            ex.close();
        });
        server.createContext("/new/chat/completions", ex -> sendJson(ex, 200, """
                {"choices":[{"message":{"content":"{\\"messages\\":[\\"I see you\\"],\\"event\\":null,\\"reputation_change\\":0}"}}]}
                """));

        HttpLlmClient openAiClient = new HttpLlmClient(OpenAiDialect.INSTANCE, "k", baseUrl + "/old", "valid-model", 300, 0L);
        assertEquals(List.of("alpha-model", "valid-model"), openAiClient.scanModels().get());
        LlmResponse redirectedResp = openAiClient.testConnection().get();
        assertEquals(List.of("I see you"), redirectedResp.messages());

        server.createContext("/v1beta/models", ex -> sendJson(ex, 200, """
                {
                  "models": [
                    {"name": null, "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-ok", "supportedGenerationMethods": [null, "generateContent"]}
                  ]
                }
                """));
        HttpLlmClient geminiClient = new HttpLlmClient(
                GeminiDialect.INSTANCE, "AIzaKey1234", baseUrl + "/v1beta", "gemini-ok", 300, 0L
        );
        assertEquals(List.of("gemini-ok"), geminiClient.scanModels().get());
    }
}
