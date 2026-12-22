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

    public static final double DEFAULT_TEMPERATURE = 0.9;
    public static final double MIN_TEMPERATURE = 0.0;
    public static final double MAX_TEMPERATURE = 1.5;

    public static final int DEFAULT_MAX_TOKENS = 300;
    public static final int MIN_MAX_TOKENS = 64;
    public static final int MAX_MAX_TOKENS = 1024;

    public static final boolean DEFAULT_EVENTS_ENABLED = true;

    public static final int DEFAULT_EVENT_CHANCE = 25;
    public static final int MIN_EVENT_CHANCE = 0;
    public static final int MAX_EVENT_CHANCE = 100;

    public static final int DEFAULT_EVENT_COOLDOWN_MINUTES = 4;
    public static final int MIN_EVENT_COOLDOWN_MINUTES = 0;
    public static final int MAX_EVENT_COOLDOWN_MINUTES = 1440;

    public static final int DEFAULT_MAX_EVENTS_PER_HOUR = 20;
    public static final int MIN_MAX_EVENTS_PER_HOUR = 1;
    public static final int MAX_MAX_EVENTS_PER_HOUR = 1000;

    public static final int DEFAULT_CAVE_SOUND_CHANCE = 30;
    public static final int MIN_CAVE_SOUND_CHANCE = 0;
    public static final int MAX_CAVE_SOUND_CHANCE = 100;

    public static final boolean DEFAULT_RESPECT_NATIVE_RESPONSES = true;
    public static final boolean DEFAULT_MEMORY_ENABLED = true;

    public static final int DEFAULT_SUMMARY_EVERY = 50;
    public static final int MIN_SUMMARY_EVERY = 5;
    public static final int MAX_SUMMARY_EVERY = 500;

    public static final String DEFAULT_SYSTEM_PROMPT_OVERRIDE = "";
    public static final boolean DEFAULT_DEBUG_LOGGING = false;

    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.EnumValue<ProviderType> PROVIDER;
    public static final ModConfigSpec.ConfigValue<String> API_KEY;
    public static final ModConfigSpec.ConfigValue<String> BASE_URL;
    public static final ModConfigSpec.ConfigValue<String> MODEL;
    public static final ModConfigSpec.DoubleValue TEMPERATURE;
    public static final ModConfigSpec.IntValue MAX_TOKENS;

    public static final ModConfigSpec.BooleanValue EVENTS_ENABLED;
    public static final ModConfigSpec.IntValue EVENT_CHANCE;
    public static final ModConfigSpec.IntValue EVENT_COOLDOWN_MINUTES;
    public static final ModConfigSpec.IntValue MAX_EVENTS_PER_HOUR;
    public static final ModConfigSpec.IntValue CAVE_SOUND_CHANCE;

    public static final ModConfigSpec.BooleanValue RESPECT_NATIVE_RESPONSES;
    public static final ModConfigSpec.BooleanValue MEMORY_ENABLED;
    public static final ModConfigSpec.IntValue SUMMARY_EVERY;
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

        TEMPERATURE = builder
                .comment("Sampling temperature (0.0 to 1.5)")
                .defineInRange("temperature", DEFAULT_TEMPERATURE, MIN_TEMPERATURE, MAX_TEMPERATURE);

        MAX_TOKENS = builder
                .comment("Maximum tokens for chat completion response (64 to 1024)")
                .defineInRange("maxTokens", DEFAULT_MAX_TOKENS, MIN_MAX_TOKENS, MAX_MAX_TOKENS);

        EVENTS_ENABLED = builder
                .comment("Whether Null can trigger random TBS events from responses")
                .define("eventsEnabled", DEFAULT_EVENTS_ENABLED);

        EVENT_CHANCE = builder
                .comment("Percentage chance (0-100) to execute an event when chosen by LLM")
                .defineInRange("eventChance", DEFAULT_EVENT_CHANCE, MIN_EVENT_CHANCE, MAX_EVENT_CHANCE);

        EVENT_COOLDOWN_MINUTES = builder
                .comment("Cooldown in minutes between random event triggers per player")
                .defineInRange("eventCooldownMinutes", DEFAULT_EVENT_COOLDOWN_MINUTES, MIN_EVENT_COOLDOWN_MINUTES, MAX_EVENT_COOLDOWN_MINUTES);

        MAX_EVENTS_PER_HOUR = builder
                .comment("Maximum number of random events allowed per player in a rolling hour")
                .defineInRange("maxEventsPerHour", DEFAULT_MAX_EVENTS_PER_HOUR, MIN_MAX_EVENTS_PER_HOUR, MAX_MAX_EVENTS_PER_HOUR);

        CAVE_SOUND_CHANCE = builder
                .comment("Percentage chance (0-100) to play a random cave sound after Null's reply")
                .defineInRange("caveSoundChance", DEFAULT_CAVE_SOUND_CHANCE, MIN_CAVE_SOUND_CHANCE, MAX_CAVE_SOUND_CHANCE);

        RESPECT_NATIVE_RESPONSES = builder
                .comment("If true, native TBS chat responses take priority when matched")
                .define("respectNativeResponses", DEFAULT_RESPECT_NATIVE_RESPONSES);

        MEMORY_ENABLED = builder
                .comment("Whether to maintain dialogue history and world summaries in SavedData")
                .define("memoryEnabled", DEFAULT_MEMORY_ENABLED);

        SUMMARY_EVERY = builder
                .comment("Generate a new rolling summary every N recorded entries")
                .defineInRange("summaryEvery", DEFAULT_SUMMARY_EVERY, MIN_SUMMARY_EVERY, MAX_SUMMARY_EVERY);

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

    public static double clampTemperature(double value) {
        if (Double.isNaN(value)) {
            return DEFAULT_TEMPERATURE;
        }
        return Math.max(MIN_TEMPERATURE, Math.min(MAX_TEMPERATURE, value));
    }

    public static int clampMaxTokens(int value) {
        return Math.max(MIN_MAX_TOKENS, Math.min(MAX_MAX_TOKENS, value));
    }

    public static int clampEventChance(int value) {
        return Math.max(MIN_EVENT_CHANCE, Math.min(MAX_EVENT_CHANCE, value));
    }

    public static int clampEventCooldownMinutes(int value) {
        return Math.max(MIN_EVENT_COOLDOWN_MINUTES, Math.min(MAX_EVENT_COOLDOWN_MINUTES, value));
    }

    public static int clampMaxEventsPerHour(int value) {
        return Math.max(MIN_MAX_EVENTS_PER_HOUR, Math.min(MAX_MAX_EVENTS_PER_HOUR, value));
    }

    public static int clampCaveSoundChance(int value) {
        return Math.max(MIN_CAVE_SOUND_CHANCE, Math.min(MAX_CAVE_SOUND_CHANCE, value));
    }

    public static int clampSummaryEvery(int value) {
        return Math.max(MIN_SUMMARY_EVERY, Math.min(MAX_SUMMARY_EVERY, value));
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
