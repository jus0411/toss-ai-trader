package com.toss.trading.ai;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** AI 호출량을 제한하고 같은 종목의 분석 결과를 재사용합니다. */
@Component
public class AiUsageGuard {

    private static final Duration CACHE_TTL = Duration.ofMinutes(10);
    private static final int MAX_CALLS_PER_MINUTE = 15;

    private record Entry(Map<String, Object> value, Instant createdAt) {}

    private final Map<String, Entry> cache = new ConcurrentHashMap<>();
    private final Deque<Instant> calls = new ArrayDeque<>();

    public Map<String, Object> cached(String key, Supplier<Map<String, Object>> loader) {
        Object[] result = new Object[1];
        cache.values().removeIf(e -> e.createdAt().isBefore(Instant.now().minus(CACHE_TTL)));
        cache.compute(key, (k, old) -> {
            if (old != null) {
                result[0] = old.value();
                return old;
            }
            Map<String, Object> value = loader.get();
            result[0] = value;
            // 실패나 규칙 기반 대체 결과는 저장하지 않아 다음 요청에서 다시 시도합니다.
            return value == null || Boolean.TRUE.equals(value.get("mock")) ? null : new Entry(value, Instant.now());
        });
        @SuppressWarnings("unchecked")
        Map<String, Object> value = (Map<String, Object>) result[0];
        return value;
    }

    public synchronized void acquire() {
        Instant now = Instant.now();
        while (!calls.isEmpty() && calls.peekFirst().isBefore(now.minusSeconds(60))) {
            calls.removeFirst();
        }
        if (calls.size() >= MAX_CALLS_PER_MINUTE) {
            throw new IllegalStateException("분당 AI 호출 한도를 넘었습니다.");
        }
        calls.addLast(now);
    }
}
