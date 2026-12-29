package com.toss.trading.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.util.List;
import java.util.Map;

@Component
public class GeminiClient {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    private final AiUsageGuard usageGuard;
    private final String apiKey;
    private final String model;

    public GeminiClient(WebClient.Builder webClientBuilder, ObjectMapper objectMapper, AiUsageGuard usageGuard,
                        @Value("${trading.gemini.api-key:}") String apiKey,
                        @Value("${trading.gemini.model}") String model) {
        this.webClient = webClientBuilder.baseUrl("https://generativelanguage.googleapis.com").build();
        this.objectMapper = objectMapper;
        this.usageGuard = usageGuard;
        this.apiKey = apiKey;
        this.model = model;
    }

    public boolean isConfigured() {
        return isRealKey(apiKey);
    }

    /** 비어 있거나 .env.example의 예시 문구(your_...)인 키를 걸러냅니다. */
    static boolean isRealKey(String key) {
        return key != null && !key.isBlank() && !key.startsWith("your_");
    }

    public String generateText(String prompt) throws Exception {
        usageGuard.acquire();
        String response = webClient.post()
                .uri("/v1beta/models/{model}:generateContent", model)
                .header("x-goog-api-key", apiKey)
                .bodyValue(Map.of("contents", List.of(Map.of("parts", List.of(Map.of("text", prompt))))))
                .retrieve()
                .bodyToMono(String.class)
                .block();
        JsonNode text = objectMapper.readTree(response).at("/candidates/0/content/parts/0/text");
        if (text.isMissingNode()) {
            throw new IllegalStateException("Gemini 응답에 텍스트가 없습니다.");
        }
        return text.asText().trim();
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> generateJson(String prompt) throws Exception {
        String text = generateText(prompt).replace("```json", "").replace("```", "").trim();
        return objectMapper.readValue(text, Map.class);
    }
}
