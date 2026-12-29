package com.toss.trading.ai;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AiResponseSanitizerTest {

    @Test
    void 조작된_수치는_허용_범위로_맞추고_모르는_항목은_버린다() {
        Map<String, Object> raw = new HashMap<>(Map.of(
                "rating", "recommend", "recommendedPrice", 1, "recommendedAmount", 9e15, "recommendedQuantity", 999999,
                "recommendedParameters", Map.of("stopLossPercent", 90, "amount", "x"),
                "alternativeStocks", List.of(Map.of("code", "../../x"), Map.of("code", "000660", "name", "SK하이닉스")),
                "evil", "value"));
        Map<String, Object> safe = AiResponseSanitizer.report(raw, 10_000, 1_000_000);

        assertThat(safe).doesNotContainKey("evil");
        assertThat(safe.get("recommendedPrice")).isEqualTo(10_000L);
        assertThat(safe.get("recommendedAmount")).isEqualTo(200_000L);
        assertThat(safe.get("recommendedQuantity")).isEqualTo(20L);
        assertThat(((Map<?, ?>) safe.get("recommendedParameters")).get("stopLossPercent")).isEqualTo(6.0);
        assertThat((List<?>) safe.get("alternativeStocks")).hasSize(1);
        assertThatThrownBy(() -> AiResponseSanitizer.report(Map.of("rating", "BUY NOW"), 1, 1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 분당_한도를_넘는_AI_호출은_막고_성공한_결과는_재사용한다() {
        AiUsageGuard guard = new AiUsageGuard();
        int[] loads = {0};
        for (int i = 0; i < 3; i++) {
            guard.cached("a", () -> { loads[0]++; return Map.of("rating", "HOLD"); });
            guard.cached("b", () -> { loads[0]++; return Map.of("mock", true); });
        }
        assertThat(loads[0]).isEqualTo(1 + 3);

        for (int i = 0; i < 15; i++) guard.acquire();
        assertThatThrownBy(guard::acquire).isInstanceOf(IllegalStateException.class);
    }
}
