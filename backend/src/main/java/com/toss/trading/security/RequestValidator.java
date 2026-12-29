package com.toss.trading.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/** 화면에서 들어오는 값의 형식과 범위를 검사합니다. */
@Component
public class RequestValidator {

    public static final String PORTFOLIO = "PORTFOLIO";
    private static final String REBALANCING = "REBALANCING";
    private static final Set<String> ALGORITHMS =
            Set.of("ACCUMULATION", "RSI_ACCUMULATE", "DROP_BUY", "MA_CROSS", REBALANCING);
    private static final int MAX_PARAMETERS_LENGTH = 1000;
    private static final int MAX_QUANTITY = 1_000_000;

    private record Range(double min, double max, boolean integer) {}

    private static final Map<String, Range> PARAMETER_RANGES = Map.of(
            "amount", new Range(1, 10_000_000_000.0, false),
            "quantity", new Range(1, MAX_QUANTITY, true),
            "intervalMinutes", new Range(1, 525_600, true),
            "dropPercent", new Range(0.1, 99, false),
            "lookbackDays", new Range(1, 195, true),
            "targetProfitPercent", new Range(0.1, 1000, false),
            "shortPeriod", new Range(1, 195, true),
            "longPeriod", new Range(2, 195, true),
            "rsiPeriod", new Range(2, 100, true),
            "rsiThreshold", new Range(1, 99, false));

    private final ObjectMapper objectMapper;

    public RequestValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String stockCode(String code) {
        if (code == null || !code.matches("[0-9A-Z]{6}")) {
            throw new InvalidRequestException("종목코드는 6자리여야 합니다.");
        }
        return code;
    }

    /** 태그, 따옴표, 줄바꿈이 없는 짧은 이름만 허용합니다. */
    public String stockName(String name) {
        if (name == null || !name.strip().matches("[\\p{L}\\p{N} .&()\\-+]{1,40}")) {
            throw new InvalidRequestException("종목명에 사용할 수 없는 문자가 있거나 길이가 맞지 않습니다.");
        }
        return name.strip();
    }

    public String algorithm(String type) {
        if (type == null || !ALGORITHMS.contains(type)) {
            throw new InvalidRequestException("지원하지 않는 매매 알고리즘입니다.");
        }
        return type;
    }

    public Double riskPercent(Double percent, String label, double max) {
        if (percent != null && !(percent >= 0.1 && percent <= max)) {
            throw new InvalidRequestException(String.format("%s 비율은 0.1%%에서 %.0f%% 사이여야 합니다.", label, max));
        }
        return percent;
    }

    public int quantity(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()
                || node.intValue() < 1 || node.intValue() > MAX_QUANTITY) {
            throw new InvalidRequestException("수량은 1 이상 1,000,000 이하의 정수여야 합니다.");
        }
        return node.intValue();
    }

    /** 전략 파라미터를 검사하고, 다시 직렬화한 JSON을 반환합니다. */
    public String parameters(String algorithm, String json) {
        if (json == null || json.length() > MAX_PARAMETERS_LENGTH) {
            throw new InvalidRequestException("전략 파라미터가 없거나 너무 깁니다.");
        }
        try {
            JsonNode root = objectMapper.readTree(json);
            if (root == null || !root.isObject()) {
                throw new InvalidRequestException("전략 파라미터는 JSON 객체여야 합니다.");
            }
            if (REBALANCING.equals(algorithm)) {
                checkWeights(root);
            } else {
                checkRanges(root);
            }
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        } catch (JsonProcessingException e) {
            throw new InvalidRequestException("전략 파라미터 형식이 올바르지 않습니다.");
        }
    }

    private void checkRanges(JsonNode root) {
        for (Iterator<Map.Entry<String, JsonNode>> it = root.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            Range range = PARAMETER_RANGES.get(e.getKey());
            if (range == null) {
                throw new InvalidRequestException("알 수 없는 전략 파라미터가 있습니다.");
            }
            double value = e.getValue().isNumber() ? e.getValue().doubleValue() : Double.NaN;
            if (!(value >= range.min() && value <= range.max()) || range.integer() && value != Math.rint(value)) {
                throw new InvalidRequestException(String.format("%s 값은 %s 이상 %s 이하%s여야 합니다.", e.getKey(),
                        plain(range.min()), plain(range.max()), range.integer() ? "의 정수" : ""));
            }
        }
        if (root.path("shortPeriod").asInt(5) >= root.path("longPeriod").asInt(20)
                && (root.has("shortPeriod") || root.has("longPeriod"))) {
            throw new InvalidRequestException("단기 이평선 기간은 장기 이평선 기간보다 짧아야 합니다.");
        }
    }

    private void checkWeights(JsonNode root) {
        double sum = 0;
        for (Iterator<Map.Entry<String, JsonNode>> it = root.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            stockCode(e.getKey());
            double weight = e.getValue().isNumber() ? e.getValue().doubleValue() : Double.NaN;
            if (!(weight > 0 && weight <= 100)) {
                throw new InvalidRequestException("비중은 0%보다 크고 100% 이하여야 합니다.");
            }
            sum += weight;
        }
        if (Math.abs(sum - 100) > 0.01) {
            throw new InvalidRequestException("포트폴리오 비중 합계는 100%여야 합니다.");
        }
    }

    private static String plain(double value) {
        return new java.math.BigDecimal(String.valueOf(value)).stripTrailingZeros().toPlainString();
    }
}
