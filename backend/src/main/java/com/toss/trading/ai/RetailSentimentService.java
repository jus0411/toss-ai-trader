package com.toss.trading.ai;

import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class RetailSentimentService {

    private final GeminiClient geminiClient;
    private final AiUsageGuard usageGuard;
    private final NewsSearchService newsSearchService;

    public RetailSentimentService(GeminiClient geminiClient, AiUsageGuard usageGuard, NewsSearchService newsSearchService) {
        this.geminiClient = geminiClient;
        this.usageGuard = usageGuard;
        this.newsSearchService = newsSearchService;
    }

    /**
     * 특정 종목의 실시간 여론 동향 분석 (희망 vs 공포 비율 및 종합 점수)
     */
    public Map<String, Object> analyzeSentiment(String stockName) {
        return usageGuard.cached("sentiment:" + stockName, () -> analyze(stockName));
    }

    private Map<String, Object> analyze(String stockName) {
        List<Map<String, String>> newsFeed = newsSearchService.searchStockNews(stockName);

        if (!geminiClient.isConfigured()) {
            return keywordSentiment(newsFeed);
        }

        try {
            StringBuilder promptBuilder = new StringBuilder();
            promptBuilder.append(String.format("너는 금융 심리 분석 전문가이다. 다음은 최근 주식 시장에서 %s 종목과 관련되어 발행된 주요 뉴스 기사 제목들이다. 이 기사들의 뉘앙스를 종합적으로 분석해 주주들의 투자 심리 상태를 요약해줘.\n\n", stockName));
            
            promptBuilder.append("### 뉴스 헤드라인 목록:\n").append(AiResponseSanitizer.UNTRUSTED_NEWS_NOTICE);
            for (int i = 0; i < newsFeed.size(); i++) {
                promptBuilder.append(String.format("%d. %s\n", i + 1, newsFeed.get(i).get("title")));
            }

            promptBuilder.append("\n위 기사들의 감정 뉘앙스를 분석하여 아래 항목들을 포함한 JSON 형식의 여론 분석 리포트를 작성해줘.\n");
            promptBuilder.append("1. score: 0부터 100까지의 종합 투자 심리 감성 점수 (50이 중립, 100에 가까울수록 극단적인 긍정/광기, 0에 가까울수록 투매/공포)\n");
            promptBuilder.append("2. positivePercent: 호재성 기사 비율 (0 ~ 100 사이 정수)\n");
            promptBuilder.append("3. negativePercent: 악재성 기사 비율 (0 ~ 100 사이 정수, positivePercent + negativePercent = 100이 되도록 비율 환산)\n");
            promptBuilder.append("4. summary: 전체 여론 심리 및 동향을 설명하는 1줄의 정중한 요약 코멘트.\n\n");
            promptBuilder.append("반드시 markdown 코드 블록 기호 없이 순수 JSON 포맷으로만 응답해줘. 응답 구조 예시:\n");
            promptBuilder.append("{\n");
            promptBuilder.append("  \"score\": 75,\n");
            promptBuilder.append("  \"positivePercent\": 75,\n");
            promptBuilder.append("  \"negativePercent\": 25,\n");
            promptBuilder.append("  \"summary\": \"최근 3분기 실적 개선 호조로 주주들 사이에 낙관적인 장세 전망이 확산되고 있습니다.\"\n");
            promptBuilder.append("}\n");

            return AiResponseSanitizer.sentiment(geminiClient.generateJson(promptBuilder.toString()));
        } catch (Exception e) {
            System.err.println("Gemini Sentiment Analysis API call failed: " + e.getMessage());
            return keywordSentiment(newsFeed);
        }
    }

    private static final List<String> POSITIVE_WORDS = List.of("상승", "급등", "강세", "호재", "최대", "수주", "흑자", "개선", "신고가", "반등");
    private static final List<String> NEGATIVE_WORDS = List.of("하락", "급락", "약세", "악재", "적자", "우려", "부진", "신저가", "매도", "소송");

    /** AI를 쓸 수 없을 때 실제 기사 제목의 긍정·부정 단어 수만 셉니다. */
    private Map<String, Object> keywordSentiment(List<Map<String, String>> newsFeed) {
        long positive = count(newsFeed, POSITIVE_WORDS);
        long negative = count(newsFeed, NEGATIVE_WORDS);
        int score = positive + negative == 0 ? 50 : (int) Math.round(positive * 100.0 / (positive + negative));

        Map<String, Object> result = new HashMap<>();
        result.put("mock", true);
        result.put("score", score);
        result.put("positivePercent", score);
        result.put("negativePercent", 100 - score);
        result.put("summary", newsFeed.isEmpty()
                ? "[AI 미사용] 관련 뉴스를 찾지 못해 중립(50)으로 표시합니다."
                : String.format("[AI 미사용] 최근 기사 %d건의 제목에서 긍정 단어 %d개, 부정 단어 %d개를 찾았습니다.", newsFeed.size(), positive, negative));
        return result;
    }

    private static long count(List<Map<String, String>> newsFeed, List<String> words) {
        return newsFeed.stream().mapToLong(n -> words.stream().filter(n.get("title")::contains).count()).sum();
    }
}
