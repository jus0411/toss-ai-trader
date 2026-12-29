package com.toss.trading.toss.dto;

import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import java.math.BigDecimal;
import java.util.List;

public class TossDto {

    // === 현재가 조회 API ===
    @Data
    public static class PriceListResponse {
        private List<PriceDto> result;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class PriceDto {
        private String symbol;
        private String timestamp;
        private BigDecimal lastPrice;
        private String currency;
    }

    // === 캔들 조회 API ===
    @Data
    public static class CandleListResponse {
        private CandlePageResponse result;
    }

    @Data
    public static class CandlePageResponse {
        private List<CandleDto> candles;
        private String nextBefore;
    }

    @Data
    public static class CandleDto {
        private String timestamp;
        private BigDecimal openPrice;
        private BigDecimal highPrice;
        private BigDecimal lowPrice;
        private BigDecimal closePrice;
        private BigDecimal volume;
        private String currency;

        // Backward compatibility overrides
        public BigDecimal getOpen() { return openPrice; }
        public BigDecimal getHigh() { return highPrice; }
        public BigDecimal getLow() { return lowPrice; }
        public BigDecimal getClose() { return closePrice; }
        
        public void setOpen(BigDecimal open) { this.openPrice = open; }
        public void setHigh(BigDecimal high) { this.highPrice = high; }
        public void setLow(BigDecimal low) { this.lowPrice = low; }
        public void setClose(BigDecimal close) { this.closePrice = close; }
    }
}
