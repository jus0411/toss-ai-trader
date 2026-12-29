package com.toss.trading;

import com.sun.net.httpserver.HttpServer;
import com.toss.trading.domain.TradingBot;
import com.toss.trading.notification.SafeText;
import com.toss.trading.repository.TradingBotRepository;
import com.toss.trading.scheduler.TradingScheduler;
import com.toss.trading.telegram.TelegramBotCommandService;
import com.toss.trading.telegram.TelegramPollingService;
import com.toss.trading.toss.TossApiClient;
import com.toss.trading.ai.RealStockPriceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.*;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** 서버를 실제로 띄우고 공격 요청을 원시 HTTP로 보내 확인합니다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SecurityTest {

    private static final String BOT = """
            {"id":%s,"stockCode":"%s","stockName":"%s","algorithmType":"ACCUMULATION","parameters":"%s",
             "stopLossPercent":%s,"active":false,"statusMessage":"forged"}""";
    private static final String OK_PARAMS = "{\\\"quantity\\\":1,\\\"intervalMinutes\\\":60}";

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        String file = Files.createTempDirectory("toss-sec").resolve("test.db").toString();
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + file);
    }

    @LocalServerPort int port;
    @Autowired TradingBotRepository bots;
    @MockitoBean TossApiClient api;
    @MockitoBean RealStockPriceService quotes;
    @MockitoBean TradingScheduler scheduler;

    @BeforeEach
    void setUp() {
        bots.deleteAll();
        when(api.getPriceMap(any())).thenReturn(Map.of("005930", BigDecimal.valueOf(100_000)));
        when(quotes.getQuotes(any())).thenReturn(Map.of());
    }

    @Test
    void 이_PC의_대시보드_요청만_통과한다() throws Exception {
        String local = "Host: localhost:" + port;
        assertThat(get(local)).isEqualTo(200);
        assertThat(get("Host: 127.0.0.1:" + port)).isEqualTo(200);
        assertThat(get(local, "Origin: http://localhost:5173", "Sec-Fetch-Site: same-site")).isEqualTo(200);

        assertThat(get("Host: evil.example:" + port, "Origin: http://evil.example:" + port)).isEqualTo(403);
        assertThat(get("Host: localhost.evil.example:" + port)).isEqualTo(403);
        assertThat(get(local, "Sec-Fetch-Site: cross-site")).isEqualTo(403);
        assertThat(get(local, "Origin: http://evil.example")).isEqualTo(403);
        assertThat(get(local, "Origin: null")).isEqualTo(403);
        assertThat(get(local, "X-Forwarded-For: 1.2.3.4")).isEqualTo(403);
    }

    @Test
    void 큰_본문과_길이를_숨긴_본문은_거부한다() throws Exception {
        assertThat(raw("POST", "/api/dashboard/bots", "", "Host: localhost:" + port, "Content-Length: 70000")).isEqualTo(413);
        assertThat(raw("POST", "/api/dashboard/bots", "0\r\n\r\n", "Host: localhost:" + port, "Transfer-Encoding: chunked")).isEqualTo(411);
    }

    @Test
    void AI_분석과_삭제된_웹훅은_GET이나_외부에서_호출할_수_없다() throws Exception {
        for (String p : new String[]{"ai-analysis", "ai-committee", "sentiment"}) {
            assertThat(raw("GET", "/api/dashboard/" + p + "?symbol=005930", "", "Host: localhost:" + port)).isEqualTo(405);
        }
        assertThat(post("/api/telegram/webhook", "{}")).isEqualTo(404);
    }

    @Test
    void id로_다른_봇을_덮어쓰거나_상태를_위조할_수_없다() throws Exception {
        assertThat(post("/api/dashboard/bots", BOT.formatted("null", "005930", "x", OK_PARAMS, "3.0"))).isEqualTo(200);
        TradingBot first = bots.findByStockCode("005930").orElseThrow();
        assertThat(first.getStockName()).isEqualTo("삼성전자"); // 입력한 이름 대신 서버 목록의 이름
        assertThat(first.getStatusMessage()).isNotEqualTo("forged");

        assertThat(post("/api/dashboard/bots", BOT.formatted(first.getId(), "000660", "x", OK_PARAMS, "3.0"))).isEqualTo(200);
        assertThat(bots.findById(first.getId()).orElseThrow().getStockCode()).isEqualTo("005930");
        assertThat(bots.count()).isEqualTo(2);
    }

    @Test
    void 잘못된_봇_설정은_저장하지_않는다() throws Exception {
        String[] bad = {
                BOT.formatted("null", "../etc", "x", OK_PARAMS, "3.0"),
                BOT.formatted("null", "999999", "<a href=x>클릭</a>", OK_PARAMS, "3.0"),
                BOT.formatted("null", "999999", "가\\n[Mock Order]", OK_PARAMS, "3.0"),
                BOT.formatted("null", "999999", "", OK_PARAMS, "3.0"),
                BOT.formatted("null", "005930", "x", OK_PARAMS, "-3.0"),
                BOT.formatted("null", "005930", "x", OK_PARAMS, "0"),
                BOT.formatted("null", "005930", "x", "{\\\"intervalMinutes\\\":0}", "3.0"),
                BOT.formatted("null", "005930", "x", "{\\\"quantity\\\":1.9}", "3.0"),
                BOT.formatted("null", "005930", "x", "{\\\"manualSellQty\\\":1}", "3.0"),
                BOT.formatted("null", "005930", "x", "[]", "3.0"),
        };
        for (String body : bad) {
            assertThat(post("/api/dashboard/bots", body)).as(body).isEqualTo(400);
        }
        assertThat(bots.count()).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"4294967297", "1.9", "0", "-1", "\"1\"", "null"})
    void 잘못된_주문_수량은_거부한다(String quantity) throws Exception {
        assertThat(order(quantity, "BUY")).isEqualTo(400);
    }

    @Test
    void 정상_주문은_통과하고_알_수_없는_주문_구분은_거부한다() throws Exception {
        assertThat(order("1", "BUY")).isEqualTo(200);
        assertThat(order("1", "HACK")).isEqualTo(400);
    }

    @Test
    void 매우_긴_숫자로_CPU를_점유할_수_없다() throws Exception {
        long start = System.nanoTime();
        post("/api/dashboard/bots", BOT.formatted("null", "005930", "x", OK_PARAMS, "\"" + "9".repeat(60_000) + "\""));
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(1500);
    }

    @ParameterizedTest
    @ValueSource(strings = {"--trading.mode=real", "--trading.mode=REAL ", "--server.address=0.0.0.0", "--server.address="})
    void 위험한_설정은_지연_초기화를_켜도_시작되지_않는다(String arg) {
        assertThatThrownBy(() -> new SpringApplication(BackendApplication.class)
                .run(arg, "--spring.main.lazy-initialization=true", "--server.port=0").close())
                .hasStackTraceContaining("사용할 수 없습니다");
    }

    @Test
    void 텔레그램은_등록된_채팅의_최근_명령만_한_번_실행한다() throws Exception {
        long now = Instant.now().getEpochSecond();
        String updates = """
                {"ok":true,"result":[
                 {"update_id":10,"message":{"text":"/sellall","date":%d,"chat":{"id":88}}},
                 {"update_id":11,"message":{"text":"/sellall","date":%d,"chat":{"id":77}}},
                 {"update_id":12,"message":{"text":"/status","date":%d,"chat":{"id":77}}}]}""".formatted(now, now - 3600, now);
        StringBuilder queries = new StringBuilder();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String q = ex.getRequestURI().getQuery();
            queries.append(q).append('\n');
            byte[] body = (q.contains("offset=0") ? updates : "{\"ok\":true,\"result\":[]}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            TelegramBotCommandService commands = mock(TelegramBotCommandService.class);
            var polling = new TelegramPollingService(commands, WebClient.builder(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), "1:TOKEN", "77");
            polling.poll();
            polling.poll();
            verify(commands).processTelegramMessage("/status", "77");
            verifyNoMoreInteractions(commands);
            assertThat(queries.toString()).contains("offset=13");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void 텔레그램_오류_로그에_봇_토큰이_남지_않는다() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> { ex.sendResponseHeaders(400, -1); ex.close(); });
        server.start();
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            new TelegramPollingService(mock(TelegramBotCommandService.class), WebClient.builder(),
                    "http://127.0.0.1:" + server.getAddress().getPort(), "1:SECRETTOKEN", "77").poll();
        } finally {
            System.setErr(original);
            server.stop(0);
        }
        assertThat(captured.toString(StandardCharsets.UTF_8)).contains("HTTP 400").doesNotContain("SECRETTOKEN");
        assertThat(SafeText.html("<a href=\"x\">")).doesNotContain("<", "\"");
    }

    private int get(String... headers) throws IOException {
        return raw("GET", "/api/dashboard/bots", "", headers);
    }

    private int post(String path, String body) throws IOException {
        return raw("POST", path, body, "Host: localhost:" + port, "Content-Type: application/json",
                "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length);
    }

    private int order(String quantity, String type) throws IOException {
        return post("/api/dashboard/orders/manual",
                "{\"stockCode\":\"005930\",\"stockName\":\"x\",\"orderType\":\"" + type + "\",\"quantity\":" + quantity + "}");
    }

    /** Host, Origin 헤더를 자유롭게 바꿀 수 있도록 소켓으로 직접 요청합니다. */
    private int raw(String method, String path, String body, String... headers) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(15_000);
            String head = method + " " + path + " HTTP/1.1\r\n" + String.join("\r\n", headers) + "\r\nConnection: close\r\n\r\n";
            socket.getOutputStream().write((head + body).getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            String status = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
            return Integer.parseInt(status.split(" ")[1]);
        }
    }
}
