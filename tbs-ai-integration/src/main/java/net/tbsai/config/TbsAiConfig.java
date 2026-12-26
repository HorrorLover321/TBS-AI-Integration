package net.tbsai.config;

import net.neoforged.neoforge.common.ModConfigSpec;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TbsAiConfig {
    // Single source of truth for defaults and clamping bounds
    public static final ProviderType DEFAULT_PROVIDER = ProviderType.GEMINI;
    public static final String DEFAULT_API_KEY = "";
    public static final String DEFAULT_BASE_URL = ProviderType.OPENAI_COMPATIBLE.getDefaultBaseUrl();
    public static final String DEFAULT_MODEL = ProviderType.GEMINI.getDefaultModel();

    public static final int DEFAULT_MAX_TOKENS = 300;
    public static final int MIN_MAX_TOKENS = 64;
    public static final int MAX_MAX_TOKENS = 1024;

    public static final int DEFAULT_ARTIFACT_MAX_TOKENS = 800;
    public static final int MIN_ARTIFACT_MAX_TOKENS = 256;
    public static final int MAX_ARTIFACT_MAX_TOKENS = 4096;

    public static final boolean DEFAULT_EVENTS_ENABLED = true;

    public static final int DEFAULT_EVENT_COOLDOWN_MINUTES = 4;
    public static final int MIN_EVENT_COOLDOWN_MINUTES = 0;
    public static final int MAX_EVENT_COOLDOWN_MINUTES = 1440;

    public static final int DEFAULT_MAX_EVENTS_PER_HOUR = 20;
    public static final int MIN_MAX_EVENTS_PER_HOUR = 1;
    public static final int MAX_MAX_EVENTS_PER_HOUR = 1000;

    public static final boolean DEFAULT_ARTIFACTS_ENABLED = true;

    public static final int DEFAULT_ARTIFACT_COOLDOWN_MINUTES = 5;
    public static final int MIN_ARTIFACT_COOLDOWN_MINUTES = 0;
    public static final int MAX_ARTIFACT_COOLDOWN_MINUTES = 1440;

    public static final int DEFAULT_MAX_ARTIFACTS_PER_HOUR = 10;
    public static final int MIN_MAX_ARTIFACTS_PER_HOUR = 1;
    public static final int MAX_MAX_ARTIFACTS_PER_HOUR = 1000;

    // Built-in behavior defaults (not exposed in config/GUI to keep user configuration concise)
    public static final int DEFAULT_CAVE_SOUND_CHANCE = 30;
    public static final boolean DEFAULT_RESPECT_NATIVE_RESPONSES = true;
    public static final boolean DEFAULT_MEMORY_ENABLED = true;
    public static final int DEFAULT_SUMMARY_EVERY = 50;

    public static final String DEFAULT_SYSTEM_PROMPT_OVERRIDE = "";
    public static final boolean DEFAULT_DEBUG_LOGGING = false;

    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.EnumValue<ProviderType> PROVIDER;
    public static final ModConfigSpec.ConfigValue<String> API_KEY;
    public static final ModConfigSpec.ConfigValue<String> BASE_URL;
    public static final ModConfigSpec.ConfigValue<String> MODEL;
    public static final ModConfigSpec.IntValue MAX_TOKENS;
    public static final ModConfigSpec.IntValue ARTIFACT_MAX_TOKENS;

    public static final ModConfigSpec.BooleanValue EVENTS_ENABLED;
    public static final ModConfigSpec.IntValue EVENT_COOLDOWN_MINUTES;
    public static final ModConfigSpec.IntValue MAX_EVENTS_PER_HOUR;

    public static final ModConfigSpec.BooleanValue ARTIFACTS_ENABLED;
    public static final ModConfigSpec.IntValue ARTIFACT_COOLDOWN_MINUTES;
    public static final ModConfigSpec.IntValue MAX_ARTIFACTS_PER_HOUR;

    public static final ModConfigSpec.ConfigValue<String> SYSTEM_PROMPT_OVERRIDE;
    public static final ModConfigSpec.BooleanValue DEBUG_LOGGING;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.comment("TBS: AI Integration Configuration").push("general");

        PROVIDER = builder
                .comment("LLM Provider to use (GEMINI, CHATGPT, GROQ, DEEPSEEK, NVIDIA_NIM, or OPENAI_COMPATIBLE)")
                .defineEnum("provider", DEFAULT_PROVIDER);

        API_KEY = builder
                .comment("API key for the selected provider (stored in plain text, masked in GUI/logs)")
                .define("apiKey", DEFAULT_API_KEY);

        BASE_URL = builder
                .comment("Base URL for OpenAI-compatible provider (e.g. https://api.openai.com/v1)")
                .define("baseUrl", DEFAULT_BASE_URL);

        MODEL = builder
                .comment("Model name to query")
                .define("model", DEFAULT_MODEL);

        MAX_TOKENS = builder
                .comment("Maximum tokens for standard chat completion responses (64 to 1024)")
                .defineInRange("maxTokens", DEFAULT_MAX_TOKENS, MIN_MAX_TOKENS, MAX_MAX_TOKENS);

        ARTIFACT_MAX_TOKENS = builder
                .comment("Maximum tokens for turns where Null may generate an artifact such as a book or sign (256 to 4096)")
                .defineInRange("artifactMaxTokens", DEFAULT_ARTIFACT_MAX_TOKENS, MIN_ARTIFACT_MAX_TOKENS, MAX_ARTIFACT_MAX_TOKENS);

        EVENTS_ENABLED = builder
                .comment("Whether Null can trigger random TBS events from responses")
                .define("eventsEnabled", DEFAULT_EVENTS_ENABLED);

        EVENT_COOLDOWN_MINUTES = builder
                .comment("Cooldown in minutes between random event triggers per player")
                .defineInRange("eventCooldownMinutes", DEFAULT_EVENT_COOLDOWN_MINUTES, MIN_EVENT_COOLDOWN_MINUTES, MAX_EVENT_COOLDOWN_MINUTES);

        MAX_EVENTS_PER_HOUR = builder
                .comment("Maximum number of random events allowed per player in a rolling hour")
                .defineInRange("maxEventsPerHour", DEFAULT_MAX_EVENTS_PER_HOUR, MIN_MAX_EVENTS_PER_HOUR, MAX_MAX_EVENTS_PER_HOUR);

        ARTIFACTS_ENABLED = builder
                .comment("Whether Null can create delayed contextual artifacts (signs, books, actionbar whispers, fake advancements, system popups)")
                .define("artifactsEnabled", DEFAULT_ARTIFACTS_ENABLED);

        ARTIFACT_COOLDOWN_MINUTES = builder
                .comment("Cooldown in minutes between artifact creations per player")
                .defineInRange("artifactCooldownMinutes", DEFAULT_ARTIFACT_COOLDOWN_MINUTES, MIN_ARTIFACT_COOLDOWN_MINUTES, MAX_ARTIFACT_COOLDOWN_MINUTES);

        MAX_ARTIFACTS_PER_HOUR = builder
                .comment("Maximum number of artifacts allowed per player in a rolling hour")
                .defineInRange("maxArtifactsPerHour", DEFAULT_MAX_ARTIFACTS_PER_HOUR, MIN_MAX_ARTIFACTS_PER_HOUR, MAX_MAX_ARTIFACTS_PER_HOUR);

        SYSTEM_PROMPT_OVERRIDE = builder
                .comment("Custom system prompt override (leave empty for built-in Null persona)")
                .define("systemPromptOverride", DEFAULT_SYSTEM_PROMPT_OVERRIDE);

        DEBUG_LOGGING = builder
                .comment("Enable verbose debug logging")
                .define("debugLogging", DEFAULT_DEBUG_LOGGING);

        builder.pop();

        SPEC = builder.build();
    }

    private TbsAiConfig() {
    }

    public static int clampMaxTokens(int value) {
        return Math.max(MIN_MAX_TOKENS, Math.min(MAX_MAX_TOKENS, value));
    }

    public static int clampArtifactMaxTokens(int value) {
        return Math.max(MIN_ARTIFACT_MAX_TOKENS, Math.min(MAX_ARTIFACT_MAX_TOKENS, value));
    }

    public static int clampEventCooldownMinutes(int value) {
        return Math.max(MIN_EVENT_COOLDOWN_MINUTES, Math.min(MAX_EVENT_COOLDOWN_MINUTES, value));
    }

    public static int clampMaxEventsPerHour(int value) {
        return Math.max(MIN_MAX_EVENTS_PER_HOUR, Math.min(MAX_MAX_EVENTS_PER_HOUR, value));
    }

    public static int clampArtifactCooldownMinutes(int value) {
        return Math.max(MIN_ARTIFACT_COOLDOWN_MINUTES, Math.min(MAX_ARTIFACT_COOLDOWN_MINUTES, value));
    }

    public static int clampMaxArtifactsPerHour(int value) {
        return Math.max(MIN_MAX_ARTIFACTS_PER_HOUR, Math.min(MAX_MAX_ARTIFACTS_PER_HOUR, value));
    }

    /**
     * Sanitizes strings (URLs, error messages, etc.) replacing the saved API key with '***'.
     */
    public static String sanitize(String text) {
        return sanitize(text, (String[]) null);
    }

    /**
     * Sanitizes strings replacing both the saved API key (when loaded) and any additional
     * unsaved secret values (plus their URL-encoded forms) with '***'.
     */
    public static String sanitize(String text, String... extraSecrets) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = redactSecret(text, readSavedApiKeySafely());
        if (extraSecrets != null) {
            for (String secret : extraSecrets) {
                result = redactSecret(result, secret);
            }
        }
        return result;
    }

    private static String readSavedApiKeySafely() {
        try {
            return SPEC.isLoaded() ? API_KEY.get() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String redactSecret(String text, String secret) {
        if (secret == null) {
            return text;
        }
        String trimmed = secret.trim();
        if (trimmed.length() < 4) {
            return text;
        }
        String result = text.replace(trimmed, "***");
        String encoded = URLEncoder.encode(trimmed, StandardCharsets.UTF_8);
        if (!encoded.equals(trimmed)) {
            Pattern encodedPattern = buildPercentEncodedPattern(encoded);
            result = encodedPattern.matcher(result).replaceAll(Matcher.quoteReplacement("***"));
        }
        return result;
    }

    private static Pattern buildPercentEncodedPattern(String encoded) {
        StringBuilder regex = new StringBuilder(encoded.length() * 2);
        for (int i = 0; i < encoded.length(); i++) {
            char c = encoded.charAt(i);
            if (c == '%' && i + 2 < encoded.length()) {
                regex.append("(?i:").append(Pattern.quote(encoded.substring(i, i + 3))).append(')');
                i += 2;
            } else if (c == '+') {
                regex.append("(?:\\+|(?i:%20))");
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString());
    }
}
