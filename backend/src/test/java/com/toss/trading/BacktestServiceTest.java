package com.toss.trading;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toss.trading.backtest.BacktestService;
import com.toss.trading.toss.dto.TossDto;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

class BacktestServiceTest {

    private final BacktestService backtest = new BacktestService(null, new ObjectMapper());

    @Test
    void 백테스트는_손실_매도를_승리로_세지_않는다() {
        // 하락 → 반등(골든크로스 매수) → 급락(데드크로스 손실 매도)
        List<Integer> closes = new ArrayList<>(Collections.nCopies(25, 10_000));
        closes.addAll(List.of(9_900, 9_800, 9_700, 9_600, 11_500, 12_000, 12_000, 8_000, 7_000, 6_000, 6_000, 6_000));
        Map<String, Object> r = backtest.run(candles(closes), "MA_CROSS", Map.of("amount", 1_000_000));

        assertThat(r.get("sellTrades")).isEqualTo(1);
        assertThat(r.get("winTrades")).isEqualTo(0);
        assertThat(r.get("winRate")).isEqualTo(0L);
        assertThat((Double) r.get("profitRate")).isNegative();
    }

    @Test
    void 백테스트는_1주도_못_사는_금액이면_거래하지_않고_이유를_알린다() {
        Map<String, Object> r = backtest.run(candles(Collections.nCopies(30, 180_000)), "ACCUMULATION", Map.of("amount", 10_000));
        assertThat(r.get("totalTrades")).isEqualTo(0);
        assertThat(r.get("message")).isNotNull();
        assertThat(r.get("winRate")).isNull();
    }

    @Test
    void 시세가_없으면_백테스트는_실패로_응답한다() {
        assertThat(backtest.run(List.of(), "DROP_BUY", Map.of()).get("success")).isEqualTo(false);
    }

    @Test
    void 지나치게_큰_기간은_거부한다() {
        Map<String, Object> r = backtest.run(candles(Collections.nCopies(30, 1000)), "DROP_BUY", Map.of("lookbackDays", 2147483647));
        assertThat(r.get("success")).isEqualTo(false);
    }

    private static List<TossDto.CandleDto> candles(List<Integer> closesAscending) {
        List<TossDto.CandleDto> list = new ArrayList<>();
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int i = 0; i < closesAscending.size(); i++) {
            TossDto.CandleDto c = new TossDto.CandleDto();
            BigDecimal close = BigDecimal.valueOf(closesAscending.get(i));
            c.setTimestamp(start.plusDays(i) + "T00:00:00+09:00");
            c.setClosePrice(close);
            c.setHighPrice(close);
            list.add(0, c);
        }
        return list;
    }
}
