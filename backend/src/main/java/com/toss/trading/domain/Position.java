package com.toss.trading.domain;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 체결 기록으로 계산한 종목별 보유 수량과 이동평균 평단가
 */
public record Position(String stockCode, String stockName, double quantity, double avgPrice) {

    /**
     * 현재 보유 수량이 남아 있는 종목만 반환합니다.
     */
    public static Map<String, Position> openPositions(List<OrderRecord> orders) {
        List<OrderRecord> filled = orders.stream()
                .filter(o -> "FILLED".equalsIgnoreCase(o.getStatus()))
                .sorted(Comparator.comparing(OrderRecord::getOrderTime))
                .toList();

        Map<String, Position> positions = new LinkedHashMap<>();
        for (OrderRecord o : filled) {
            Position cur = positions.getOrDefault(o.getStockCode(),
                    new Position(o.getStockCode(), o.getStockName(), 0.0, 0.0));
            if ("BUY".equalsIgnoreCase(o.getOrderType())) {
                double qty = cur.quantity() + o.getQuantity();
                double cost = cur.quantity() * cur.avgPrice() + o.getQuantity() * o.getPrice();
                positions.put(o.getStockCode(), new Position(o.getStockCode(), o.getStockName(), qty, cost / qty));
            } else if ("SELL".equalsIgnoreCase(o.getOrderType())) {
                double qty = Math.max(0.0, cur.quantity() - o.getQuantity());
                positions.put(o.getStockCode(), new Position(o.getStockCode(), cur.stockName(), qty, cur.avgPrice()));
            }
        }
        positions.values().removeIf(p -> p.quantity() <= 0.0);
        return positions;
    }
}
