package com.toss.trading.toss;

import com.toss.trading.toss.dto.TossDto;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

@Component
public class TossApiClient {

    private final WebClient webClient;
    private final TossAuthService authService;
    private final com.toss.trading.ai.RealStockPriceService realStockPriceService;

    public TossApiClient(
            WebClient.Builder webClientBuilder,
            TossAuthService authService,
            @Value("${trading.toss.base-url}") String baseUrl,
            com.toss.trading.ai.RealStockPriceService realStockPriceService) {
        this.webClient = webClientBuilder.baseUrl(baseUrl).build();
        this.authService = authService;
        this.realStockPriceService = realStockPriceService;
    }

    /**
     * 주주님의 토스증권 OpenAPI 자격 증명(tsck_live_/tssk_live_)을 직접 활용하여 공식 시세 API를 최우선으로 호출합니다.
     */
    public List<TossDto.PriceDto> getPrices(List<String> symbols) {
        if (symbols == null || symbols.isEmpty()) {
            return Collections.emptyList();
        }

        // 1. 토스증권 공식 OpenAPI /api/v1/prices 엔드포인트 최우선 직통 호출
        try {
            String token = authService.getAccessToken();
            if (token != null && !token.startsWith("mock-access-token")) {
                String symbolsParam = String.join(",", symbols);
                TossDto.PriceListResponse response = webClient.get()
                        .uri(uriBuilder -> uriBuilder.path("/api/v1/prices")
                                .queryParam("symbols", symbolsParam)
                                .build())
                        .header("Authorization", "Bearer " + token)
                        .retrieve()
                        .bodyToMono(TossDto.PriceListResponse.class)
                        .block();

                if (response != null && response.getResult() != null && !response.getResult().isEmpty()) {
                    return response.getResult();
                }
            }
        } catch (Exception e) {
            System.err.println("Toss OpenAPI getPrices direct call note: " + com.toss.trading.notification.SafeText.error(e));
        }

        // 2. 보조 실시간 시세 연동 폴백
        try {
            return realStockPriceService.getQuotes(symbols).values().stream()
                    .map(q -> new TossDto.PriceDto(q.symbol(), LocalDateTime.now().toString(), q.price(), "KRW"))
                    .toList();
        } catch (Exception e) {
            System.err.println("Fallback price service note: " + com.toss.trading.notification.SafeText.error(e));
        }

        return Collections.emptyList();
    }

    /**
     * 종목코드별 현재가. 시세를 구하지 못한 종목은 결과에 포함하지 않습니다.
     */
    public java.util.Map<String, BigDecimal> getPriceMap(java.util.Collection<String> symbols) {
        java.util.Map<String, BigDecimal> map = new java.util.HashMap<>();
        for (TossDto.PriceDto p : getPrices(List.copyOf(symbols))) {
            if (p.getSymbol() != null && p.getLastPrice() != null) {
                map.put(p.getSymbol(), p.getLastPrice());
            }
        }
        return map;
    }

    /**
     * 주주님의 토스증권 OpenAPI 자격 증명을 사용하여 토스 공식 캔들 시세 API를 최우선으로 호출합니다.
     */
    public List<TossDto.CandleDto> getCandles(String symbol, String interval, int count) {
        // 전략과 백테스트는 일봉만 사용합니다.
        if (!"1d".equals(interval)) {
            return Collections.emptyList();
        }

        // 1. 토스증권 공식 OpenAPI /api/v1/candles 엔드포인트 최우선 직통 호출
        try {
            String token = authService.getAccessToken();
            if (token != null && !token.startsWith("mock-access-token")) {
                TossDto.CandleListResponse response = webClient.get()
                        .uri(uriBuilder -> uriBuilder.path("/api/v1/candles")
                                .queryParam("symbol", symbol)
                                .queryParam("interval", interval)
                                .queryParam("count", count)
                                .build())
                        .header("Authorization", "Bearer " + token)
                        .retrieve()
                        .bodyToMono(TossDto.CandleListResponse.class)
                        .block();

                if (response != null && response.getResult() != null && response.getResult().getCandles() != null && !response.getResult().getCandles().isEmpty()) {
                    return response.getResult().getCandles();
                }
            }
        } catch (Exception e) {
            System.err.println("Toss OpenAPI getCandles direct call note: " + com.toss.trading.notification.SafeText.error(e));
        }

        // 2. 보조 캔들 시세 연동
        try {
            List<TossDto.CandleDto> realCandles = realStockPriceService.getRealCandles(symbol, count);
            if (realCandles != null && !realCandles.isEmpty()) {
                return realCandles;
            }
        } catch (Exception e) {
            System.err.println("Fallback candle service note: " + com.toss.trading.notification.SafeText.error(e));
        }

        return Collections.emptyList();
    }
}
