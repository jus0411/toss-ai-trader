package com.toss.trading.risk;

import com.toss.trading.domain.AssetHistory;
import com.toss.trading.domain.OrderRecord;
import com.toss.trading.domain.Position;
import com.toss.trading.repository.AssetHistoryRepository;
import com.toss.trading.repository.OrderRecordRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 가상 계좌의 주식 평가액과 총자산을 현재가로 다시 계산합니다.
 */
@Service
public class AssetValuationService {

    public static final double INITIAL_CASH = 10_000_000.0;

    private final AssetHistoryRepository assetHistoryRepository;
    private final OrderRecordRepository orderRepository;
    private final TransactionTemplate transactionTemplate;

    public AssetValuationService(AssetHistoryRepository assetHistoryRepository,
                                 OrderRecordRepository orderRepository,
                                 PlatformTransactionManager transactionManager) {
        this.assetHistoryRepository = assetHistoryRepository;
        this.orderRepository = orderRepository;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 최신 자산 기록을 현재가로 갱신합니다. 날짜가 바뀌었으면 전일 기록을 보존하고 오늘 기록을 새로 만듭니다.
     * 현재가를 모르는 보유 종목은 0원이 아니라 평단가로 평가합니다.
     */
    public AssetHistory revalue(Map<String, BigDecimal> currentPrices) {
        return transactionTemplate.execute(status -> {
            LocalDate today = LocalDate.now();
            AssetHistory latest = assetHistoryRepository.findFirstByOrderByRecordTimeDescIdDesc().orElse(null);
            double cash = latest != null ? latest.getCashBalance() : INITIAL_CASH;

            AssetHistory target = latest;
            if (target == null || !today.equals(target.getRecordDate())) {
                target = new AssetHistory();
                target.setRecordDate(today);
                target.setRecordTime(LocalDateTime.now());
                target.setCashBalance(cash);
            }

            double evaluation = 0.0;
            for (Position p : Position.openPositions(orderRepository.findAllByOrderByOrderTimeDesc()).values()) {
                BigDecimal price = currentPrices.get(p.stockCode());
                evaluation += p.quantity() * (price != null ? price.doubleValue() : p.avgPrice());
            }
            target.setStockEvaluation(evaluation);
            target.setTotalAsset(cash + evaluation);
            return assetHistoryRepository.save(target);
        });
    }

    /**
     * 전일 대비 비교 기준. 오늘 이전의 마지막 기록이 없으면 오늘의 첫 기록을 사용합니다.
     */
    public static AssetHistory dailyBaseline(List<AssetHistory> historyAsc) {
        LocalDate today = LocalDate.now();
        AssetHistory baseline = null;
        for (AssetHistory h : historyAsc) {
            if (h.getRecordDate().isBefore(today)) {
                baseline = h;
            }
        }
        if (baseline == null && !historyAsc.isEmpty()) {
            baseline = historyAsc.get(0);
        }
        return baseline;
    }
}
