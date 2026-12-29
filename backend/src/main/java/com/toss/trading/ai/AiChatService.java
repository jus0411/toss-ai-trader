package com.toss.trading.ai;

import com.toss.trading.toss.TossApiClient;
import com.toss.trading.toss.dto.TossDto;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class AiChatService {

    private final GeminiClient geminiClient;
    private final TossApiClient apiClient;

    private static final List<Map<String, String>> STOCK_MASTER = List.of(
            Map.of("code", "005930", "name", "삼성전자"),
            Map.of("code", "000660", "name", "SK하이닉스"),
            Map.of("code", "352820", "name", "하이브"),
            Map.of("code", "051910", "name", "LG화학"),
            Map.of("code", "035420", "name", "NAVER")
    );

    public AiChatService(GeminiClient geminiClient, TossApiClient apiClient) {
        this.geminiClient = geminiClient;
        this.apiClient = apiClient;
    }

    /**
     * 주주님의 자유 질의에 대해 AI 퀀트 주식 컨설턴트 답변과 관련 추천 종목 카드를 생성합니다.
     */
    public Map<String, Object> chatWithAi(String userMessage) {
        if (!geminiClient.isConfigured()) {
            return unavailableResponse("AI가 연결되어 있지 않아 답변할 수 없습니다. .env 파일에 GEMINI_API_KEY를 등록한 뒤 서버를 다시 시작해 주세요.");
        }

        try {
            // 현재 대형 우량 종목 시세 정보 수집하여 AI에 맥락으로 주입
            List<String> targetSymbols = List.of("005930", "000660", "352820", "051910", "035420");
            List<TossDto.PriceDto> prices = apiClient.getPrices(targetSymbols);
            
            StringBuilder marketContext = new StringBuilder("현재 한국 주요 대형주 실시간 시세 현황:\n");
            for (TossDto.PriceDto p : prices) {
                String name = getStockName(p.getSymbol());
                marketContext.append(String.format("- %s (%s): ₩%,.0f원\n", 
                        name, p.getSymbol(), p.getLastPrice().doubleValue()));
            }

            StringBuilder promptBuilder = new StringBuilder();
            promptBuilder.append("너는 토스 오토 트레이더 시스템의 수석 AI 퀀트 주식 컨설턴트이다. 주주님의 질문에 대해 전문적이면서도 다정하고 정중한 존댓말로 명쾌하게 답변해줘.\n\n");
            promptBuilder.append(marketContext.toString()).append("\n");
            promptBuilder.append("주주님 질문: \"").append(userMessage).append("\"\n\n");
            
            promptBuilder.append("답변 작성 지침:\n");
            promptBuilder.append("1. 질문에 대해 명확하고 논리적인 퀀트/기술적 투자 진단 코멘트를 작성해줘.\n");
            promptBuilder.append("2. 질문과 관련하여 주주님이 관심을 가지거나 매수/관망 검토해볼 만한 국내 대형주 1~3종목을 제안해줘. (종목코드 6자리 필수)\n");
            promptBuilder.append("3. 응답은 반드시 아래 JSON 구조로만 작성해줘. Markdown 코드 블록 기호는 제외해줘.\n\n");
            
            promptBuilder.append("JSON 응답 포맷 예시:\n");
            promptBuilder.append("{\n");
            promptBuilder.append("  \"answerText\": \"주주님, 질의하신 내용에 대해 분석한 결과... (정중한 한글 3~5줄 답변)\",\n");
            promptBuilder.append("  \"recommendedStocks\": [\n");
            promptBuilder.append("    {\"code\": \"005930\", \"name\": \"삼성전자\", \"price\": 72000, \"reason\": \"이평선 골든크로스 진입 및 거래량 증가\"},\n");
            promptBuilder.append("    {\"code\": \"000660\", \"name\": \"SK하이닉스\", \"price\": 185000, \"reason\": \"반도체 업황 호조에 따른 신상승 모멘텀\"}\n");
            promptBuilder.append("  ]\n");
            promptBuilder.append("}\n");

            return AiResponseSanitizer.chat(geminiClient.generateJson(promptBuilder.toString()));

        } catch (Exception e) {
            System.err.println("Gemini AI Chat request failed: " + e.getMessage());
            return unavailableResponse("AI 호출에 실패했습니다. 잠시 후 다시 시도하거나 GEMINI_API_KEY와 GEMINI_MODEL 설정을 확인해 주세요.");
        }
    }

    private String getStockName(String code) {
        for (Map<String, String> m : STOCK_MASTER) {
            if (code.equals(m.get("code"))) {
                return m.get("name");
            }
        }
        return "종목(" + code + ")";
    }

    private Map<String, Object> unavailableResponse(String reason) {
        Map<String, Object> response = new HashMap<>();
        response.put("mock", true);
        response.put("answerText", reason);
        response.put("recommendedStocks", List.of());
        return response;
    }
}
