package com.toss.trading;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toss.trading.ai.NewsSearchService;
import com.toss.trading.ai.TradingDiaryService;
import com.toss.trading.domain.*;
import com.toss.trading.email.EmailService;
import com.toss.trading.event.EventDrivenTradingService;
import com.toss.trading.notification.NotificationService;
import com.toss.trading.repository.*;
import com.toss.trading.risk.*;
import com.toss.trading.scheduler.TradingScheduler;
import com.toss.trading.strategy.impl.AccumulationStrategy;
import com.toss.trading.toss.TossApiClient;
import com.toss.trading.toss.impl.MockTossOrderService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 실제 SQLite 파일 위에서 30초 주기 매매 루프를 직접 실행해 검증합니다. */
@DataJpaTest(showSql = false)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({MockTossOrderService.class, AssetValuationService.class, JacksonAutoConfiguration.class})
class MockTradingTest {

    private static final String A = "005930";
    private static final String B = "000660";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        String file = Files.createTempDirectory("toss-test").resolve("test.db").toString();
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + file);
    }

    @Autowired TradingBotRepository bots;
    @Autowired OrderRecordRepository orders;
    @Autowired AssetHistoryRepository assets;
    @Autowired MockTossOrderService orderService;
    @Autowired AssetValuationService valuation;
    @Autowired ObjectMapper mapper;

    final Map<String, BigDecimal> prices = new ConcurrentHashMap<>();
    final TossApiClient api = mock(TossApiClient.class);
    final NewsSearchService news = mock(NewsSearchService.class);
    final NotificationService notifications = mock(NotificationService.class);
    TradingScheduler scheduler;

    @BeforeEach
    void setUp() {
        orders.deleteAll();
        assets.deleteAll();
        bots.deleteAll();
        prices.clear();
        price(A, 100_000);
        price(B, 200_000);
        when(api.getPriceMap(any())).thenAnswer(i -> new HashMap<>(prices));

        scheduler = new TradingScheduler(bots, orders, assets, api, orderService, notifications,
                List.of(new AccumulationStrategy(mapper)), mapper, valuation, mock(TradingDiaryService.class),
                new AccountKillSwitchService(bots, assets, orders, orderService),
                new EventDrivenTradingService(bots, assets, orderService, orders, news, notifications, true),
                mock(EmailService.class), new CircuitBreakerService(bots, orders, mock(EmailService.class)));
    }

    @Test
    void 매수해도_총자산은_그대로이고_킬스위치가_발동하지_않는다() {
        bot(A, "ACCUMULATION", "{\"quantity\": 50, \"intervalMinutes\": 1440}", null, null);

        scheduler.runAutoTradingLoop();
        assertThat(latest().getCashBalance()).isEqualTo(5_000_000);
        assertThat(latest().getTotalAsset()).isEqualTo(10_000_000);

        scheduler.runAutoTradingLoop();
        assertThat(isActive(A)).isTrue();
        assertThat(quantity(A)).isEqualTo(50);
    }

    @Test
    void 봇이_없는_보유종목도_현재가로_평가한다() {
        buy(A, 50);
        price(A, 102_000);
        scheduler.runAutoTradingLoop();
        assertThat(latest().getTotalAsset()).isEqualTo(10_100_000);

        prices.remove(A); // 시세 조회 실패 시 0원이 아니라 평단가로 평가
        scheduler.runAutoTradingLoop();
        assertThat(latest().getTotalAsset()).isEqualTo(10_000_000);
        assertThat(quantity(A)).isEqualTo(50);
    }

    @Test
    void 킬스위치는_모든_보유종목을_청산하고_재가동하면_바로_재발동하지_않는다() {
        bot("PORTFOLIO", "REBALANCING", "{\"005930\": 100}", null, null);
        buy(A, 90);
        price(A, 85_000); // 총자산 -13.5%

        scheduler.runAutoTradingLoop();
        assertThat(isActive("PORTFOLIO")).isFalse();
        assertThat(quantity(A)).isZero();
        assertThat(latest().getTotalAsset()).isEqualTo(8_650_000);

        TradingBot restarted = bots.findByStockCode("PORTFOLIO").orElseThrow();
        restarted.setActive(true);
        bots.save(restarted);
        scheduler.runAutoTradingLoop();
        assertThat(isActive("PORTFOLIO")).isTrue();
    }

    @Test
    void 전일_대비_7퍼센트_손실이면_킬스위치가_발동한다() {
        AssetHistory yesterday = new AssetHistory();
        yesterday.setRecordDate(LocalDate.now().minusDays(1));
        yesterday.setRecordTime(LocalDateTime.now().minusDays(1));
        yesterday.setCashBalance(10_000_000.0);
        yesterday.setStockEvaluation(0.0);
        yesterday.setTotalAsset(10_000_000.0);
        assets.save(yesterday);
        bot(B, "ACCUMULATION", "{\"quantity\": 1}", null, null);
        buy(A, 80);
        price(A, 90_000); // -8%

        scheduler.runAutoTradingLoop();
        assertThat(isActive(B)).isFalse();
        assertThat(quantity(A)).isZero();
        assertThat(assets.findAllByOrderByRecordTimeAscIdAsc().get(0).getTotalAsset()).isEqualTo(10_000_000);
    }

    @Test
    void 손절_기준에_닿으면_실제로_매도하고_봇을_멈춘다() {
        bot(A, "ACCUMULATION", "{\"quantity\": 1}", 3.0, null);
        buy(A, 10);
        price(A, 97_000);

        scheduler.runAutoTradingLoop();
        assertThat(quantity(A)).isZero();
        assertThat(isActive(A)).isFalse();
    }

    @Test
    void 손절을_끈_봇은_5퍼센트_하락시_매도_없이_정지한다() {
        bot(A, "ACCUMULATION", "{\"quantity\": 1}", null, null);
        buy(A, 10);
        price(A, 95_000);

        scheduler.runAutoTradingLoop();
        assertThat(quantity(A)).isEqualTo(10);
        assertThat(isActive(A)).isFalse();
    }

    @Test
    void 익절하면_매도하고_봇은_계속_가동한다() {
        bot(A, "ACCUMULATION", "{\"quantity\": 1}", 3.0, 5.0);
        buy(A, 10);
        price(A, 105_000);

        scheduler.runAutoTradingLoop();
        assertThat(quantity(A)).isZero();
        assertThat(isActive(A)).isTrue();
    }

    @Test
    void 리밸런싱은_초과분만_매도한다() {
        bot("PORTFOLIO", "REBALANCING", "{\"005930\": 50, \"000660\": 50}", null, null);
        buy(A, 80);

        scheduler.runAutoTradingLoop();
        assertThat(quantity(A)).isEqualTo(50);
        assertThat(quantity(B)).isEqualTo(25);
        assertThat(latest().getTotalAsset()).isEqualTo(10_000_000);

        scheduler.runAutoTradingLoop();
        assertThat(isActive("PORTFOLIO")).isTrue();
    }

    @Test
    void 뉴스_매수는_해당_종목의_최근_기사에만_반응하고_하루_한_번만_산다() {
        TradingBot bot = bot(A, "MANUAL", "{}", null, null);
        String now = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(java.time.ZoneOffset.UTC));
        String old = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(java.time.ZoneOffset.UTC).minusDays(3));

        when(news.searchStockNews(any())).thenReturn(List.of(
                Map.of("title", "다른회사 대규모 수주", "date", now),
                Map.of("title", bot.getStockName() + " 대규모 수주", "date", old)));
        scheduler.runAutoTradingLoop();
        assertThat(quantity(A)).isZero();

        when(news.searchStockNews(any())).thenReturn(List.of(Map.of("title", bot.getStockName() + " 대규모 수주", "date", now)));
        scheduler.runAutoTradingLoop();
        assertThat(quantity(A)).isEqualTo(10);

        // 재시작으로 메모리 캐시가 비어도 다시 사지 않음
        new EventDrivenTradingService(bots, assets, orderService, orders, news, notifications, true).scanAndTriggerEventTrading(prices);
        assertThat(quantity(A)).isEqualTo(10);
    }

    @Test
    void 뉴스_자동매수가_꺼져_있으면_알림만_보내고_태그는_무력화한다() {
        bot(A, "MANUAL", "{}", null, null);
        String now = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(java.time.ZoneOffset.UTC));
        when(news.searchStockNews(any())).thenReturn(List.of(
                Map.of("title", "종목" + A + " 대규모 수주 <a href='http://evil'>x</a>", "date", now)));

        new EventDrivenTradingService(bots, assets, orderService, orders, news, notifications, false)
                .scanAndTriggerEventTrading(prices);

        assertThat(quantity(A)).isZero();
        verify(notifications).sendTelegramMessage(argThat(m -> m.contains("대규모 수주") && !m.contains("<a ")));
    }

    @Test
    void 보유량보다_많이_팔면_거부한다() {
        buy(A, 2);
        TradingBot bot = new TradingBot();
        bot.setStockCode(A);
        bot.setStockName("종목" + A);
        assertThat(orderService.executeSell(bot, prices.get(A), BigDecimal.valueOf(999))).isNull();
        assertThat(quantity(A)).isEqualTo(2);
        assertThat(orderService.executeSell(bot, prices.get(A), BigDecimal.ONE)).isNotNull();
        assertThat(quantity(A)).isEqualTo(1);
    }

    @Test
    void 실행_중에_사용자가_끈_봇은_다시_켜지지_않는다() {
        TradingBot bot = bot(A, "ACCUMULATION", "{\"quantity\": 1}", null, null);
        when(news.searchStockNews(any())).thenAnswer(i -> {
            TradingBot stopped = bots.findById(bot.getId()).orElseThrow();
            stopped.setActive(false);
            bots.save(stopped);
            return List.of();
        });
        scheduler.runAutoTradingLoop();
        assertThat(isActive(A)).isFalse();
        assertThat(quantity(A)).isZero();
    }

    @Test
    void 동시에_주문하고_재평가해도_잠금_오류나_현금_유실이_없다() throws Exception {
        valuation.revalue(prices);
        ExecutorService pool = Executors.newFixedThreadPool(6);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            futures.add(pool.submit(() -> buy(A, 1)));
            futures.add(pool.submit(() -> valuation.revalue(prices)));
        }
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();
        valuation.revalue(prices);
        assertThat(quantity(A)).isEqualTo(30);
        assertThat(latest().getCashBalance()).isEqualTo(7_000_000);
        assertThat(latest().getTotalAsset()).isEqualTo(10_000_000);
    }

    private void price(String code, long value) {
        prices.put(code, BigDecimal.valueOf(value));
    }

    private TradingBot bot(String code, String type, String params, Double stopLoss, Double takeProfit) {
        TradingBot bot = new TradingBot();
        bot.setStockCode(code);
        bot.setStockName("종목" + code);
        bot.setAlgorithmType(type);
        bot.setParameters(params);
        bot.setStopLossPercent(stopLoss);
        bot.setTakeProfitPercent(takeProfit);
        bot.setActive(true);
        return bots.save(bot);
    }

    private OrderRecord buy(String code, int qty) {
        TradingBot bot = new TradingBot();
        bot.setStockCode(code);
        bot.setStockName("종목" + code);
        BigDecimal price = prices.get(code);
        return orderService.executeBuy(bot, price, price.multiply(BigDecimal.valueOf(qty)));
    }

    private double quantity(String code) {
        Position p = Position.openPositions(orders.findAllByOrderByOrderTimeDesc()).get(code);
        return p == null ? 0 : p.quantity();
    }

    private boolean isActive(String code) {
        return bots.findByStockCode(code).orElseThrow().isActive();
    }

    private AssetHistory latest() {
        return assets.findFirstByOrderByRecordTimeDescIdDesc().orElseThrow();
    }
}
