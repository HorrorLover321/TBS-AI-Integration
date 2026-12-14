package net.tbsai.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.tbsai.config.ProviderType;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Wire-protocol adapter for OpenAI-compatible chat completion endpoints
 * (OpenAI, Groq, DeepSeek, NVIDIA NIM, Ollama/custom).
 */
public final class OpenAiDialect implements ProviderDialect {
    public static final OpenAiDialect INSTANCE = new OpenAiDialect();

    private OpenAiDialect() {
    }

    public static String normalizeUrl(String url) {
        if (url == null || url.isBlank()) {
            return ProviderType.OPENAI_COMPATIBLE.getDefaultBaseUrl();
        }
        String normalized = url.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        if (!normalized.endsWith("/v1")) {
            normalized = normalized + "/v1";
        }
        return normalized;
    }

    @Override
    public String name() {
        return "OpenAI";
    }

    @Override
    public String normalizeBaseUrl(String baseUrl) {
        return normalizeUrl(baseUrl);
    }

    @Override
    public void validateCredentials(String apiKey) {
        // Local OpenAI-compatible servers (e.g. Ollama) may not require an API key.
    }

    @Override
    public HttpRequest buildGenerateRequest(
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int maxTokens,
            String systemPrompt,
            String userPrompt,
            boolean allowStructuredOutput,
            Duration timeout
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("model", model);
        root.addProperty("temperature", temperature);
        root.addProperty("max_tokens", maxTokens);

        if (allowStructuredOutput) {
            JsonObject respFormat = new JsonObject();
            respFormat.addProperty("type", "json_object");
            root.add("response_format", respFormat);
        }

        JsonArray messages = new JsonArray();
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            JsonObject sys = new JsonObject();
            sys.addProperty("role", "system");
            sys.addProperty("content", systemPrompt);
            messages.add(sys);
        }

        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", userPrompt);
        messages.add(user);

        root.add("messages", messages);
        return buildPostRequest(baseUrl + "/chat/completions", apiKey, root.toString(), timeout);
    }

    @Override
    public boolean shouldRetryWithoutStructuredOutput(int statusCode, String responseBody) {
        if ((statusCode != 400 && statusCode != 422) || responseBody == null) {
            return false;
        }
        String lower = responseBody.toLowerCase(Locale.ROOT);
        return lower.contains("response_format") || lower.contains("json_object");
    }

    @Override
    public HttpRequest buildSummarizeRequest(
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int maxTokens,
            String summaryPrompt,
            Duration timeout
    ) {
        JsonObject root = new JsonObject();
        root.addProperty("model", model);
        root.addProperty("temperature", temperature);
        root.addProperty("max_tokens", maxTokens);

        JsonArray messages = new JsonArray();
        JsonObject user = new JsonObject();
        user.addProperty("role", "user");
        user.addProperty("content", summaryPrompt);
        messages.add(user);
        root.add("messages", messages);

        return buildPostRequest(baseUrl + "/chat/completions", apiKey, root.toString(), timeout);
    }

    @Override
    public HttpRequest buildScanModelsRequest(String baseUrl, String apiKey, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + "/models"))
                .timeout(timeout)
                .GET();
        if (apiKey != null && !apiKey.isEmpty()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        return builder.build();
    }

    @Override
    public String extractCompletionText(String responseBody) {
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        if (root.has("choices") && root.get("choices").isJsonArray()) {
            JsonArray choices = root.getAsJsonArray("choices");
            if (!choices.isEmpty()) {
                JsonObject first = choices.get(0).getAsJsonObject();
                if (first.has("message") && first.get("message").isJsonObject()) {
                    JsonObject msg = first.getAsJsonObject("message");
                    if (msg.has("content") && !msg.get("content").isJsonNull()) {
                        return msg.get("content").getAsString();
                    }
                }
            }
        }
        return "";
    }

    @Override
    public List<String> parseModels(String responseBody) {
        List<String> modelsList = new ArrayList<>();
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        if (root.has("data") && root.get("data").isJsonArray()) {
            for (JsonElement el : root.getAsJsonArray("data")) {
                if (el.isJsonObject() && el.getAsJsonObject().has("id")) {
                    modelsList.add(el.getAsJsonObject().get("id").getAsString());
                }
            }
        }
        Collections.sort(modelsList);
        return modelsList;
    }

    private static HttpRequest buildPostRequest(String url, String apiKey, String jsonBody, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        if (apiKey != null && !apiKey.isEmpty()) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        return builder.build();
    }
}
