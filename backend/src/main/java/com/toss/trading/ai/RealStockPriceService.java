package com.toss.trading.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.toss.trading.toss.dto.TossDto;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.net.URI;
import java.util.*;

/**
 * 네이버 금융의 실제 시세를 조회합니다. 조회에 실패하면 값을 지어내지 않고 결과에서 제외합니다.
 */
@Service
public class RealStockPriceService {

    private static final int PAGE_SIZE = 60;
    private static final int MAX_CANDLES = 200;

    public record Quote(String symbol, String name, BigDecimal price, double changePercent, long volume) {}

    private final WebClient webClient;
    private final ObjectMapper objectMapper;

    public RealStockPriceService(WebClient.Builder webClientBuilder, ObjectMapper objectMapper) {
        this.webClient = webClientBuilder
                .defaultHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                .build();
        this.objectMapper = objectMapper;
    }

    /**
     * 여러 종목의 현재가, 등락률, 누적 거래량을 한 번에 조회합니다.
     */
    public Map<String, Quote> getQuotes(Collection<String> symbols) {
        List<String> valid = symbols.stream().filter(RealStockPriceService::isStockCode).distinct().toList();
        Map<String, Quote> quotes = new LinkedHashMap<>();
        if (valid.isEmpty()) {
            return quotes;
        }
        try {
            JsonNode root = fetch("https://polling.finance.naver.com/api/realtime/domestic/stock/" + String.join(",", valid));
            for (JsonNode n : root.path("datas")) {
                try {
                    double ratio = n.path("fluctuationsRatio").asDouble();
                    if ("FALLING".equals(n.path("compareToPreviousPrice").path("name").asText())
                            || "하락".equals(n.path("compareToPreviousPrice").path("text").asText())) {
                        ratio = -Math.abs(ratio);
                    }
                    String symbol = n.path("itemCode").asText();
                    BigDecimal price = number(n, "closePrice");
                    if (price.signum() > 0) {
                        quotes.put(symbol, new Quote(symbol, n.path("stockName").asText(), price, ratio,
                                number(n, "accumulatedTradingVolume").longValue()));
                    }
                } catch (NumberFormatException e) {
                    System.err.println("Invalid Naver quote skipped: " + n.path("itemCode").asText());
                }
            }
        } catch (Exception e) {
            System.err.println("Failed to fetch quotes from Naver: " + e.getMessage());
        }
        return quotes;
    }

    /**
     * 실제 일봉을 최신순(0번이 가장 최근)으로 반환합니다. 실패하면 빈 목록을 반환합니다.
     */
    public List<TossDto.CandleDto> getRealCandles(String symbol, int count) {
        if (!isStockCode(symbol) || count <= 0) {
            return List.of();
        }
        int wanted = Math.min(count, MAX_CANDLES);
        List<TossDto.CandleDto> candles = new ArrayList<>();
        try {
            for (int page = 1; candles.size() < wanted; page++) {
                JsonNode rows = fetch(String.format(
                        "https://m.stock.naver.com/api/stock/%s/price?pageSize=%d&page=%d", symbol, PAGE_SIZE, page));
                for (JsonNode n : rows) {
                    TossDto.CandleDto c = new TossDto.CandleDto();
                    c.setTimestamp(n.path("localTradedAt").asText() + "T00:00:00+09:00");
                    c.setOpenPrice(number(n, "openPrice"));
                    c.setHighPrice(number(n, "highPrice"));
                    c.setLowPrice(number(n, "lowPrice"));
                    c.setClosePrice(number(n, "closePrice"));
                    c.setVolume(number(n, "accumulatedTradingVolume"));
                    c.setCurrency("KRW");
                    candles.add(c);
                }
                if (rows.size() < PAGE_SIZE) {
                    break;
                }
            }
        } catch (Exception e) {
            System.err.println("Failed to fetch daily candles from Naver for " + symbol + ": " + e.getMessage());
            return List.of();
        }
        return new ArrayList<>(candles.subList(0, Math.min(wanted, candles.size())));
    }

    private JsonNode fetch(String url) throws Exception {
        String body = webClient.get().uri(URI.create(url)).retrieve().bodyToMono(String.class).block();
        return objectMapper.readTree(body);
    }

    private static BigDecimal number(JsonNode node, String field) {
        return new BigDecimal(node.path(field).asText().replace(",", ""));
    }

    private static boolean isStockCode(String symbol) {
        return symbol != null && symbol.matches("[0-9A-Z]{6}");
    }
}
