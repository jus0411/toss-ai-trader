package com.toss.trading.risk;

import com.toss.trading.domain.AssetHistory;
import com.toss.trading.domain.Position;
import com.toss.trading.domain.TradingBot;
import com.toss.trading.repository.AssetHistoryRepository;
import com.toss.trading.repository.OrderRecordRepository;
import com.toss.trading.repository.TradingBotRepository;
import com.toss.trading.toss.TossOrderService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Service
public class AccountKillSwitchService {

    private final TradingBotRepository botRepository;
    private final AssetHistoryRepository assetHistoryRepository;
    private final OrderRecordRepository orderRepository;
    private final TossOrderService orderService;

    // 계좌 단위 최대 낙폭 한계선 (MDD: 12% 하락 시 셧다운)
    private static final double MDD_LIMIT_PERCENT = 12.0;
    // 전일 대비 최대 손실 한계선 (전일자산 대비 7% 하락 시 셧다운)
    private static final double DAILY_LOSS_LIMIT_PERCENT = 7.0;

    public AccountKillSwitchService(TradingBotRepository botRepository,
                                     AssetHistoryRepository assetHistoryRepository,
                                     OrderRecordRepository orderRepository,
                                     TossOrderService orderService) {
        this.botRepository = botRepository;
        this.assetHistoryRepository = assetHistoryRepository;
        this.orderRepository = orderRepository;
        this.orderService = orderService;
    }

    /**
     * 전체 자산의 손실률 및 최대 낙폭을 계산하여 비상 셧다운을 실행합니다.
     * 호출 전에 AssetValuationService.revalue()로 최신 평가액을 반영해야 합니다.
     */
    public boolean checkAndTriggerShutdown(Map<String, BigDecimal> currentPrices) {
        List<AssetHistory> history = sinceLastShutdown(assetHistoryRepository.findAllByOrderByRecordTimeAscIdAsc());
        if (history.isEmpty()) {
            return false;
        }

        double current = history.get(history.size() - 1).getTotalAsset();
        double peak = history.stream().mapToDouble(AssetHistory::getTotalAsset).max().orElse(current);
        double previous = AssetValuationService.dailyBaseline(history).getTotalAsset();

        double mdd = lossPercent(peak, current);
        double dailyLoss = lossPercent(previous, current);

        String reason;
        if (mdd >= MDD_LIMIT_PERCENT) {
            reason = String.format("계좌 최대 낙폭(MDD) 임계치 초과 (현재: %.1f%% / 한계: %.1f%%)", mdd, MDD_LIMIT_PERCENT);
        } else if (dailyLoss >= DAILY_LOSS_LIMIT_PERCENT) {
            reason = String.format("전일 대비 당일 누적 손실 한계 초과 (현재: %.1f%% / 한계: %.1f%%)", dailyLoss, DAILY_LOSS_LIMIT_PERCENT);
        } else {
            return false;
        }

        System.err.println("🚨🚨🚨 [SAFETY SYSTEM] ACCOUNT KILL SWITCH TRIGGERED: " + reason);
        stopAllBots("🚨 긴급 셧다운 강제 종료: " + reason);
        liquidateAll(currentPrices);

        // 청산 이후를 새 기준점으로 삼아, 사용자가 봇을 다시 켰을 때 같은 손실로 즉시 재발동하지 않게 합니다.
        assetHistoryRepository.findFirstByOrderByRecordTimeDescIdDesc().ifPresent(latest -> {
            latest.setRiskBaseline(true);
            assetHistoryRepository.save(latest);
        });
        return true;
    }

    public void stopAllBots(String statusMessage) {
        for (TradingBot bot : botRepository.findByActive(true)) {
            bot.setActive(false);
            bot.setStatusMessage(statusMessage);
            botRepository.save(bot);
        }
    }

    /**
     * 봇 등록 여부와 관계없이 보유한 모든 종목을 전량 매도하고, 매도한 종목 수를 반환합니다.
     */
    public int liquidateAll(Map<String, BigDecimal> currentPrices) {
        int sold = 0;
        for (Position p : Position.openPositions(orderRepository.findAllByOrderByOrderTimeDesc()).values()) {
            BigDecimal price = currentPrices.get(p.stockCode());
            if (price == null) {
                System.err.println("[Emergency Liquidation] 현재가를 조회하지 못해 매도하지 못했습니다: " + p.stockCode());
                continue;
            }
            TradingBot sellBot = new TradingBot();
            sellBot.setStockCode(p.stockCode());
            sellBot.setStockName(p.stockName());
            sellBot.setAlgorithmType("LIQUIDATION");
            if (orderService.executeSell(sellBot, price) != null) {
                sold++;
            }
        }
        return sold;
    }

    private static List<AssetHistory> sinceLastShutdown(List<AssetHistory> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (Boolean.TRUE.equals(history.get(i).getRiskBaseline())) {
                return history.subList(i, history.size());
            }
        }
        return history;
    }

    private static double lossPercent(double from, double to) {
        return from > 0 ? (from - to) / from * 100.0 : 0.0;
    }
}
