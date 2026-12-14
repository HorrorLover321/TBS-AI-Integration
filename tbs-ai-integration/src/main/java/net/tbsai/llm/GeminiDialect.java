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
        root.add("generationConfig", genConfig);

        return buildGeneratePostRequest(baseUrl, apiKey, model, root.toString(), timeout);
    }

    @Override
    public boolean shouldRetryWithoutStructuredOutput(int statusCode, String responseBody) {
        return false;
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
        root.add("contents", buildSingleUserContents(summaryPrompt));

        JsonObject genConfig = new JsonObject();
        genConfig.addProperty("temperature", temperature);
        genConfig.addProperty("maxOutputTokens", maxTokens);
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
        JsonObject root = JsonParser.parseString(responseBody).getAsJsonObject();
        if (root.has("candidates") && root.get("candidates").isJsonArray()) {
            JsonArray candidates = root.getAsJsonArray("candidates");
            if (!candidates.isEmpty()) {
                JsonObject first = candidates.get(0).getAsJsonObject();
                if (first.has("content") && first.get("content").isJsonObject()) {
                    JsonObject content = first.getAsJsonObject("content");
                    if (content.has("parts") && content.get("parts").isJsonArray()) {
                        StringBuilder sb = new StringBuilder();
                        for (JsonElement p : content.getAsJsonArray("parts")) {
                            if (p.isJsonObject() && p.getAsJsonObject().has("text")) {
                                sb.append(p.getAsJsonObject().get("text").getAsString());
                            }
                        }
                        return sb.toString();
                    }
                }
            }
        }
        return "";
    }

    @Override
    public List<String> parseModels(String responseBody) {
        List<String> modelsList = new ArrayList<>();
        JsonObject obj = JsonParser.parseString(responseBody).getAsJsonObject();
        if (obj.has("models") && obj.get("models").isJsonArray()) {
            for (JsonElement item : obj.getAsJsonArray("models")) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject m = item.getAsJsonObject();
                boolean canGenerate = false;
                if (m.has("supportedGenerationMethods") && m.get("supportedGenerationMethods").isJsonArray()) {
                    for (JsonElement method : m.getAsJsonArray("supportedGenerationMethods")) {
                        if ("generateContent".equals(method.getAsString())) {
                            canGenerate = true;
                            break;
                        }
                    }
                }
                if (canGenerate && m.has("name")) {
                    String name = m.get("name").getAsString();
                    if (name.startsWith("models/")) {
                        name = name.substring("models/".length());
                    }
                    modelsList.add(name);
                }
            }
        }
        Collections.sort(modelsList);
        return modelsList;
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
