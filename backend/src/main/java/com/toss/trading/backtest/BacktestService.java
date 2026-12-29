package com.toss.trading.backtest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.toss.trading.strategy.impl.RsiAccumulateStrategy;
import com.toss.trading.toss.TossApiClient;
import com.toss.trading.toss.dto.TossDto;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 실제 일봉 종가로 전략을 재현합니다. 실시간 봇과 같은 조건식을 쓰고, 정수 주 매매와 수수료·거래세를 반영합니다.
 */
@Service
public class BacktestService {

    private static final double INITIAL_CASH = 10_000_000.0;
    private static final double COMMISSION_RATE = 0.00015; // 매수·매도 각각 0.015% 가정
    private static final double SELL_TAX_RATE = 0.0020;    // 매도 시 거래세 0.20% 가정
    private static final int CANDLE_COUNT = 60;
    private static final Duration ARENA_TTL = Duration.ofMinutes(10);

    private final TossApiClient apiClient;
    private final ObjectMapper objectMapper;

    private List<Map<String, Object>> arenaCache = List.of();
    private Instant arenaCachedAt = Instant.EPOCH;

    public BacktestService(TossApiClient apiClient, ObjectMapper objectMapper) {
        this.apiClient = apiClient;
        this.objectMapper = objectMapper;
    }

    public Map<String, Object> run(String symbol, String algorithmType, String parametersJson) {
        Map<String, Object> params;
        try {
            params = objectMapper.readValue(parametersJson, new TypeReference<>() {});
        } catch (Exception e) {
            return failure("전략 파라미터 형식이 올바르지 않습니다.");
        }
        return run(apiClient.getCandles(symbol, "1d", CANDLE_COUNT), algorithmType, params);
    }

    /**
     * @param candlesDesc 최신순 일봉
     */
    public Map<String, Object> run(List<TossDto.CandleDto> candlesDesc, String algorithmType, Map<String, Object> params) {
        String algorithm = String.valueOf(algorithmType).toUpperCase();
        double amount = num(params, "amount", 10000);
        double fixedQty = num(params, "quantity", 0);
        double dropPercent = num(params, "dropPercent", 5.0);
        int lookbackDays = (int) num(params, "lookbackDays", 10);
        double targetProfitPercent = num(params, "targetProfitPercent", 0);
        int shortPeriod = (int) num(params, "shortPeriod", 5);
        int longPeriod = (int) num(params, "longPeriod", 20);
        int rsiPeriod = (int) num(params, "rsiPeriod", 14);
        double rsiThreshold = num(params, "rsiThreshold", 30.0);
        long intervalDays = Math.max(1, (long) Math.ceil(num(params, "intervalMinutes", 1440) / 1440.0));

        if (java.util.stream.IntStream.of(lookbackDays, shortPeriod, longPeriod, rsiPeriod).anyMatch(p -> p < 1 || p > 195)) {
            return failure("기간 값은 1 이상 195 이하여야 합니다.");
        }
        int warmup = switch (algorithm) {
            case "ACCUMULATION" -> 0;
            case "DROP_BUY" -> lookbackDays - 1;
            case "MA_CROSS" -> Math.max(shortPeriod, longPeriod);
            case "RSI_ACCUMULATE" -> rsiPeriod + 4;
            default -> -1;
        };
        if (warmup < 0) {
            return failure("백테스팅을 지원하지 않는 전략입니다: " + algorithmType);
        }
        if (candlesDesc.size() < warmup + 5) {
            return failure("백테스팅에 필요한 과거 시세가 부족하거나 조회에 실패했습니다.");
        }

        List<TossDto.CandleDto> candles = new ArrayList<>(candlesDesc);
        Collections.reverse(candles);

        double cash = INITIAL_CASH;
        long holdings = 0;
        double cost = 0.0; // 보유분 매입 원가(수수료 포함)
        int buys = 0, sells = 0, wins = 0;
        boolean unaffordable = false;
        LocalDate lastBuyDate = null;
        List<Map<String, Object>> history = new ArrayList<>();

        for (int i = warmup; i < candles.size(); i++) {
            double close = close(candles, i);
            LocalDate date = LocalDate.parse(candles.get(i).getTimestamp().substring(0, 10));
            double avgPrice = holdings > 0 ? cost / holdings : 0.0;
            boolean buy = false;
            boolean sell = holdings > 0 && targetProfitPercent > 0 && close >= avgPrice * (1 + targetProfitPercent / 100.0);

            switch (algorithm) {
                case "ACCUMULATION" -> {
                    buy = lastBuyDate == null || ChronoUnit.DAYS.between(lastBuyDate, date) >= intervalDays;
                    sell = false;
                }
                case "DROP_BUY" -> {
                    double high = candles.subList(i - lookbackDays + 1, i + 1).stream()
                            .mapToDouble(c -> c.getHigh().doubleValue()).max().orElse(close);
                    buy = close <= high * (1 - dropPercent / 100.0);
                }
                case "MA_CROSS" -> {
                    double prevShort = ma(candles, i - 1, shortPeriod), prevLong = ma(candles, i - 1, longPeriod);
                    double curShort = ma(candles, i, shortPeriod), curLong = ma(candles, i, longPeriod);
                    buy = prevShort <= prevLong && curShort > curLong;
                    sell = holdings > 0 && prevShort >= prevLong && curShort < curLong;
                }
                default -> {
                    double rsi = RsiAccumulateStrategy.calculateRsi(candles.subList(i - warmup, i + 1), rsiPeriod);
                    buy = rsi > 0 && rsi <= rsiThreshold;
                }
            }

            // 실시간 봇과 같이 매수 신호를 먼저 평가하고, 매수 신호가 없을 때만 매도합니다.
            if (buy) {
                long qty = (long) Math.floor(fixedQty > 0 ? fixedQty : amount / close);
                double total = qty * close * (1 + COMMISSION_RATE);
                if (qty <= 0) {
                    unaffordable = true;
                } else if (total <= cash) {
                    cash -= total;
                    cost += total;
                    holdings += qty;
                    lastBuyDate = date;
                    buys++;
                }
            } else if (sell) {
                double proceeds = holdings * close * (1 - COMMISSION_RATE - SELL_TAX_RATE);
                if (proceeds > cost) {
                    wins++;
                }
                cash += proceeds;
                holdings = 0;
                cost = 0.0;
                sells++;
            }

            Map<String, Object> point = new HashMap<>();
            point.put("date", date.toString());
            point.put("totalAsset", Math.round(cash + holdings * close));
            point.put("close", close);
            history.add(point);
        }

        double finalAsset = cash + holdings * close(candles, candles.size() - 1);
        Map<String, Object> result = new HashMap<>();
        result.put("success", true);
        result.put("history", history);
        result.put("tradingDays", history.size());
        result.put("totalTrades", buys + sells);
        result.put("sellTrades", sells);
        result.put("winTrades", wins);
        result.put("winRate", sells > 0 ? Math.round(wins * 100.0 / sells) : null);
        result.put("finalAsset", Math.round(finalAsset));
        result.put("profitRate", Math.round((finalAsset - INITIAL_CASH) / INITIAL_CASH * 10000.0) / 100.0);
        if (unaffordable) {
            result.put("message", "1회 매수 금액이 1주 가격보다 작아 체결되지 않은 날이 있습니다.");
        }
        return result;
    }

    /**
     * 대표 종목에 각 전략을 적용한 실제 백테스트 순위
     */
    public synchronized List<Map<String, Object>> arena() {
        if (Instant.now().isBefore(arenaCachedAt.plus(ARENA_TTL))) {
            return arenaCache;
        }
        Map<String, String> stocks = new LinkedHashMap<>();
        stocks.put("005930", "삼성전자");
        stocks.put("000660", "SK하이닉스");
        stocks.put("352820", "하이브");

        // 고가 종목도 1주 이상 살 수 있도록 1회 300만 원으로 비교
        Map<String, Object> params = Map.of("amount", 3_000_000, "targetProfitPercent", 10.0);
        Map<String, String> strategies = new LinkedHashMap<>();
        strategies.put("RSI_ACCUMULATE", "RSI 스마트 모으기");
        strategies.put("DROP_BUY", "낙폭 과대 매수 (DROP_BUY)");
        strategies.put("MA_CROSS", "골든크로스 돌파 (MA_CROSS)");

        List<Map<String, Object>> board = new ArrayList<>();
        stocks.forEach((code, name) -> {
            List<TossDto.CandleDto> candles = apiClient.getCandles(code, "1d", CANDLE_COUNT);
            strategies.forEach((type, label) -> {
                Map<String, Object> r = run(candles, type, params);
                if (!Boolean.TRUE.equals(r.get("success"))) {
                    return;
                }
                Map<String, Object> row = new HashMap<>();
                row.put("strategy", label);
                row.put("stockName", name);
                row.put("stockCode", code);
                row.put("profitRate", r.get("profitRate"));
                row.put("totalTrades", r.get("totalTrades"));
                row.put("winRate", r.get("winRate"));
                board.add(row);
            });
        });
        board.sort(Comparator.comparingDouble((Map<String, Object> r) -> (Double) r.get("profitRate")).reversed());
        if (board.size() == stocks.size() * strategies.size()) {
            arenaCache = board;
            arenaCachedAt = Instant.now();
        }
        return board;
    }

    private static Map<String, Object> failure(String message) {
        Map<String, Object> err = new HashMap<>();
        err.put("success", false);
        err.put("message", message);
        return err;
    }

    private static double num(Map<String, Object> params, String key, double defaultValue) {
        return params.get(key) instanceof Number n ? n.doubleValue() : defaultValue;
    }

    private static double close(List<TossDto.CandleDto> candles, int index) {
        return candles.get(index).getClose().doubleValue();
    }

    private static double ma(List<TossDto.CandleDto> candles, int index, int period) {
        double sum = 0.0;
        for (int i = index - period + 1; i <= index; i++) {
            sum += close(candles, i);
        }
        return sum / period;
    }
}
