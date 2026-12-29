package com.toss.trading.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.toss.trading.notification.SafeText;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Instant;

/**
 * 텔레그램 서버에서 명령을 직접 가져옵니다. 웹훅과 달리 이 PC의 포트를 외부에 열 필요가 없습니다.
 */
@Service
public class TelegramPollingService {

    // 서버가 꺼져 있는 동안 쌓인 /sellall 등이 뒤늦게 실행되지 않도록 최근 메시지만 처리
    private static final long MAX_MESSAGE_AGE_SECONDS = 120;

    private final TelegramBotCommandService commandService;
    private final WebClient webClient;
    private final String botToken;
    private final String allowedChatId;
    private long nextOffset = 0;

    public TelegramPollingService(TelegramBotCommandService commandService, WebClient.Builder webClientBuilder,
                                  @Value("${trading.telegram.api-url}") String apiUrl,
                                  @Value("${trading.telegram.bot-token:}") String botToken,
                                  @Value("${trading.telegram.chat-id:}") String allowedChatId) {
        this.commandService = commandService;
        this.webClient = webClientBuilder.baseUrl(apiUrl).build();
        this.botToken = botToken;
        this.allowedChatId = allowedChatId;
    }

    @Scheduled(fixedDelay = 5000)
    public void poll() {
        if (isUnset(botToken) || isUnset(allowedChatId)) {
            return;
        }
        try {
            JsonNode root = webClient.get()
                    .uri("/bot{token}/getUpdates?offset={offset}&timeout=0", botToken, nextOffset)
                    .retrieve()
                    .bodyToMono(JsonNode.class)
                    .block();
            if (root == null) {
                return;
            }
            for (JsonNode update : root.path("result")) {
                nextOffset = Math.max(nextOffset, update.path("update_id").asLong() + 1);
                handle(update.path("message"));
            }
        } catch (Exception e) {
            System.err.println("[Telegram] 명령 조회 실패: " + SafeText.error(e));
        }
    }

    private void handle(JsonNode message) {
        String text = message.path("text").asText("");
        if (!text.startsWith("/")) {
            return;
        }
        if (!allowedChatId.equals(message.path("chat").path("id").asText())) {
            System.err.println("[Telegram] 등록되지 않은 채팅의 명령을 무시했습니다.");
            return;
        }
        if (message.path("date").asLong() < Instant.now().getEpochSecond() - MAX_MESSAGE_AGE_SECONDS) {
            System.err.println("[Telegram] 오래된 명령을 무시했습니다.");
            return;
        }
        try {
            commandService.processTelegramMessage(text, allowedChatId);
        } catch (Exception e) {
            System.err.println("[Telegram] 명령 처리 실패: " + SafeText.error(e));
        }
    }

    private static boolean isUnset(String value) {
        return value == null || value.isBlank() || value.startsWith("your_");
    }
}
