package com.toss.trading.telegram;

import com.toss.trading.notification.SafeText;
import com.toss.trading.domain.AssetHistory;
import com.toss.trading.domain.TradingBot;
import com.toss.trading.repository.AssetHistoryRepository;
import com.toss.trading.repository.TradingBotRepository;
import com.toss.trading.toss.TossApiClient;
import com.toss.trading.domain.Position;
import com.toss.trading.repository.OrderRecordRepository;
import com.toss.trading.risk.AccountKillSwitchService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class TelegramBotCommandService {

    private final TradingBotRepository botRepository;
    private final AssetHistoryRepository assetHistoryRepository;
    private final OrderRecordRepository orderRepository;
    private final AccountKillSwitchService killSwitchService;
    private final TossApiClient apiClient;
    private final WebClient webClient;

    @Value("${trading.telegram.bot-token:}")
    private String botToken;

    @Value("${trading.telegram.chat-id:}")
    private String defaultChatId;

    public TelegramBotCommandService(TradingBotRepository botRepository,
                                     AssetHistoryRepository assetHistoryRepository,
                                     OrderRecordRepository orderRepository,
                                     AccountKillSwitchService killSwitchService,
                                     TossApiClient apiClient,
                                     WebClient.Builder webClientBuilder,
                                     @Value("${trading.telegram.api-url}") String apiUrl) {
        this.botRepository = botRepository;
        this.assetHistoryRepository = assetHistoryRepository;
        this.orderRepository = orderRepository;
        this.killSwitchService = killSwitchService;
        this.apiClient = apiClient;
        this.webClient = webClientBuilder.baseUrl(apiUrl).build();
    }

    /**
     * 수신된 텔레그램 명령어를 분석하여 로직을 격발하고 사용자에게 메시지를 회신합니다.
     */
    public void processTelegramMessage(String text, String chatId) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }

        String targetChatId = (chatId != null) ? chatId : defaultChatId;
        String rawText = text.trim();

        if (rawText.startsWith("/status")) {
            handleStatus(targetChatId);
        } else if (rawText.startsWith("/stop")) {
            handleStop(rawText, targetChatId);
        } else if (rawText.startsWith("/sellall")) {
            handleSellAll(targetChatId);
        } else if (rawText.startsWith("/help")) {
            handleHelp(targetChatId);
        } else {
            sendResponse(targetChatId, "❓ 알 수 없는 명령어입니다.\n사용 가능한 명령어:\n/status - 자산 및 봇 모니터링\n/stop {코드} - 특정 봇 정지\n/sellall - 전체 주식 긴급 청산\n/help - 가이드라인");
        }
    }

    private void handleStatus(String chatId) {
        AssetHistory latest = assetHistoryRepository.findFirstByOrderByRecordTimeDescIdDesc().orElse(null);

        StringBuilder sb = new StringBuilder();
        sb.append("📊 [TOSS AUTO TRADER 실시간 상태 리포트]\n\n");
        if (latest != null) {
            sb.append(String.format("💵 가용 예수금: ₩%,.0f원\n", latest.getCashBalance()));
            sb.append(String.format("📈 주식 평가액: ₩%,.0f원\n", latest.getStockEvaluation()));
            sb.append(String.format("💰 누적 총 자산: ₩%,.0f원\n\n", latest.getTotalAsset()));
        } else {
            sb.append("자산 데이터가 아직 집계되지 않았습니다.\n\n");
        }

        List<TradingBot> bots = botRepository.findAll();
        sb.append(String.format("🤖 감시 중인 매매 봇 현황 (%d개):\n", bots.size()));
        for (TradingBot bot : bots) {
            String activeSymbol = bot.isActive() ? "🟢 가동 중" : "⚪ 정지됨";
            sb.append(String.format("- %s (%s) [%s]\n  ┗ %s\n", 
                    bot.getStockName(), bot.getStockCode(), activeSymbol, 
                    bot.isActive() && bot.getStatusMessage() != null ? bot.getStatusMessage() : "감시 대기 중"));
        }

        sendResponse(chatId, sb.toString());
    }

    private void handleStop(String rawText, String chatId) {
        String[] parts = rawText.split("\\s+");
        if (parts.length < 2) {
            sendResponse(chatId, "⚠️ 올바른 형식이 아닙니다.\n예: `/stop 005930` 형태로 종목코드를 입력하세요.");
            return;
        }

        String symbol = parts[1].trim();
        List<TradingBot> bots = botRepository.findAll();
        TradingBot targetBot = null;
        for (TradingBot b : bots) {
            if (symbol.equals(b.getStockCode())) {
                targetBot = b;
                break;
            }
        }

        if (targetBot == null) {
            sendResponse(chatId, String.format("❌ 종목코드 %s에 매칭되는 감시 봇을 찾을 수 없습니다.", symbol));
            return;
        }

        targetBot.setActive(false);
        targetBot.setStatusMessage("정지됨 / 텔레그램 명령에 의한 정지");
        botRepository.save(targetBot);

        sendResponse(chatId, String.format("🛑 [봇 정지 완료] %s (%s)의 자동매매 감시를 중단시켰습니다.", targetBot.getStockName(), symbol));
    }

    private void handleSellAll(String chatId) {
        killSwitchService.stopAllBots("정지됨 / 텔레그램 긴급 청산 명령");
        java.util.Set<String> held = Position.openPositions(orderRepository.findAllByOrderByOrderTimeDesc()).keySet();
        if (held.isEmpty()) {
            sendResponse(chatId, "⚪ 모든 봇을 정지했습니다. 청산할 보유 주식은 없습니다.");
            return;
        }
        int count = killSwitchService.liquidateAll(apiClient.getPriceMap(held));

        sendResponse(chatId, String.format("🚨 [긴급 셧다운 청산] 모든 봇을 정지시키고 보유 %d종목 중 %d종목을 매도했습니다.", held.size(), count));
    }

    private void handleHelp(String chatId) {
        String helpMsg = "🛡️ [TOSS AUTO TRADER 명령어 목록]\n\n" +
                "/status - 현재 계좌 잔고 정보 및 봇 감시 정황 실시간 모니터링\n" +
                "/stop {종목코드} - 특정 종목의 자동매매 봇 원격 비활성화\n" +
                "/sellall - 가동 중인 봇 일제 정지 및 보유 전 주식 시장가 일괄 강제 청산\n" +
                "/help - 사용법 도움말 호출";
        sendResponse(chatId, helpMsg);
    }

    /**
     * 텔레그램 API 서버로 답장 메시지를 전송합니다.
     */
    public void sendResponse(String chatId, String message) {
        if (botToken == null || botToken.trim().isEmpty() || "your_telegram_bot_token_here".equals(botToken)) {
            System.out.println("[Telegram Mock Send] ChatID: " + chatId + ", Message: " + message);
            return;
        }

        try {
            Map<String, Object> body = new HashMap<>();
            body.put("chat_id", chatId);
            body.put("text", message);

            webClient.post()
                    .uri(String.format("/bot%s/sendMessage", botToken))
                    .bodyValue(body)
                    .retrieve()
                    .toBodilessEntity()
                    .subscribe(
                            res -> System.out.println("Telegram command response successfully sent."),
                            err -> System.err.println("Failed to send telegram message: " + SafeText.error(err))
                    );
        } catch (Exception e) {
            System.err.println("Telegram send error: " + SafeText.error(e));
        }
    }
}
