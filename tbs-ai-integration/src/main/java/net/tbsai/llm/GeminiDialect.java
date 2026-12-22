package net.tbsai.llm;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.tbsai.config.ProviderType;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Wire-protocol adapter for Google AI Studio (Gemini) generateContent endpoints.
 */
public final class GeminiDialect implements ProviderDialect {
    public static final GeminiDialect INSTANCE = new GeminiDialect();

    private GeminiDialect() {
    }

    @Override
    public String name() {
        return "Gemini";
    }

    @Override
    public String normalizeBaseUrl(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return ProviderType.GEMINI.getDefaultBaseUrl();
        }
        String normalized = baseUrl.trim();
        while (normalized.endsWith("/")) {
            normalized = normalized.substring(0, normalized.length() - 1).trim();
        }
        return normalized;
    }

    @Override
    public void validateCredentials(String apiKey) {
        if (apiKey == null || apiKey.isEmpty()) {
            throw new IllegalStateException("Gemini API key is not configured");
        }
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
        return buildGenerateRequest(
                baseUrl, apiKey, model, temperature, maxTokens, systemPrompt, userPrompt, allowStructuredOutput, true, timeout
        );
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
            boolean allowThinkingConfig,
            Duration timeout
    ) {
        JsonObject root = new JsonObject();

        if (systemPrompt != null && !systemPrompt.isBlank()) {
            JsonObject sysInst = new JsonObject();
            JsonArray sysParts = new JsonArray();
            JsonObject part = new JsonObject();
            part.addProperty("text", systemPrompt);
            sysParts.add(part);
            sysInst.add("parts", sysParts);
            root.add("system_instruction", sysInst);
        }

        root.add("contents", buildSingleUserContents(userPrompt));

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", temperature);
        genConfig.addProperty("maxOutputTokens", maxTokens);
        if (allowStructuredOutput) {
            genConfig.addProperty("responseMimeType", "application/json");
        }
        if (allowThinkingConfig) {
            JsonObject thinkingConfig = buildThinkingConfig(model);
            if (thinkingConfig != null) {
                genConfig.add("thinkingConfig", thinkingConfig);
            }
        }
        root.add("generationConfig", genConfig);

        return buildGeneratePostRequest(baseUrl, apiKey, model, root.toString(), timeout);
    }

    @Override
    public boolean shouldRetryWithoutStructuredOutput(int statusCode, String responseBody) {
        return false;
    }

    @Override
    public boolean shouldRetryWithoutThinkingConfig(int statusCode, String responseBody) {
        if ((statusCode != 400 && statusCode != 422) || responseBody == null) {
            return false;
        }
        return responseBody.toLowerCase(Locale.ROOT).contains("thinking");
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
        return buildSummarizeRequest(baseUrl, apiKey, model, temperature, maxTokens, summaryPrompt, true, timeout);
    }

    @Override
    public HttpRequest buildSummarizeRequest(
            String baseUrl,
            String apiKey,
            String model,
            double temperature,
            int maxTokens,
            String summaryPrompt,
            boolean allowThinkingConfig,
            Duration timeout
    ) {
        JsonObject root = new JsonObject();
        root.add("contents", buildSingleUserContents(summaryPrompt));

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", temperature);
        genConfig.addProperty("maxOutputTokens", maxTokens);
        if (allowThinkingConfig) {
            JsonObject thinkingConfig = buildThinkingConfig(model);
            if (thinkingConfig != null) {
                genConfig.add("thinkingConfig", thinkingConfig);
            }
        }
        root.add("generationConfig", genConfig);

        return buildGeneratePostRequest(baseUrl, apiKey, model, root.toString(), timeout);
    }

    @Override
    public HttpRequest buildScanModelsRequest(String baseUrl, String apiKey, Duration timeout) {
        String url = baseUrl + "/models?key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8) + "&pageSize=1000";
        return HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(timeout)
                .GET()
                .build();
    }

    @Override
    public String extractCompletionText(String responseBody) {
        JsonObject root = parseRootObject(responseBody);
        boolean hasCandidates = root.has("candidates") && root.get("candidates").isJsonArray()
                && !root.getAsJsonArray("candidates").isEmpty();
        if (!hasCandidates) {
            if (root.has("error") && !root.get("error").isJsonNull()) {
                throw new IllegalStateException("Gemini API error: " + extractErrorSummary(root.get("error")));
            }
            String blockReason = extractBlockReason(root);
            throw new IllegalStateException(
                    "Gemini response missing 'candidates'" + (blockReason != null ? " (blockReason=" + blockReason + ")" : "")
            );
        }

        JsonElement firstEl = root.getAsJsonArray("candidates").get(0);
        if (!firstEl.isJsonObject()) {
            throw new IllegalStateException("Gemini response contains invalid candidate entry");
        }
        JsonObject first = firstEl.getAsJsonObject();
        String finishReason = readOptionalString(first, "finishReason");

        if (first.has("content") && first.get("content").isJsonObject()) {
            JsonObject content = first.getAsJsonObject("content");
            if (content.has("parts") && content.get("parts").isJsonArray()) {
                StringBuilder sb = new StringBuilder();
                for (JsonElement p : content.getAsJsonArray("parts")) {
                    if (!p.isJsonObject()) {
                        continue;
                    }
                    JsonObject part = p.getAsJsonObject();
                    if (isThoughtPart(part)) {
                        continue;
                    }
                    JsonElement textEl = part.get("text");
                    if (textEl != null && !textEl.isJsonNull() && textEl.isJsonPrimitive()
                            && textEl.getAsJsonPrimitive().isString()) {
                        sb.append(textEl.getAsString());
                    }
                }
                String extracted = sb.toString();
                if (!extracted.isBlank()) {
                    return extracted;
                }
            }
        }

        throw new IllegalStateException(
                "Gemini response returned empty content"
                        + (finishReason != null ? " (finishReason=" + finishReason + ")" : "")
        );
    }

    @Override
    public List<String> parseModels(String responseBody) {
        List<String> modelsList = new ArrayList<>();
        JsonObject obj = parseRootObject(responseBody);
        if (!obj.has("models") || !obj.get("models").isJsonArray()) {
            if (obj.has("error") && !obj.get("error").isJsonNull()) {
                throw new IllegalStateException("Gemini models API error: " + extractErrorSummary(obj.get("error")));
            }
            return modelsList;
        }
        for (JsonElement item : obj.getAsJsonArray("models")) {
            if (!item.isJsonObject()) {
                continue;
            }
            JsonObject m = item.getAsJsonObject();
            boolean canGenerate = false;
            if (m.has("supportedGenerationMethods") && m.get("supportedGenerationMethods").isJsonArray()) {
                for (JsonElement method : m.getAsJsonArray("supportedGenerationMethods")) {
                    if (method != null && method.isJsonPrimitive() && method.getAsJsonPrimitive().isString()
                            && "generateContent".equals(method.getAsString())) {
                        canGenerate = true;
                        break;
                    }
                }
            }
            JsonElement nameEl = m.get("name");
            if (canGenerate && nameEl != null && nameEl.isJsonPrimitive() && nameEl.getAsJsonPrimitive().isString()) {
                String name = nameEl.getAsString().trim();
                if (name.startsWith("models/")) {
                    name = name.substring("models/".length());
                }
                if (!name.isEmpty()) {
                    modelsList.add(name);
                }
            }
        }
        Collections.sort(modelsList);
        return modelsList;
    }

    private static JsonObject buildThinkingConfig(String model) {
        if (model == null) {
            return null;
        }
        String normalized = model.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("models/")) {
            normalized = normalized.substring("models/".length());
        }
        if (normalized.startsWith("gemini-2.5")) {
            JsonObject thinking = new JsonObject();
            thinking.addProperty("thinkingBudget", normalized.contains("pro") ? 128 : 0);
            return thinking;
        }
        if (isGemini3OrNewer(normalized)) {
            JsonObject thinking = new JsonObject();
            String level = (normalized.contains("flash") || normalized.contains("lite")) ? "MINIMAL" : "LOW";
            thinking.addProperty("thinkingLevel", level);
            return thinking;
        }
        return null;
    }

    private static boolean isGemini3OrNewer(String normalizedModel) {
        if (!normalizedModel.startsWith("gemini-")) {
            return false;
        }
        int start = "gemini-".length();
        int end = start;
        while (end < normalizedModel.length() && Character.isDigit(normalizedModel.charAt(end))) {
            end++;
        }
        if (end == start) {
            return false;
        }
        try {
            int major = Integer.parseInt(normalizedModel.substring(start, end));
            return major >= 3;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isThoughtPart(JsonObject part) {
        JsonElement thoughtEl = part.get("thought");
        return thoughtEl != null
                && thoughtEl.isJsonPrimitive()
                && thoughtEl.getAsJsonPrimitive().isBoolean()
                && thoughtEl.getAsBoolean();
    }

    private static JsonObject parseRootObject(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            throw new IllegalStateException("Gemini returned an empty response body");
        }
        JsonElement parsed;
        try {
            parsed = JsonParser.parseString(responseBody);
        } catch (RuntimeException e) {
            throw new IllegalStateException("Gemini returned invalid JSON response", e);
        }
        if (!parsed.isJsonObject()) {
            throw new IllegalStateException("Gemini returned non-object JSON response");
        }
        return parsed.getAsJsonObject();
    }

    private static String extractBlockReason(JsonObject root) {
        if (root.has("promptFeedback") && root.get("promptFeedback").isJsonObject()) {
            return readOptionalString(root.getAsJsonObject("promptFeedback"), "blockReason");
        }
        return null;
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

    private static JsonArray buildSingleUserContents(String text) {
        JsonArray contents = new JsonArray();
        JsonObject userMsg = new JsonObject();
        JsonArray userParts = new JsonArray();
        JsonObject userPart = new JsonObject();
        userPart.addProperty("text", text);
        userParts.add(userPart);
        userMsg.add("parts", userParts);
        contents.add(userMsg);
        return contents;
    }

    private static HttpRequest buildGeneratePostRequest(
            String baseUrl,
            String apiKey,
            String model,
            String jsonBody,
            Duration timeout
    ) {
        String url = baseUrl + "/models/" + URLEncoder.encode(model, StandardCharsets.UTF_8)
                + ":generateContent?key=" + URLEncoder.encode(apiKey, StandardCharsets.UTF_8);
        return HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8))
                .build();
    }
}
