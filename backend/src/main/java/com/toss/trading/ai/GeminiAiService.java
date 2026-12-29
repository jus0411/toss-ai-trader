package com.toss.trading.ai;

import com.toss.trading.strategy.impl.RsiAccumulateStrategy;
import com.toss.trading.toss.dto.TossDto;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class GeminiAiService {

    private final GeminiClient geminiClient;
    private final AiUsageGuard usageGuard;
    private final NewsSearchService newsSearchService;

    public GeminiAiService(GeminiClient geminiClient, AiUsageGuard usageGuard, NewsSearchService newsSearchService) {
        this.geminiClient = geminiClient;
        this.usageGuard = usageGuard;
        this.newsSearchService = newsSearchService;
    }

    /**
     * 캔들 차트 데이터와 실시간 뉴스를 기반으로 Gemini AI 융합 투자 보고서를 획득합니다 (예수금 비중 수량 연산 탑재).
     */
    public Map<String, Object> analyzeStock(String symbol, String name, List<TossDto.CandleDto> candles, double cash) {
        return usageGuard.cached("gemini:" + symbol, () -> analyze(symbol, name, candles, cash));
    }

    private Map<String, Object> analyze(String symbol, String name, List<TossDto.CandleDto> candles, double cash) {
        // 실시간 뉴스 수집
        List<Map<String, String>> newsFeed = newsSearchService.searchStockNews(name);

        // API 키가 없거나 디폴트 문구인 경우 더미 시뮬레이션 데이터를 즉시 반환
        if (!geminiClient.isConfigured()) {
            return generateRuleReport(candles, newsFeed, cash);
        }

        try {
            BigDecimal currentPrice = candles.isEmpty() ? BigDecimal.ZERO : candles.get(0).getClose();
            
            // 1. 프롬프트 작성
            StringBuilder promptBuilder = new StringBuilder();
            promptBuilder.append(String.format("너는 전문 퀀트 투자 분석가이자 재무 기자이다. 다음은 주식 %s (%s)의 최근 15일 간의 일봉 데이터(종가 및 거래량), 최근 구글 뉴스 기사 목록, 그리고 현재 사용자가 쥐고 있는 가용 가상 예수금(현찰)이다.\n\n", name, symbol));
            
            promptBuilder.append("### 최근 캔들 시세:\n");
            for (int i = Math.min(candles.size(), 15) - 1; i >= 0; i--) {
                TossDto.CandleDto c = candles.get(i);
                promptBuilder.append(String.format("- 날짜: %s, 종가: ₩%,.0f원, 거래량: %,.0f주\n", 
                        c.getTimestamp().split("T")[0], c.getClose().doubleValue(), c.getVolume().doubleValue()));
            }

            promptBuilder.append(String.format("\n현재가: ₩%,.0f원\n", currentPrice.doubleValue()));
            promptBuilder.append(String.format("현재 사용자의 가용 가상 예수금(현찰): ₩%,.0f원\n\n", cash));
            
            promptBuilder.append("### 실시간 주요 뉴스 헤드라인:\n");
            promptBuilder.append(AiResponseSanitizer.UNTRUSTED_NEWS_NOTICE);
            if (newsFeed.isEmpty()) {
                promptBuilder.append("- 현재 종목과 관련된 주요 헤드라인 기사가 없습니다.\n");
            } else {
                for (int i = 0; i < newsFeed.size(); i++) {
                    Map<String, String> n = newsFeed.get(i);
                    promptBuilder.append(String.format("%d. %s (발행시간: %s)\n", i + 1, n.get("title"), n.get("date")));
                }
            }

            promptBuilder.append("\n위의 퀀트 데이터(차트 추세)와 기사 정보(시장 여론 및 호악재 여부)를 종합적으로 분석해 아래 9가지 항목을 포함하는 융합 투자 보고서를 작성해줘.\n");
            promptBuilder.append("1. rating: 'RECOMMEND' (현재 매수 추천), 'HOLD' (관망/보류), 'WARNING' (경고/대피) 중 정확히 하나만 기재.\n");
            promptBuilder.append("2. recommendedPrice: 지지선 역할을 할 만한 합리적 진입 추천가 (₩ 단위 정수). 즉시 매수 추천 시 현재가 기재.\n");
            promptBuilder.append("3. reason: 기술적 차트 분석 및 뉴스를 토대로 한 판단 근거 한글 2~3줄 요약. (존댓말로 정중히 작성)\n");
            promptBuilder.append("4. newsSentiment: '호재 발생', '악재 우려', '시장 정체 및 중립' 중 정확히 하나만 선택.\n");
            promptBuilder.append("5. newsSummary: 뉴스 기사들의 뉘앙스를 종합해 여론과 심리상태를 설명해주는 한글 1~2줄 코멘트.\n");
            promptBuilder.append("6. alternativeStocks: 'HOLD'나 'WARNING' 시 대안으로 추천할 만한 코스피/코스닥 대형주 1~2종목의 코드와 종목명 제안 (JSON 배열 형식).\n");
            promptBuilder.append("7. recommendedParameters: 주가 수준과 변동성에 기초해 제안하는 자동매매 추천 설정값 하위 객체 (amount: 1회 매수금액 ₩ 10,000~500,000 정수, intervalMinutes: 매수주기 기본 1440, dropPercent: 낙폭과대 기준하락률 1.0~8.0 실수, stopLossPercent: 손절한도 1.5~6.0 실수, takeProfitPercent: 익절한도 3.0~15.0 실수).\n");
            promptBuilder.append("8. recommendedAmount: 사용자의 가상 예수금 규모 중 이 종목에 배분할 추천 1회 진입 약정 금액 (₩ 단위 정수). RECOMMEND 시 대략 예수금의 20% 금액, HOLD/WARNING 시 대략 예수금의 5% 내외를 추천하는 것을 권장.\n");
            promptBuilder.append("9. recommendedQuantity: recommendedAmount / recommendedPrice로 산출하여 실제 매수하게 되는 정수 형태의 추천 매수 주수 (최소 1주 이상).\n\n");
            
            promptBuilder.append("반드시 JSON 형식으로만 응답해야 하며, 그 외의 설명 텍스트나 markdown 코드 블록 기호(예: ```json)는 포함하지 말고 순수 JSON 문자열만 리턴해줘. 응답 JSON 구조:\n");
            promptBuilder.append("{\n");
            promptBuilder.append("  \"rating\": \"RECOMMEND\",\n");
            promptBuilder.append("  \"recommendedPrice\": 62000,\n");
            promptBuilder.append("  \"reason\": \"판단 근거 작성...\",\n");
            promptBuilder.append("  \"newsSentiment\": \"호재 발생\",\n");
            promptBuilder.append("  \"newsSummary\": \"뉴스 기사 심리 요약...\",\n");
            promptBuilder.append("  \"recommendedParameters\": {\"amount\": 50000, \"intervalMinutes\": 1440, \"dropPercent\": 4.5, \"stopLossPercent\": 3.0, \"takeProfitPercent\": 10.0},\n");
            promptBuilder.append("  \"recommendedAmount\": 100000,\n");
            promptBuilder.append("  \"recommendedQuantity\": 2,\n");
            promptBuilder.append("  \"alternativeStocks\": [{\"code\": \"000660\", \"name\": \"SK하이닉스\"}]\n");
            promptBuilder.append("}\n");

            return AiResponseSanitizer.report(geminiClient.generateJson(promptBuilder.toString()), currentPrice.doubleValue(), cash);

        } catch (Exception e) {
            System.err.println("Gemini AI API call failed: " + e.getMessage());
            return generateRuleReport(candles, newsFeed, cash);
        }
    }

    /**
     * AI를 쓸 수 없을 때 실제 일봉의 이동평균과 RSI만으로 만드는 참고 의견. mock=true로 AI 의견이 아님을 표시합니다.
     */
    private Map<String, Object> generateRuleReport(List<TossDto.CandleDto> candles, List<Map<String, String>> newsFeed, double cash) {
        double price = candles.get(0).getClose().doubleValue();
        double ma5 = average(candles, 5);
        double ma20 = average(candles, 20);
        List<TossDto.CandleDto> ascending = new ArrayList<>(candles);
        Collections.reverse(ascending);
        double rsi = RsiAccumulateStrategy.calculateRsi(ascending, 14);

        String rating = "HOLD";
        if (candles.size() >= 20 && price > ma5 && ma5 > ma20 && rsi < 70) {
            rating = "RECOMMEND";
        } else if (candles.size() >= 20 && price < ma5 && ma5 < ma20) {
            rating = "WARNING";
        }
        long entryPrice = Math.round("RECOMMEND".equals(rating) ? price : Math.min(price, ma20));
        double recommendedAmount = cash * ("RECOMMEND".equals(rating) ? 0.20 : 0.05);

        Map<String, Object> report = new HashMap<>();
        report.put("mock", true);
        report.put("rating", rating);
        report.put("recommendedPrice", entryPrice);
        report.put("reason", String.format(
                "[AI 미사용 · 규칙 기반] 현재가 %,.0f원, 5일 평균 %,.0f원, 20일 평균 %,.0f원, RSI(14) %.0f 기준의 단순 추세 판정입니다.",
                price, ma5, ma20, rsi));
        report.put("newsSentiment", "분석 안 함");
        report.put("newsSummary", newsFeed.isEmpty() ? "관련 뉴스를 찾지 못했습니다." : "최근 기사: " + newsFeed.get(0).get("title"));
        report.put("recommendedParameters", Map.of("amount", 50000, "intervalMinutes", 1440, "dropPercent", 5.0,
                "stopLossPercent", 3.0, "takeProfitPercent", 10.0));
        report.put("recommendedAmount", Math.round(recommendedAmount));
        report.put("recommendedQuantity", Math.max(1, (long) Math.floor(recommendedAmount / entryPrice)));
        report.put("alternativeStocks", List.of());
        return report;
    }

    private static double average(List<TossDto.CandleDto> candles, int period) {
        return candles.stream().limit(period).mapToDouble(c -> c.getClose().doubleValue()).average().orElse(0.0);
    }
}
