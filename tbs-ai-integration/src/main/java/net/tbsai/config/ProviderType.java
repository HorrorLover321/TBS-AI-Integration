package net.tbsai.config;

public enum ProviderType {
    GEMINI("Google AI Studio (Gemini)", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.5-flash-lite", false),
    CHATGPT("ChatGPT API (OpenAI)", "https://api.openai.com/v1", "gpt-4o-mini", false),
    GROQ("Groq", "https://api.groq.com/openai/v1", "openai/gpt-oss-120b", false),
    DEEPSEEK("DeepSeek API", "https://api.deepseek.com/v1", "deepseek-chat", false),
    NVIDIA_NIM("NVIDIA NIM", "https://integrate.api.nvidia.com/v1", "google/gemma-3-12b-it", false),
    OPENAI_COMPATIBLE("OpenAI-Compatible", "https://api.openai.com/v1", "gpt-4o-mini", true);

    private final String displayName;
    private final String defaultBaseUrl;
    private final String defaultModel;
    private final boolean customBaseUrl;

    ProviderType(String displayName, String defaultBaseUrl, String defaultModel, boolean customBaseUrl) {
        this.displayName = displayName;
        this.defaultBaseUrl = defaultBaseUrl;
        this.defaultModel = defaultModel;
        this.customBaseUrl = customBaseUrl;
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getDefaultBaseUrl() {
        return defaultBaseUrl;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public boolean isCustomBaseUrl() {
        return customBaseUrl;
    }
}
