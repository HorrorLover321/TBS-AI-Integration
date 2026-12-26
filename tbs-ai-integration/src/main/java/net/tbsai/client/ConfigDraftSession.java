package net.tbsai.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.tbsai.config.ProviderType;
import net.tbsai.config.TbsAiConfig;
import net.tbsai.llm.LlmClient;
import net.tbsai.llm.LlmManager;
import net.tbsai.llm.OpenAiDialect;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Widget-free configuration draft and model-scan session module shared by
 * {@link TbsAiConfigScreen} and {@link ModelSelectScreen}.
 * Owns provider switching, custom-URL preservation, dirty/reset tracking,
 * single-source bound clamping, unsaved-key error redaction, and provider/URL-keyed model caching.
 */
public final class ConfigDraftSession {

    @FunctionalInterface
    public interface ClientFactory {
        LlmClient create(ProviderType provider, String apiKey, String baseUrl, String model, int maxTokens);
    }

    public enum ResettableField {
        MAX_TOKENS,
        ARTIFACT_MAX_TOKENS,
        EVENTS_ENABLED,
        EVENT_COOLDOWN_MINUTES,
        MAX_EVENTS_PER_HOUR,
        ARTIFACTS_ENABLED,
        ARTIFACT_COOLDOWN_MINUTES,
        MAX_ARTIFACTS_PER_HOUR,
        SYSTEM_PROMPT_OVERRIDE
    }

    public record ConfigValues(
            ProviderType provider,
            String apiKey,
            String baseUrl,
            String model,
            int maxTokens,
            int artifactMaxTokens,
            boolean eventsEnabled,
            int eventCooldownMinutes,
            int maxEventsPerHour,
            boolean artifactsEnabled,
            int artifactCooldownMinutes,
            int maxArtifactsPerHour,
            String systemPromptOverride
    ) {
        public static ConfigValues defaults() {
            return new ConfigValues(
                    TbsAiConfig.DEFAULT_PROVIDER,
                    TbsAiConfig.DEFAULT_API_KEY,
                    TbsAiConfig.DEFAULT_BASE_URL,
                    TbsAiConfig.DEFAULT_MODEL,
                    TbsAiConfig.DEFAULT_MAX_TOKENS,
                    TbsAiConfig.DEFAULT_ARTIFACT_MAX_TOKENS,
                    TbsAiConfig.DEFAULT_EVENTS_ENABLED,
                    TbsAiConfig.DEFAULT_EVENT_COOLDOWN_MINUTES,
                    TbsAiConfig.DEFAULT_MAX_EVENTS_PER_HOUR,
                    TbsAiConfig.DEFAULT_ARTIFACTS_ENABLED,
                    TbsAiConfig.DEFAULT_ARTIFACT_COOLDOWN_MINUTES,
                    TbsAiConfig.DEFAULT_MAX_ARTIFACTS_PER_HOUR,
                    TbsAiConfig.DEFAULT_SYSTEM_PROMPT_OVERRIDE
            );
        }

        public static ConfigValues readFromConfig() {
            return new ConfigValues(
                    TbsAiConfig.PROVIDER.get(),
                    TbsAiConfig.API_KEY.get(),
                    TbsAiConfig.BASE_URL.get(),
                    TbsAiConfig.MODEL.get(),
                    TbsAiConfig.MAX_TOKENS.get(),
                    TbsAiConfig.ARTIFACT_MAX_TOKENS.get(),
                    TbsAiConfig.EVENTS_ENABLED.get(),
                    TbsAiConfig.EVENT_COOLDOWN_MINUTES.get(),
                    TbsAiConfig.MAX_EVENTS_PER_HOUR.get(),
                    TbsAiConfig.ARTIFACTS_ENABLED.get(),
                    TbsAiConfig.ARTIFACT_COOLDOWN_MINUTES.get(),
                    TbsAiConfig.MAX_ARTIFACTS_PER_HOUR.get(),
                    TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.get()
            );
        }

        public void writeToConfigAndReload() {
            TbsAiConfig.PROVIDER.set(provider);
            TbsAiConfig.API_KEY.set(apiKey);
            TbsAiConfig.BASE_URL.set(baseUrl);
            TbsAiConfig.MODEL.set(model);
            TbsAiConfig.MAX_TOKENS.set(maxTokens);
            TbsAiConfig.ARTIFACT_MAX_TOKENS.set(artifactMaxTokens);
            TbsAiConfig.EVENTS_ENABLED.set(eventsEnabled);
            TbsAiConfig.EVENT_COOLDOWN_MINUTES.set(eventCooldownMinutes);
            TbsAiConfig.MAX_EVENTS_PER_HOUR.set(maxEventsPerHour);
            TbsAiConfig.ARTIFACTS_ENABLED.set(artifactsEnabled);
            TbsAiConfig.ARTIFACT_COOLDOWN_MINUTES.set(artifactCooldownMinutes);
            TbsAiConfig.MAX_ARTIFACTS_PER_HOUR.set(maxArtifactsPerHour);
            TbsAiConfig.SYSTEM_PROMPT_OVERRIDE.set(systemPromptOverride);
            TbsAiConfig.SPEC.save();
            LlmManager.recreateClient();
        }
    }

    public record ScanCacheKey(ProviderType provider, String normalizedBaseUrl) {
    }

    public record ProbeResult(boolean success, int httpStatusCode, long latencyMs, String errorMessage) {
    }

    public record ScanResult(boolean success, List<String> models, boolean autoFilledModel, String errorMessage) {
    }

    /**
     * Provider- and URL-scoped model cache with in-flight request deduplication.
     */
    public static final class ModelScanCache {
        private final Map<ScanCacheKey, List<String>> cachedModels = new ConcurrentHashMap<>();
        private CompletableFuture<List<String>> inFlightScan = null;
        private ScanCacheKey inFlightKey = null;
        private String inFlightApiKey = null;

        public List<String> get(ScanCacheKey key) {
            return cachedModels.getOrDefault(key, Collections.emptyList());
        }

        public void put(ScanCacheKey key, List<String> models) {
            cachedModels.put(key, List.copyOf(models));
        }

        public synchronized CompletableFuture<List<String>> startOrJoin(
                ScanCacheKey key,
                Supplier<CompletableFuture<List<String>>> launcher
        ) {
            return startOrJoin(key, "", launcher);
        }

        public synchronized CompletableFuture<List<String>> startOrJoin(
                ScanCacheKey key,
                String apiKey,
                Supplier<CompletableFuture<List<String>>> launcher
        ) {
            String normalizedKey = apiKey != null ? apiKey.trim() : "";
            if (inFlightScan != null && !inFlightScan.isDone()
                    && Objects.equals(inFlightKey, key)
                    && Objects.equals(inFlightApiKey, normalizedKey)) {
                return inFlightScan;
            }
            CompletableFuture<List<String>> future = launcher.get();
            inFlightScan = future;
            inFlightKey = key;
            inFlightApiKey = normalizedKey;
            future.whenComplete((ignoredModels, ignoredErr) -> clearIfCurrent(future));
            return future;
        }

        private synchronized void clearIfCurrent(CompletableFuture<List<String>> completed) {
            if (inFlightScan == completed) {
                inFlightScan = null;
                inFlightKey = null;
                inFlightApiKey = null;
            }
        }
    }

    private static final ModelScanCache SHARED_MODEL_CACHE = new ModelScanCache();

    private final ClientFactory clientFactory;
    private final ModelScanCache modelScanCache;

    private ProviderType selectedProvider;
    private boolean showApiKey = false;
    private String apiKey;
    private String baseUrl;
    private String customBaseUrl;
    private String model;
    private String maxTokensText;
    private String artifactMaxTokensText;
    private boolean eventsEnabled;
    private String eventCooldownText;
    private String maxEventsPerHourText;
    private boolean artifactsEnabled;
    private String artifactCooldownText;
    private String maxArtifactsPerHourText;
    private String systemPromptOverride;

    public static ConfigDraftSession fromActiveConfig() {
        return new ConfigDraftSession(ConfigValues.readFromConfig(), LlmManager::createClient, SHARED_MODEL_CACHE);
    }

    public ConfigDraftSession(ConfigValues initial, ClientFactory clientFactory, ModelScanCache modelScanCache) {
        Objects.requireNonNull(initial, "initial");
        this.clientFactory = Objects.requireNonNull(clientFactory, "clientFactory");
        this.modelScanCache = Objects.requireNonNull(modelScanCache, "modelScanCache");

        this.selectedProvider = initial.provider() != null ? initial.provider() : TbsAiConfig.DEFAULT_PROVIDER;
        this.apiKey = nonNull(initial.apiKey());
        this.customBaseUrl = nonNull(initial.baseUrl());
        this.baseUrl = this.selectedProvider.isCustomBaseUrl()
                ? this.customBaseUrl
                : this.selectedProvider.getDefaultBaseUrl();
        this.model = nonNull(initial.model());
        this.maxTokensText = String.valueOf(initial.maxTokens());
        this.artifactMaxTokensText = String.valueOf(initial.artifactMaxTokens());
        this.eventsEnabled = initial.eventsEnabled();
        this.eventCooldownText = String.valueOf(initial.eventCooldownMinutes());
        this.maxEventsPerHourText = String.valueOf(initial.maxEventsPerHour());
        this.artifactsEnabled = initial.artifactsEnabled();
        this.artifactCooldownText = String.valueOf(initial.artifactCooldownMinutes());
        this.maxArtifactsPerHourText = String.valueOf(initial.maxArtifactsPerHour());
        this.systemPromptOverride = nonNull(initial.systemPromptOverride());
    }

    public ProviderType getSelectedProvider() {
        return selectedProvider;
    }

    public void selectProvider(ProviderType nextProvider) {
        if (nextProvider == null || nextProvider == selectedProvider) {
            return;
        }
        ProviderType previous = selectedProvider;
        if (previous.isCustomBaseUrl()) {
            customBaseUrl = baseUrl;
        }
        selectedProvider = nextProvider;
        baseUrl = nextProvider.isCustomBaseUrl() ? customBaseUrl : nextProvider.getDefaultBaseUrl();

        String trimmedModel = model.trim();
        if (trimmedModel.isEmpty() || trimmedModel.equals(previous.getDefaultModel())) {
            model = nextProvider.getDefaultModel();
        }
    }

    public boolean isBaseUrlEditable() {
        return selectedProvider.isCustomBaseUrl();
    }

    public boolean isShowApiKey() {
        return showApiKey;
    }

    public void toggleShowApiKey() {
        showApiKey = !showApiKey;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = nonNull(apiKey);
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = nonNull(baseUrl);
        if (selectedProvider.isCustomBaseUrl()) {
            this.customBaseUrl = this.baseUrl;
        }
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = nonNull(model);
    }

    public void pickModel(String pickedModel) {
        this.model = nonNull(pickedModel);
    }

    public String getTextValue(ResettableField field) {
        return switch (field) {
            case MAX_TOKENS -> maxTokensText;
            case ARTIFACT_MAX_TOKENS -> artifactMaxTokensText;
            case EVENT_COOLDOWN_MINUTES -> eventCooldownText;
            case MAX_EVENTS_PER_HOUR -> maxEventsPerHourText;
            case ARTIFACT_COOLDOWN_MINUTES -> artifactCooldownText;
            case MAX_ARTIFACTS_PER_HOUR -> maxArtifactsPerHourText;
            case SYSTEM_PROMPT_OVERRIDE -> systemPromptOverride;
            default -> throw new IllegalArgumentException("Not a text field: " + field);
        };
    }

    public void setTextValue(ResettableField field, String value) {
        String safe = nonNull(value);
        switch (field) {
            case MAX_TOKENS -> maxTokensText = safe;
            case ARTIFACT_MAX_TOKENS -> artifactMaxTokensText = safe;
            case EVENT_COOLDOWN_MINUTES -> eventCooldownText = safe;
            case MAX_EVENTS_PER_HOUR -> maxEventsPerHourText = safe;
            case ARTIFACT_COOLDOWN_MINUTES -> artifactCooldownText = safe;
            case MAX_ARTIFACTS_PER_HOUR -> maxArtifactsPerHourText = safe;
            case SYSTEM_PROMPT_OVERRIDE -> systemPromptOverride = safe;
            default -> throw new IllegalArgumentException("Not a text field: " + field);
        }
    }

    public boolean getBooleanValue(ResettableField field) {
        return switch (field) {
            case EVENTS_ENABLED -> eventsEnabled;
            case ARTIFACTS_ENABLED -> artifactsEnabled;
            default -> throw new IllegalArgumentException("Not a boolean field: " + field);
        };
    }

    public void setBooleanValue(ResettableField field, boolean value) {
        switch (field) {
            case EVENTS_ENABLED -> eventsEnabled = value;
            case ARTIFACTS_ENABLED -> artifactsEnabled = value;
            default -> throw new IllegalArgumentException("Not a boolean field: " + field);
        }
    }

    public boolean getBooleanDefault(ResettableField field) {
        return switch (field) {
            case EVENTS_ENABLED -> TbsAiConfig.DEFAULT_EVENTS_ENABLED;
            case ARTIFACTS_ENABLED -> TbsAiConfig.DEFAULT_ARTIFACTS_ENABLED;
            default -> throw new IllegalArgumentException("Not a boolean field: " + field);
        };
    }

    public String getTextDefault(ResettableField field) {
        return switch (field) {
            case MAX_TOKENS -> String.valueOf(TbsAiConfig.DEFAULT_MAX_TOKENS);
            case ARTIFACT_MAX_TOKENS -> String.valueOf(TbsAiConfig.DEFAULT_ARTIFACT_MAX_TOKENS);
            case EVENT_COOLDOWN_MINUTES -> String.valueOf(TbsAiConfig.DEFAULT_EVENT_COOLDOWN_MINUTES);
            case MAX_EVENTS_PER_HOUR -> String.valueOf(TbsAiConfig.DEFAULT_MAX_EVENTS_PER_HOUR);
            case ARTIFACT_COOLDOWN_MINUTES -> String.valueOf(TbsAiConfig.DEFAULT_ARTIFACT_COOLDOWN_MINUTES);
            case MAX_ARTIFACTS_PER_HOUR -> String.valueOf(TbsAiConfig.DEFAULT_MAX_ARTIFACTS_PER_HOUR);
            case SYSTEM_PROMPT_OVERRIDE -> TbsAiConfig.DEFAULT_SYSTEM_PROMPT_OVERRIDE;
            default -> throw new IllegalArgumentException("Not a text field: " + field);
        };
    }

    public boolean isAtDefault(ResettableField field) {
        return switch (field) {
            case MAX_TOKENS -> isIntEqual(maxTokensText, TbsAiConfig.DEFAULT_MAX_TOKENS);
            case ARTIFACT_MAX_TOKENS -> isIntEqual(artifactMaxTokensText, TbsAiConfig.DEFAULT_ARTIFACT_MAX_TOKENS);
            case EVENTS_ENABLED -> eventsEnabled == TbsAiConfig.DEFAULT_EVENTS_ENABLED;
            case EVENT_COOLDOWN_MINUTES -> isIntEqual(eventCooldownText, TbsAiConfig.DEFAULT_EVENT_COOLDOWN_MINUTES);
            case MAX_EVENTS_PER_HOUR -> isIntEqual(maxEventsPerHourText, TbsAiConfig.DEFAULT_MAX_EVENTS_PER_HOUR);
            case ARTIFACTS_ENABLED -> artifactsEnabled == TbsAiConfig.DEFAULT_ARTIFACTS_ENABLED;
            case ARTIFACT_COOLDOWN_MINUTES -> isIntEqual(artifactCooldownText, TbsAiConfig.DEFAULT_ARTIFACT_COOLDOWN_MINUTES);
            case MAX_ARTIFACTS_PER_HOUR -> isIntEqual(maxArtifactsPerHourText, TbsAiConfig.DEFAULT_MAX_ARTIFACTS_PER_HOUR);
            case SYSTEM_PROMPT_OVERRIDE -> systemPromptOverride.trim().equals(TbsAiConfig.DEFAULT_SYSTEM_PROMPT_OVERRIDE);
        };
    }

    public boolean hasAnyModifiedResettable() {
        for (ResettableField field : ResettableField.values()) {
            if (!isAtDefault(field)) {
                return true;
            }
        }
        return false;
    }

    public void resetField(ResettableField field) {
        switch (field) {
            case MAX_TOKENS -> maxTokensText = String.valueOf(TbsAiConfig.DEFAULT_MAX_TOKENS);
            case ARTIFACT_MAX_TOKENS -> artifactMaxTokensText = String.valueOf(TbsAiConfig.DEFAULT_ARTIFACT_MAX_TOKENS);
            case EVENTS_ENABLED -> eventsEnabled = TbsAiConfig.DEFAULT_EVENTS_ENABLED;
            case EVENT_COOLDOWN_MINUTES -> eventCooldownText = String.valueOf(TbsAiConfig.DEFAULT_EVENT_COOLDOWN_MINUTES);
            case MAX_EVENTS_PER_HOUR -> maxEventsPerHourText = String.valueOf(TbsAiConfig.DEFAULT_MAX_EVENTS_PER_HOUR);
            case ARTIFACTS_ENABLED -> artifactsEnabled = TbsAiConfig.DEFAULT_ARTIFACTS_ENABLED;
            case ARTIFACT_COOLDOWN_MINUTES -> artifactCooldownText = String.valueOf(TbsAiConfig.DEFAULT_ARTIFACT_COOLDOWN_MINUTES);
            case MAX_ARTIFACTS_PER_HOUR -> maxArtifactsPerHourText = String.valueOf(TbsAiConfig.DEFAULT_MAX_ARTIFACTS_PER_HOUR);
            case SYSTEM_PROMPT_OVERRIDE -> systemPromptOverride = TbsAiConfig.DEFAULT_SYSTEM_PROMPT_OVERRIDE;
        }
    }

    public void resetAllResettables() {
        for (ResettableField field : ResettableField.values()) {
            resetField(field);
        }
    }

    /**
     * Parses and clamps valid draft fields against {@link TbsAiConfig} bounds while quietly
     * preserving previously saved values for unparseable numeric inputs.
     */
    public ConfigValues buildCommittedValues(ConfigValues currentSaved) {
        String effectiveBaseUrl = (selectedProvider.isCustomBaseUrl()
                ? baseUrl
                : selectedProvider.getDefaultBaseUrl()).trim();

        int tokens = parseIntOrFallback(maxTokensText, currentSaved.maxTokens());
        if (isValidInt(maxTokensText)) {
            tokens = TbsAiConfig.clampMaxTokens(tokens);
        }

        int artifactTokens = parseIntOrFallback(artifactMaxTokensText, currentSaved.artifactMaxTokens());
        if (isValidInt(artifactMaxTokensText)) {
            artifactTokens = TbsAiConfig.clampArtifactMaxTokens(artifactTokens);
        }

        int cooldown = parseIntOrFallback(eventCooldownText, currentSaved.eventCooldownMinutes());
        if (isValidInt(eventCooldownText)) {
            cooldown = TbsAiConfig.clampEventCooldownMinutes(cooldown);
        }

        int maxPerHour = parseIntOrFallback(maxEventsPerHourText, currentSaved.maxEventsPerHour());
        if (isValidInt(maxEventsPerHourText)) {
            maxPerHour = TbsAiConfig.clampMaxEventsPerHour(maxPerHour);
        }

        int artifactCooldown = parseIntOrFallback(artifactCooldownText, currentSaved.artifactCooldownMinutes());
        if (isValidInt(artifactCooldownText)) {
            artifactCooldown = TbsAiConfig.clampArtifactCooldownMinutes(artifactCooldown);
        }

        int maxArtifactsPerHour = parseIntOrFallback(maxArtifactsPerHourText, currentSaved.maxArtifactsPerHour());
        if (isValidInt(maxArtifactsPerHourText)) {
            maxArtifactsPerHour = TbsAiConfig.clampMaxArtifactsPerHour(maxArtifactsPerHour);
        }

        return new ConfigValues(
                selectedProvider,
                apiKey.trim(),
                effectiveBaseUrl,
                model.trim(),
                tokens,
                artifactTokens,
                eventsEnabled,
                cooldown,
                maxPerHour,
                artifactsEnabled,
                artifactCooldown,
                maxArtifactsPerHour,
                systemPromptOverride.trim()
        );
    }

    public void saveToConfig() {
        ConfigValues committed = buildCommittedValues(ConfigValues.readFromConfig());
        committed.writeToConfigAndReload();
    }

    public String sanitizeError(String rawMessage, String... additionalSecrets) {
        String redacted;
        if (additionalSecrets == null || additionalSecrets.length == 0) {
            redacted = TbsAiConfig.sanitize(rawMessage, apiKey);
        } else {
            String[] allSecrets = new String[additionalSecrets.length + 1];
            allSecrets[0] = apiKey;
            System.arraycopy(additionalSecrets, 0, allSecrets, 1, additionalSecrets.length);
            redacted = TbsAiConfig.sanitize(rawMessage, allSecrets);
        }
        return formatErrorForDisplay(redacted);
    }

    /**
     * Converts raw HTTP/JSON exception messages into a concise single-line string safe for
     * Minecraft's font renderer (no raw LF/CR/TAB glyphs or verbose JSON envelopes).
     */
    public static String formatErrorForDisplay(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        String extracted = extractJsonErrorDetail(text);
        return normalizeSingleLine(extracted);
    }

    /**
     * Replaces ASCII control characters (including CR/LF/TAB) with spaces and collapses
     * runs of whitespace so Minecraft does not render missing-glyph boxes like [LF].
     */
    public static String normalizeSingleLine(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        boolean prevSpace = true;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean isSpace = c < 0x20 || c == 0x7F || Character.isWhitespace(c);
            if (isSpace) {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
            } else {
                sb.append(c);
                prevSpace = false;
            }
        }
        int len = sb.length();
        if (len > 0 && sb.charAt(len - 1) == ' ') {
            sb.setLength(len - 1);
        }
        return sb.toString();
    }

    private static String extractJsonErrorDetail(String text) {
        int braceIdx = text.indexOf('{');
        if (braceIdx < 0) {
            return text;
        }
        String jsonCandidate = text.substring(braceIdx).trim();
        try {
            JsonElement parsed = JsonParser.parseString(jsonCandidate);
            if (!parsed.isJsonObject()) {
                return text;
            }
            String detail = readErrorMessageFromJson(parsed.getAsJsonObject());
            if (detail == null || detail.isBlank()) {
                return text;
            }
            String prefix = text.substring(0, braceIdx).trim();
            return prefix.isEmpty() ? detail : prefix + " " + detail;
        } catch (RuntimeException ignored) {
            return text;
        }
    }

    private static String readErrorMessageFromJson(JsonObject root) {
        JsonElement errorEl = root.get("error");
        if (errorEl != null) {
            if (errorEl.isJsonObject()) {
                JsonObject errObj = errorEl.getAsJsonObject();
                String nested = readStringField(errObj, "message");
                if (nested != null) {
                    return nested;
                }
                nested = readStringField(errObj, "detail");
                if (nested != null) {
                    return nested;
                }
                nested = readStringField(errObj, "status");
                if (nested != null) {
                    return nested;
                }
            } else if (errorEl.isJsonPrimitive() && errorEl.getAsJsonPrimitive().isString()) {
                String value = errorEl.getAsString();
                if (!value.isBlank()) {
                    return value;
                }
            }
        }
        String msg = readStringField(root, "message");
        if (msg != null) {
            return msg;
        }
        return readStringField(root, "detail");
    }

    private static String readStringField(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String value = el.getAsString();
            if (!value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    public CompletableFuture<ProbeResult> testConnection() {
        int tokens = isValidInt(maxTokensText)
                ? TbsAiConfig.clampMaxTokens(Integer.parseInt(maxTokensText.trim()))
                : TbsAiConfig.DEFAULT_MAX_TOKENS;

        String keySnapshot = apiKey.trim();
        LlmClient testClient = clientFactory.create(
                selectedProvider,
                keySnapshot,
                baseUrl.trim(),
                model.trim(),
                tokens
        );

        return testClient.testConnection().handle((resp, err) -> {
            if (err != null) {
                return new ProbeResult(false, 0, 0L, sanitizeError(unwrapMessage(err), keySnapshot));
            }
            return new ProbeResult(true, resp.httpStatusCode(), resp.latencyMs(), "");
        });
    }

    public ScanCacheKey currentScanCacheKey() {
        String normalizedUrl = selectedProvider.isCustomBaseUrl()
                ? OpenAiDialect.normalizeUrl(baseUrl)
                : selectedProvider.getDefaultBaseUrl();
        return new ScanCacheKey(selectedProvider, normalizedUrl);
    }

    public List<String> getCachedModels() {
        return modelScanCache.get(currentScanCacheKey());
    }

    public CompletableFuture<ScanResult> scanModels() {
        ScanCacheKey originatingKey = currentScanCacheKey();
        ProviderType providerSnapshot = selectedProvider;
        String keySnapshot = apiKey.trim();
        String baseUrlSnapshot = baseUrl.trim();
        String modelSnapshot = model.trim();

        CompletableFuture<List<String>> scanFuture = modelScanCache.startOrJoin(
                originatingKey,
                keySnapshot,
                () -> clientFactory.create(
                        providerSnapshot,
                        keySnapshot,
                        baseUrlSnapshot,
                        modelSnapshot,
                        TbsAiConfig.DEFAULT_MAX_TOKENS
                ).scanModels()
        );

        return scanFuture.handle((models, err) -> {
            if (err != null) {
                return new ScanResult(false, List.of(), false, sanitizeError(unwrapMessage(err), keySnapshot));
            }
            List<String> safeModels = models != null ? List.copyOf(models) : List.of();
            modelScanCache.put(originatingKey, safeModels);

            // Auto-fill only if the user has not switched provider/URL and the model field is still blank
            boolean autoFilled = false;
            if (!safeModels.isEmpty() && currentScanCacheKey().equals(originatingKey) && model.isBlank()) {
                model = safeModels.get(0);
                autoFilled = true;
            }
            return new ScanResult(true, safeModels, autoFilled, "");
        });
    }

    private static String unwrapMessage(Throwable err) {
        Throwable cause = (err instanceof CompletionException && err.getCause() != null)
                ? err.getCause()
                : err;
        String msg = cause.getMessage();
        return (msg != null && !msg.isBlank()) ? msg : cause.getClass().getSimpleName();
    }

    private static String nonNull(String s) {
        return s != null ? s : "";
    }

    private static boolean isValidInt(String text) {
        if (text == null) {
            return false;
        }
        try {
            Integer.parseInt(text.trim());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static int parseIntOrFallback(String text, int fallback) {
        if (text == null) {
            return fallback;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean isIntEqual(String text, int target) {
        try {
            return Integer.parseInt(text.trim()) == target;
        } catch (Exception e) {
            return false;
        }
    }
}
