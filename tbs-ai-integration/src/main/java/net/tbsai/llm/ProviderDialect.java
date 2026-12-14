package net.tbsai.llm;

import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;

/**
 * Wire-protocol seam separating shared HTTP execution in {@link HttpLlmClient}
 * from provider-specific request encoding and response decoding.
 */
public interface ProviderDialect {

    String name();

    String normalizeBaseUrl(String baseUrl);

    void validateCredentials(String apiKey);

    HttpRequest buildGenerateRequest(
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int maxTokens,
            String systemPrompt,
            String userPrompt,
            boolean allowStructuredOutput,
            Duration timeout
    );

    boolean shouldRetryWithoutStructuredOutput(int statusCode, String responseBody);

    HttpRequest buildSummarizeRequest(
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int maxTokens,
            String summaryPrompt,
            Duration timeout
    );

    HttpRequest buildScanModelsRequest(String baseUrl, String apiKey, Duration timeout);

    String extractCompletionText(String responseBody);

    List<String> parseModels(String responseBody);
}
