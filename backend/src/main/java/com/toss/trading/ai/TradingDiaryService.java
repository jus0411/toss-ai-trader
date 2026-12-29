package com.toss.trading.ai;

import com.toss.trading.domain.OrderRecord;
import com.toss.trading.domain.TradingDiary;
import com.toss.trading.repository.OrderRecordRepository;
import com.toss.trading.repository.TradingDiaryRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

@Service
public class TradingDiaryService {

    private final TradingDiaryRepository diaryRepository;
    private final OrderRecordRepository orderRecordRepository;
    private final GeminiClient geminiClient;

    public TradingDiaryService(TradingDiaryRepository diaryRepository,
                               OrderRecordRepository orderRecordRepository,
                               GeminiClient geminiClient) {
        this.diaryRepository = diaryRepository;
        this.orderRecordRepository = orderRecordRepository;
        this.geminiClient = geminiClient;
    }

    /**
     * 당일의 매매 거래 주문 내역을 집계하여 Gemini AI 기반의 일일 투자 일지(복기록)를 작성합니다.
     */
    public synchronized TradingDiary generateDailyDiary() {
        String todayStr = LocalDate.now().format(DateTimeFormatter.ISO_DATE);
        
        // 이미 오늘의 일지가 생성되어 있다면 리턴
        if (diaryRepository.findByDiaryDate(todayStr).isPresent()) {
            return diaryRepository.findByDiaryDate(todayStr).get();
        }

        // 오늘 0시 이후 체결된 주문 검색
        LocalDateTime startOfDay = LocalDate.now().atStartOfDay();
        List<OrderRecord> todayOrders = orderRecordRepository.findAllByOrderTimeAfter(startOfDay);

        StringBuilder sb = new StringBuilder();
        sb.append(String.format("### %s 자동매매 체결 내역 요약 ###\n", todayStr));
        if (todayOrders.isEmpty()) {
            sb.append("- 오늘은 체결된 거래 내역이 존재하지 않습니다.\n");
        } else {
            for (OrderRecord o : todayOrders) {
                sb.append(String.format("- [%s] %s (%s) %s %d주 체결 (단가: ₩%,.0f원)\n",
                        o.getOrderTime().format(DateTimeFormatter.ofPattern("HH:mm:ss")),
                        o.getStockName(), o.getStockCode(), o.getOrderType(),
                        o.getQuantity().intValue(), o.getPrice()));
            }
        }

        String feedback = "";
        // API 키 유효성 검사 및 더미 처리 분기
        if (!geminiClient.isConfigured()) {
            feedback = generateMockFeedback(todayOrders);
        } else {
            try {
                String prompt = "너는 전문 주식 퀀트 트레이더이자 리스크 매니저이다. 아래 제공하는 자동매매 봇들의 일일 체결 데이터 내역을 검토한 뒤, 매수/매도 타이밍의 합리성 분석과 리스크 피드백(오답노트 성격)을 3~4문장으로 정중한 존댓말 한글 코멘트를 작성해줘.\n\n" + sb.toString();

                feedback = geminiClient.generateText(prompt);

            } catch (Exception e) {
                System.err.println("Failed to call Gemini for Trading Diary: " + e.getMessage());
                feedback = generateMockFeedback(todayOrders);
            }
        }

        TradingDiary diary = new TradingDiary();
        diary.setDiaryDate(todayStr);
        diary.setTotalTrades(todayOrders.size());
        diary.setFeedbackContent(feedback);
        diary.setRecordTime(LocalDateTime.now());

        return diaryRepository.save(diary);
    }

    private String generateMockFeedback(List<OrderRecord> orders) {
        long buys = orders.stream().filter(o -> "BUY".equalsIgnoreCase(o.getOrderType())).count();
        return String.format("[AI 미사용] 오늘 매수 %d건, 매도 %d건이 체결되었습니다. GEMINI_API_KEY를 등록하면 AI 복기 의견이 작성됩니다.",
                buys, orders.size() - buys);
    }
}
