package net.tbsai.llm;

import net.tbsai.tbs.NullContract;

import java.util.List;

public record LlmResponse(
        List<String> messages,
        String event,
        int reputationChange,
        int httpStatusCode,
        long latencyMs,
        String rawResponse
) {

    public LlmResponse {
        messages = messages == null ? List.of() : List.copyOf(messages);
        rawResponse = rawResponse == null ? "" : rawResponse;
    }

    public LlmResponse(
            List<String> messages,
            String event,
            int httpStatusCode,
            long latencyMs,
            String rawResponse
    ) {
        this(messages, event, 0, httpStatusCode, latencyMs, rawResponse);
    }

    public static LlmResponse empty(int httpStatusCode, long latencyMs) {
        return new LlmResponse(List.of(), null, 0, httpStatusCode, latencyMs, "");
    }

    public static LlmResponse parse(String rawText, int statusCode, long latencyMs) {
        return NullContract.parseResponse(rawText, statusCode, latencyMs);
    }
}
