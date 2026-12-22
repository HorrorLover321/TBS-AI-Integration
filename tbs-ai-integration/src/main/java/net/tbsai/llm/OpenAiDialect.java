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
        boolean strippedCompletions = false;
        if (normalized.endsWith("/chat/completions")) {
            normalized = normalized.substring(0, normalized.length() - "/chat/completions".length());
            while (normalized.endsWith("/")) {
                normalized = normalized.substring(0, normalized.length() - 1).trim();
            }
            strippedCompletions = true;
        }
        if (!strippedCompletions && hasEmptyPath(normalized)) {
            normalized = normalized + "/v1";
        }
        return normalized;
    }

    private static boolean hasEmptyPath(String url) {
        try {
            URI uri = URI.create(url);
            if (uri.getScheme() != null && uri.getRawAuthority() != null) {
                String path = uri.getPath();
                return path == null || path.isEmpty() || "/".equals(path);
            }
        } catch (IllegalArgumentException ignored) {
            // Preserve non-URI inputs verbatim
        }
        return false;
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
        JsonObject root = parseRootObject(responseBody);
        boolean hasChoices = root.has("choices") && root.get("choices").isJsonArray()
                && !root.getAsJsonArray("choices").isEmpty();
        if (!hasChoices) {
            if (root.has("error") && !root.get("error").isJsonNull()) {
                throw new IllegalStateException("OpenAI API error: " + extractErrorSummary(root.get("error")));
            }
            throw new IllegalStateException("OpenAI response missing 'choices'");
        }

        JsonElement firstEl = root.getAsJsonArray("choices").get(0);
        if (!firstEl.isJsonObject()) {
            throw new IllegalStateException("OpenAI response contains invalid choice entry");
        }
        JsonObject first = firstEl.getAsJsonObject();
        String finishReason = readOptionalString(first, "finish_reason");

        if (!first.has("message") || !first.get("message").isJsonObject()) {
            throw new IllegalStateException("OpenAI response choice missing 'message'");
        }
        JsonObject msg = first.getAsJsonObject("message");
        String content = extractMessageContent(msg);
        if (content != null && !content.isBlank()) {
            return content;
        }

        boolean hasReasoning = hasNonBlankString(msg, "reasoning") || hasNonBlankString(msg, "reasoning_content");
        if (hasReasoning && "length".equalsIgnoreCase(finishReason)) {
            throw new IllegalStateException(
                    "OpenAI response returned empty content (reasoning exhausted max_tokens; increase maxTokens or pick another model)"
            );
        }
        if (hasReasoning) {
            throw new IllegalStateException(
                    "OpenAI response returned reasoning without message content"
                            + (finishReason != null ? " (finish_reason=" + finishReason + ")" : "")
            );
        }
        throw new IllegalStateException(
                "OpenAI response returned empty or null message content"
                        + (finishReason != null ? " (finish_reason=" + finishReason + ")" : "")
        );
    }

    @Override
    public List<String> parseModels(String responseBody) {
        List<String> modelsList = new ArrayList<>();
        JsonObject root = parseRootObject(responseBody);
        if (!root.has("data") || !root.get("data").isJsonArray()) {
            if (root.has("error") && !root.get("error").isJsonNull()) {
                throw new IllegalStateException("OpenAI models API error: " + extractErrorSummary(root.get("error")));
            }
            return modelsList;
        }
        for (JsonElement el : root.getAsJsonArray("data")) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonElement idEl = el.getAsJsonObject().get("id");
            if (idEl != null && idEl.isJsonPrimitive() && idEl.getAsJsonPrimitive().isString()) {
                String id = idEl.getAsString().trim();
                if (!id.isEmpty()) {
                    modelsList.add(id);
                }
            }
        }
        Collections.sort(modelsList);
        return modelsList;
    }

    private static JsonObject parseRootObject(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new IllegalStateException("OpenAI returned an empty response body");
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(responseBody);
        } catch (RuntimeException e) {
            throw new IllegalStateException("OpenAI returned invalid JSON response", e);
        }
        if (!parsed.isJsonObject()) {
            throw new IllegalStateException("OpenAI returned non-object JSON response");
        }
        return parsed.getAsJsonObject();
    }

    private static String extractMessageContent(JsonObject msg) {
        JsonElement contentEl = msg.get("content");
        if (contentEl == null || contentEl.isJsonNull()) {
            return null;
        }
        if (contentEl.isJsonPrimitive() && contentEl.getAsJsonPrimitive().isString()) {
            return contentEl.getAsString();
        }
        if (contentEl.isJsonArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonElement part : contentEl.getAsJsonArray()) {
                if (part.isJsonObject()) {
                    String text = readOptionalString(part.getAsJsonObject(), "text");
                    if (text != null) {
                        sb.append(text);
                    }
                } else if (part.isJsonPrimitive() && part.getAsJsonPrimitive().isString()) {
                    sb.append(part.getAsString());
                }
            }
            return sb.toString();
        }
        return null;
    }

    private static boolean hasNonBlankString(JsonObject obj, String key) {
        String val = readOptionalString(obj, key);
        return val != null && !val.isBlank();
    }

    private static String readOptionalString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
        }
        return null;
    }

    private static String extractErrorSummary(JsonElement errorEl) {
        if (errorEl.isJsonObject()) {
            JsonObject errObj = errorEl.getAsJsonObject();
            String message = readOptionalString(errObj, "message");
            if (message != null && !message.isBlank()) {
                return message;
            }
        } else if (errorEl.isJsonPrimitive()) {
            return errorEl.getAsString();
        }
        return errorEl.toString();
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
