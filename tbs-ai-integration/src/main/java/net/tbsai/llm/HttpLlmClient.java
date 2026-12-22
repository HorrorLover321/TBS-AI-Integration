package net.tbsai.llm;

import net.tbsai.TbsAiMod;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.tbs.NullContract;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * Deep HTTP execution module shared across all LLM providers.
 * Owns a single shared HttpClient, non-blocking 429/5xx retries, secret redaction,
 * latency measurement, canonical connection probing, and NullContract response parsing.
 */
public final class HttpLlmClient implements LlmClient {
    public static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(60);
    public static final long DEFAULT_RETRY_DELAY_MS = 1000L;
    public static final double SUMMARY_TEMPERATURE = 0.3;
    public static final int SUMMARY_MAX_TOKENS = 300;

    private static final String TEST_SYSTEM_PROMPT = "You are Null. Return only valid JSON.";
    private static final String TEST_USER_PROMPT =
            "Return {\"messages\": [\"I see you\"], \"event\": null, \"reputation_change\": 0}";

    private static final HttpClient SHARED_HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final HttpClient httpClient;
    private final ProviderDialect dialect;
    private final String apiKey;
    private final String baseUrl;
    private final String model;
    private final double temperature;
    private final int maxTokens;
    private final Duration requestTimeout;
    private final long retryDelayMs;

    public HttpLlmClient(
            ProviderDialect dialect,
            String apiKey,
            String baseUrl,
            String model,
            double temperature,
            int maxTokens
    ) {
        this(SHARED_HTTP_CLIENT, dialect, apiKey, baseUrl, model, temperature, maxTokens,
                DEFAULT_REQUEST_TIMEOUT, DEFAULT_RETRY_DELAY_MS);
    }

    public HttpLlmClient(
            ProviderDialect dialect,
            String apiKey,
            String baseUrl,
            String model,
            double temperature,
            int maxTokens,
            long retryDelayMs
    ) {
        this(SHARED_HTTP_CLIENT, dialect, apiKey, baseUrl, model, temperature, maxTokens,
                DEFAULT_REQUEST_TIMEOUT, retryDelayMs);
    }

    HttpLlmClient(
            HttpClient httpClient,
            ProviderDialect dialect,
            String apiKey,
            String baseUrl,
            String model,
            double temperature,
            int maxTokens,
            Duration requestTimeout,
            long retryDelayMs
    ) {
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.dialect = Objects.requireNonNull(dialect, "dialect");
        this.apiKey = apiKey != null ? apiKey.trim() : "";
        this.baseUrl = dialect.normalizeBaseUrl(baseUrl);
        this.model = model != null ? model.trim() : "";
        this.temperature = TbsAiConfig.clampTemperature(temperature);
        this.maxTokens = maxTokens;
        this.requestTimeout = requestTimeout != null ? requestTimeout : DEFAULT_REQUEST_TIMEOUT;
        this.retryDelayMs = Math.max(0L, retryDelayMs);
    }

    public ProviderDialect getDialect() {
        return dialect;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getModel() {
        return model;
    }

    @Override
    public CompletableFuture<LlmResponse> generate(String systemPrompt, String userPrompt) {
        try {
            dialect.validateCredentials(apiKey);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(sanitizeException(e));
        }

        HttpRequest initialRequest;
        try {
            initialRequest = dialect.buildGenerateRequest(
                    baseUrl, apiKey, model, temperature, maxTokens, systemPrompt, userPrompt, true, true, requestTimeout
            );
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(sanitizeException(e));
        }

        long start = System.currentTimeMillis();
        CompletableFuture<LlmResponse> result = executeWithRetry(initialRequest, 1)
                .thenCompose(resp -> {
                    if (dialect.shouldRetryWithoutStructuredOutput(resp.statusCode(), resp.body())) {
                        HttpRequest fallbackRequest = dialect.buildGenerateRequest(
                                baseUrl, apiKey, model, temperature, maxTokens, systemPrompt, userPrompt, false, true, requestTimeout
                        );
                        return executeWithRetry(fallbackRequest, 0).thenCompose(fallbackResp -> {
                            if (dialect.shouldRetryWithoutThinkingConfig(fallbackResp.statusCode(), fallbackResp.body())) {
                                HttpRequest plainRequest = dialect.buildGenerateRequest(
                                        baseUrl, apiKey, model, temperature, maxTokens, systemPrompt, userPrompt, false, false, requestTimeout
                                );
                                return executeWithRetry(plainRequest, 0);
                            }
                            return CompletableFuture.completedFuture(fallbackResp);
                        });
                    }
                    if (dialect.shouldRetryWithoutThinkingConfig(resp.statusCode(), resp.body())) {
                        HttpRequest fallbackRequest = dialect.buildGenerateRequest(
                                baseUrl, apiKey, model, temperature, maxTokens, systemPrompt, userPrompt, true, false, requestTimeout
                        );
                        return executeWithRetry(fallbackRequest, 0);
                    }
                    return CompletableFuture.completedFuture(resp);
                })
                .thenApply(resp -> {
                    long latency = Math.max(0L, System.currentTimeMillis() - start);
                    int code = resp.statusCode();
                    if (code < 200 || code >= 300) {
                        throw new RuntimeException(dialect.name() + " HTTP " + code + ": " + sanitize(resp.body()));
                    }
                    String text = extractTextOrThrow(resp.body());
                    return NullContract.parseResponse(text, code, latency);
                });

        return sanitizeFailures(result);
    }

    @Override
    public CompletableFuture<String> summarize(String summaryPrompt) {
        try {
            dialect.validateCredentials(apiKey);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(sanitizeException(e));
        }

        HttpRequest request;
        try {
            request = dialect.buildSummarizeRequest(
                    baseUrl, apiKey, model, SUMMARY_TEMPERATURE, SUMMARY_MAX_TOKENS, summaryPrompt, true, requestTimeout
            );
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(sanitizeException(e));
        }

        CompletableFuture<String> result = executeWithRetry(request, 1)
                .thenCompose(resp -> {
                    if (dialect.shouldRetryWithoutThinkingConfig(resp.statusCode(), resp.body())) {
                        HttpRequest fallbackRequest = dialect.buildSummarizeRequest(
                                baseUrl, apiKey, model, SUMMARY_TEMPERATURE, SUMMARY_MAX_TOKENS, summaryPrompt, false, requestTimeout
                        );
                        return executeWithRetry(fallbackRequest, 0);
                    }
                    return CompletableFuture.completedFuture(resp);
                })
                .thenApply(resp -> {
                    int code = resp.statusCode();
                    if (code < 200 || code >= 300) {
                        throw new RuntimeException(dialect.name() + " summarize HTTP " + code + ": " + sanitize(resp.body()));
                    }
                    return extractTextOrThrow(resp.body());
                });

        return sanitizeFailures(result);
    }

    @Override
    public CompletableFuture<List<String>> scanModels() {
        try {
            dialect.validateCredentials(apiKey);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(sanitizeException(e));
        }

        HttpRequest request;
        try {
            request = dialect.buildScanModelsRequest(baseUrl, apiKey, requestTimeout);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(sanitizeException(e));
        }

        CompletableFuture<List<String>> result = httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(resp -> {
                    int code = resp.statusCode();
                    if (code < 200 || code >= 300) {
                        throw new RuntimeException(dialect.name() + " models HTTP " + code + ": " + sanitize(resp.body()));
                    }
                    return dialect.parseModels(resp.body());
                });

        return sanitizeFailures(result);
    }

    @Override
    public CompletableFuture<LlmResponse> testConnection() {
        CompletableFuture<LlmResponse> result = generate(TEST_SYSTEM_PROMPT, TEST_USER_PROMPT)
                .thenApply(resp -> {
                    if (resp == null || resp.messages().isEmpty()) {
                        throw new IllegalStateException(
                                dialect.name() + " returned no usable message content (response may be empty or truncated)"
                        );
                    }
                    return resp;
                });
        return sanitizeFailures(result);
    }

    private CompletableFuture<HttpResponse<String>> executeWithRetry(HttpRequest request, int retriesLeft) {
        return httpClient.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenCompose(response -> {
                    int code = response.statusCode();
                    if (retriesLeft > 0 && isRetryableStatus(code)) {
                        if (retryDelayMs <= 0L) {
                            return executeWithRetry(request, retriesLeft - 1);
                        }
                        Executor delayed = CompletableFuture.delayedExecutor(retryDelayMs, TimeUnit.MILLISECONDS);
                        return CompletableFuture.supplyAsync(() -> null, delayed)
                                .thenCompose(ignored -> executeWithRetry(request, retriesLeft - 1));
                    }
                    return CompletableFuture.completedFuture(response);
                });
    }

    private static boolean isRetryableStatus(int code) {
        return code == 429 || (code >= 500 && code < 600);
    }

    private String extractTextOrThrow(String body) {
        String text;
        try {
            text = dialect.extractCompletionText(body);
        } catch (RuntimeException e) {
            TbsAiMod.LOGGER.error("Failed to parse {} response: {}", dialect.name(), sanitize(e.getMessage()));
            throw e;
        } catch (Throwable t) {
            String msg = sanitize(t.getMessage());
            TbsAiMod.LOGGER.error("Failed to parse {} response: {}", dialect.name(), msg);
            throw new IllegalStateException(dialect.name() + " response parse error: " + msg, t);
        }
        if (text == null || text.isBlank()) {
            throw new IllegalStateException(dialect.name() + " returned empty content");
        }
        return text;
    }

    private <T> CompletableFuture<T> sanitizeFailures(CompletableFuture<T> future) {
        return future.handle((value, err) -> {
            if (err == null) {
                return value;
            }
            throw sanitizeException(err);
        });
    }

    private RuntimeException sanitizeException(Throwable err) {
        Throwable cause = (err instanceof CompletionException && err.getCause() != null)
                ? err.getCause()
                : err;
        String rawMsg = cause.getMessage();
        String safeMsg = sanitize(rawMsg != null && !rawMsg.isBlank() ? rawMsg : cause.getClass().getSimpleName());
        if (cause instanceof IllegalStateException) {
            return new IllegalStateException(safeMsg);
        }
        return new RuntimeException(safeMsg);
    }

    private String sanitize(String text) {
        return TbsAiConfig.sanitize(text, apiKey);
    }
}
