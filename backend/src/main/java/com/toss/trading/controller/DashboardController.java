package com.toss.trading.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toss.trading.domain.AssetHistory;
import com.toss.trading.domain.OrderRecord;
import com.toss.trading.domain.TradingBot;
import com.toss.trading.repository.AssetHistoryRepository;
import com.toss.trading.repository.OrderRecordRepository;
import com.toss.trading.repository.TradingBotRepository;
import com.toss.trading.toss.TossApiClient;
import com.toss.trading.toss.dto.TossDto;
import com.toss.trading.ai.GeminiAiService;
import com.toss.trading.security.InvalidRequestException;
import com.toss.trading.security.RequestValidator;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.toss.trading.toss.TossOrderService;
import com.toss.trading.ai.TradingDiaryService;
import com.toss.trading.repository.TradingDiaryRepository;
import com.toss.trading.domain.TradingDiary;

@RestController
@RequestMapping("/api/dashboard")
@CrossOrigin(origins = "http://localhost:5173") // React Vite 기본 포트 허용
public class DashboardController {

    private final TradingBotRepository botRepository;
    private final OrderRecordRepository orderRepository;
    private final AssetHistoryRepository assetHistoryRepository;
    private final TossApiClient apiClient;
    private final ObjectMapper objectMapper;
    private final GeminiAiService geminiAiService;
    private final TossOrderService orderService;
    private final TradingDiaryService tradingDiaryService;
    private final TradingDiaryRepository tradingDiaryRepository;
    private final com.toss.trading.notification.NotificationService notificationService;
    private final com.toss.trading.ai.RetailSentimentService retailSentimentService;
    private final com.toss.trading.ai.AiCommitteeService aiCommitteeService;
    private final com.toss.trading.ai.AiChatService aiChatService;
    private final com.toss.trading.ai.RealStockPriceService realStockPriceService;
    private final com.toss.trading.backtest.BacktestService backtestService;
    private final RequestValidator validator;

    public DashboardController(
            TradingBotRepository botRepository,
            OrderRecordRepository orderRepository,
            AssetHistoryRepository assetHistoryRepository,
            TossApiClient apiClient,
            ObjectMapper objectMapper,
            GeminiAiService geminiAiService,
            TossOrderService orderService,
            TradingDiaryService tradingDiaryService,
            TradingDiaryRepository tradingDiaryRepository,
            com.toss.trading.notification.NotificationService notificationService,
            com.toss.trading.ai.RetailSentimentService retailSentimentService,
            com.toss.trading.ai.AiCommitteeService aiCommitteeService,
            com.toss.trading.ai.AiChatService aiChatService,
            com.toss.trading.ai.RealStockPriceService realStockPriceService,
            com.toss.trading.backtest.BacktestService backtestService,
            RequestValidator validator) {
        this.botRepository = botRepository;
        this.orderRepository = orderRepository;
        this.assetHistoryRepository = assetHistoryRepository;
        this.apiClient = apiClient;
        this.objectMapper = objectMapper;
        this.geminiAiService = geminiAiService;
        this.orderService = orderService;
        this.tradingDiaryService = tradingDiaryService;
        this.tradingDiaryRepository = tradingDiaryRepository;
        this.notificationService = notificationService;
        this.retailSentimentService = retailSentimentService;
        this.aiCommitteeService = aiCommitteeService;
        this.aiChatService = aiChatService;
        this.realStockPriceService = realStockPriceService;
        this.backtestService = backtestService;
        this.validator = validator;
    }

    /**
     * 자산 현황 및 수익률 추이 조회
     */
    @GetMapping("/summary")
    public Map<String, Object> getAssetSummary() {
        List<AssetHistory> history = assetHistoryRepository.findAllByOrderByRecordTimeAscIdAsc();
        
        // 데이터가 아예 없으면 초기화
        if (history.isEmpty()) {
            AssetHistory initial = new AssetHistory();
            initial.setRecordDate(LocalDate.now());
            initial.setRecordTime(java.time.LocalDateTime.now());
            initial.setCashBalance(10_000_000.0);
            initial.setStockEvaluation(0.0);
            initial.setTotalAsset(10_000_000.0);
            assetHistoryRepository.save(initial);
            history = List.of(initial);
        }

        AssetHistory latest = history.get(history.size() - 1);
        
        // 가상 모드인 경우 보유 주식 목록도 리턴하여 차트 구성에 도움을 줌
        // DB 체결 기준으로 가상 보유량 산출
        List<OrderRecord> orders = orderRepository.findAllByOrderByOrderTimeDesc();
        Map<String, String> nameMap = new HashMap<>();
        
        // 이동평균 평단가(Moving Average Cost) 계산을 위한 시계열 순 정렬
        List<OrderRecord> chronologicalOrders = new ArrayList<>(orders);
        Collections.reverse(chronologicalOrders);
        
        Map<String, BigDecimal> avgPriceMap = new HashMap<>(); // 종목별 평단가
        Map<String, BigDecimal> currentQtyMap = new HashMap<>(); // 종목별 현재 잔고 수량
        Map<String, BigDecimal> currentCostMap = new HashMap<>(); // 종목별 현재 원가
        
        for (OrderRecord o : chronologicalOrders) {
            if (!"FILLED".equalsIgnoreCase(o.getStatus())) continue;
            String code = o.getStockCode();
            BigDecimal price = BigDecimal.valueOf(o.getPrice());
            BigDecimal qty = BigDecimal.valueOf(o.getQuantity());
            
            nameMap.put(code, o.getStockName());
            BigDecimal curQty = currentQtyMap.getOrDefault(code, BigDecimal.ZERO);
            BigDecimal curCost = currentCostMap.getOrDefault(code, BigDecimal.ZERO);
            
            if ("BUY".equalsIgnoreCase(o.getOrderType())) {
                BigDecimal newQty = curQty.add(qty);
                BigDecimal newCost = curCost.add(price.multiply(qty));
                currentQtyMap.put(code, newQty);
                currentCostMap.put(code, newCost);
                if (newQty.compareTo(BigDecimal.ZERO) > 0) {
                    avgPriceMap.put(code, newCost.divide(newQty, 2, RoundingMode.HALF_UP));
                } else {
                    avgPriceMap.put(code, BigDecimal.ZERO);
                }
            } else if ("SELL".equalsIgnoreCase(o.getOrderType())) {
                BigDecimal newQty = curQty.subtract(qty);
                if (newQty.compareTo(BigDecimal.ZERO) < 0) newQty = BigDecimal.ZERO;
                
                BigDecimal avgPrice = avgPriceMap.getOrDefault(code, BigDecimal.ZERO);
                BigDecimal newCost = avgPrice.multiply(newQty);
                
                currentQtyMap.put(code, newQty);
                currentCostMap.put(code, newCost);
            }
        }

        List<Map<String, Object>> holdingItems = currentQtyMap.entrySet().stream()
                .filter(entry -> entry.getValue().compareTo(BigDecimal.ZERO) > 0)
                .map(entry -> {
                    Map<String, Object> item = new HashMap<>();
                    item.put("symbol", entry.getKey());
                    item.put("name", nameMap.get(entry.getKey()));
                    item.put("quantity", entry.getValue());
                    item.put("avgPrice", avgPriceMap.getOrDefault(entry.getKey(), BigDecimal.ZERO));
                    return item;
                })
                .toList();

        Map<String, Object> response = new HashMap<>();
        response.put("latestAsset", latest);
        response.put("history", history);
        response.put("previousTotalAsset", com.toss.trading.risk.AssetValuationService.dailyBaseline(history).getTotalAsset());
        response.put("holdings", holdingItems);
        return response;
    }

    /**
     * 최근 주문 내역 조회
     */
    @GetMapping("/orders")
    public List<OrderRecord> getOrders() {
        return orderRepository.findAllByOrderByOrderTimeDesc();
    }

    /**
     * 등록된 봇 목록 조회
     */
    @GetMapping("/bots")
    public List<TradingBot> getBots() {
        return botRepository.findAll();
    }

    /**
     * 봇 등록 또는 수정
     */
    @PostMapping("/bots")
    public TradingBot saveOrUpdateBot(@RequestBody BotRequest request) {
        TradingBot bot = botRepository.findByStockCode(botCode(request)).orElseGet(TradingBot::new);
        return botRepository.save(apply(request, bot));
    }

    /**
     * 봇 상세 수정 API
     */
    @PutMapping("/bots/{id}")
    public TradingBot updateBot(@PathVariable Long id, @RequestBody BotRequest request) {
        TradingBot bot = findBot(id);
        botRepository.findByStockCode(botCode(request)).filter(other -> !other.getId().equals(id)).ifPresent(other -> {
            throw new InvalidRequestException(HttpStatus.CONFLICT, "같은 종목의 봇이 이미 있습니다.");
        });
        return botRepository.save(apply(request, bot));
    }

    private TradingBot findBot(Long id) {
        return botRepository.findById(id)
                .orElseThrow(() -> new InvalidRequestException(HttpStatus.NOT_FOUND, "봇을 찾을 수 없습니다."));
    }

    /** 리밸런싱 봇은 종목코드 대신 PORTFOLIO를 사용합니다. */
    private String botCode(BotRequest request) {
        return "REBALANCING".equals(validator.algorithm(request.algorithmType()))
                ? RequestValidator.PORTFOLIO
                : validator.stockCode(request.stockCode());
    }

    private TradingBot apply(BotRequest request, TradingBot bot) {
        String code = botCode(request);
        bot.setParameters(validator.parameters(request.algorithmType(), request.parameters()));
        bot.setStopLossPercent(validator.riskPercent(request.stopLossPercent(), "손절", 99));
        bot.setTakeProfitPercent(validator.riskPercent(request.takeProfitPercent(), "익절", 1000));
        bot.setStockName(RequestValidator.PORTFOLIO.equals(code) ? "자산 배분 포트폴리오" : resolveStockName(code, request.stockName()));
        bot.setStockCode(code);
        bot.setAlgorithmType(request.algorithmType());
        bot.setActive(request.active());
        if (!bot.isActive()) {
            bot.setStatusMessage("정지됨 / 감시 대기");
        }
        return bot;
    }

    /** 종목명은 서버 목록이나 시세 조회 결과를 우선하고, 둘 다 없을 때만 검사한 입력값을 씁니다. */
    private String resolveStockName(String code, String requested) {
        for (Map<String, String> master : STOCK_MASTER) {
            if (code.equals(master.get("code"))) {
                return master.get("name");
            }
        }
        var quote = realStockPriceService.getQuotes(List.of(code)).get(code);
        return validator.stockName(quote != null && !quote.name().isBlank() ? quote.name() : requested);
    }

    /**
     * 봇 활성화/비활성화 스위치
     */
    @PostMapping("/bots/{id}/toggle")
    public TradingBot toggleBot(@PathVariable Long id) {
        TradingBot bot = findBot(id);
        bot.setActive(!bot.isActive());
        if (!bot.isActive()) {
            bot.setStatusMessage("정지됨 / 감시 대기");
        }
        return botRepository.save(bot);
    }

    /**
     * 봇 삭제
     */
    @DeleteMapping("/bots/{id}")
    public Map<String, Object> deleteBot(@PathVariable Long id) {
        botRepository.delete(findBot(id));
        Map<String, Object> result = new HashMap<>();
        result.put("success", true);
        return result;
    }

    /**
     * 봇이 구동되는 동안의 실시간 감시 종목 현재가 조회
     */
    @GetMapping("/prices")
    public List<TossDto.PriceDto> getPrices() {
        java.util.Set<String> symbols = new java.util.LinkedHashSet<>();
        for (TradingBot bot : botRepository.findAll()) {
            if ("PORTFOLIO".equalsIgnoreCase(bot.getStockCode())) {
                try {
                    objectMapper.readTree(bot.getParameters()).fieldNames().forEachRemaining(symbols::add);
                } catch (Exception e) {
                    System.err.println("Failed to parse portfolio targets: " + e.getMessage());
                }
            } else {
                symbols.add(bot.getStockCode());
            }
        }
        symbols.addAll(com.toss.trading.domain.Position.openPositions(orderRepository.findAllByOrderByOrderTimeDesc()).keySet());
        return apiClient.getPrices(List.copyOf(symbols));
    }

    /**
     * 특정 종목의 최근 일봉 캔들 데이터 조회 (주가 차트 그리기용)
     */
    @GetMapping("/candles")
    public List<TossDto.CandleDto> getStockCandles(
            @RequestParam String symbol,
            @RequestParam(defaultValue = "1d") String interval,
            @RequestParam(defaultValue = "15") int count) {
        return apiClient.getCandles(validator.stockCode(symbol), interval, Math.max(1, Math.min(count, 200)));
    }

    // 국내 상장 주요 50개 종목 마스터 리스트
    private static final List<Map<String, String>> STOCK_MASTER = List.of(
        Map.of("code", "005930", "name", "삼성전자"),
        Map.of("code", "000660", "name", "SK하이닉스"),
        Map.of("code", "373220", "name", "LG에너지솔루션"),
        Map.of("code", "207940", "name", "삼성바이오로직스"),
        Map.of("code", "005380", "name", "현대차"),
        Map.of("code", "068270", "name", "셀트리온"),
        Map.of("code", "000270", "name", "기아"),
        Map.of("code", "005490", "name", "POSCO홀딩스"),
        Map.of("code", "035420", "name", "NAVER"),
        Map.of("code", "035720", "name", "카카오"),
        Map.of("code", "105560", "name", "KB금융"),
        Map.of("code", "055550", "name", "신한지주"),
        Map.of("code", "028260", "name", "삼성물산"),
        Map.of("code", "051910", "name", "LG화학"),
        Map.of("code", "012330", "name", "현대모비스"),
        Map.of("code", "003670", "name", "포스코퓨처엠"),
        Map.of("code", "323410", "name", "카카오뱅크"),
        Map.of("code", "247540", "name", "에코프로비엠"),
        Map.of("code", "086520", "name", "에코프로"),
        Map.of("code", "042660", "name", "한화오션"),
        Map.of("code", "096770", "name", "SK이노베이션"),
        Map.of("code", "011200", "name", "HMM"),
        Map.of("code", "003490", "name", "대한항공"),
        Map.of("code", "015760", "name", "한국전력"),
        Map.of("code", "006400", "name", "삼성SDI"),
        Map.of("code", "028050", "name", "삼성 E&A"),
        Map.of("code", "034020", "name", "두산에너빌리티"),
        Map.of("code", "090430", "name", "아모레퍼시픽"),
        Map.of("code", "259960", "name", "크래프톤"),
        Map.of("code", "251270", "name", "넷마블"),
        Map.of("code", "036570", "name", "엔씨소프트"),
        Map.of("code", "352820", "name", "하이브"),
        Map.of("code", "000100", "name", "유한양행"),
        Map.of("code", "128940", "name", "한미약품"),
        Map.of("code", "196170", "name", "알테오젠"),
        Map.of("code", "028300", "name", "HLB"),
        Map.of("code", "066570", "name", "LG전자"),
        Map.of("code", "326030", "name", "SK바이오팜"),
        Map.of("code", "047050", "name", "포스코인터내셔널"),
        Map.of("code", "001570", "name", "금양"),
        Map.of("code", "006260", "name", "LS"),
        Map.of("code", "012450", "name", "한화에어로스페이스"),
        Map.of("code", "079550", "name", "LIG넥스원"),
        Map.of("code", "192820", "name", "코스맥스"),
        Map.of("code", "161390", "name", "한국타이어앤테크놀로지"),
        Map.of("code", "329180", "name", "HD현대중공업"),
        Map.of("code", "010140", "name", "삼성중공업"),
        Map.of("code", "009150", "name", "삼성전기"),
        Map.of("code", "018260", "name", "삼성SDS"),
        Map.of("code", "004020", "name", "현대제철")
    );

    /**
     * 실시간 주식 시장 핫 종목 카테고리 정보 조회 (급상승, 급하락, 거래량 상위)
     */
    @GetMapping("/hot-stocks")
    public Map<String, Object> getHotStocks() {
        List<Map<String, Object>> stocks = toStockItems(STOCK_MASTER);

        // 1. 급상승 정렬 (변동률 내림차순)
        List<Map<String, Object>> gainers = stocks.stream()
                .sorted((a, b) -> Double.compare((Double) b.get("changePercent"), (Double) a.get("changePercent")))
                .limit(6)
                .toList();

        // 2. 급하락 정렬 (변동률 오름차순)
        List<Map<String, Object>> losers = stocks.stream()
                .sorted((a, b) -> Double.compare((Double) a.get("changePercent"), (Double) b.get("changePercent")))
                .limit(6)
                .toList();

        // 3. 거래량 상위 (거래량 내림차순)
        List<Map<String, Object>> volumes = stocks.stream()
                .sorted((a, b) -> Long.compare((Long) b.get("volume"), (Long) a.get("volume")))
                .limit(6)
                .toList();

        Map<String, Object> result = new HashMap<>();
        result.put("gainers", gainers);
        result.put("losers", losers);
        result.put("volumes", volumes);
        return result;
    }

    /**
     * 종목 빠른 검색 기능 (한글 종목명 또는 코스피/코스닥 종목코드 부분 일치 검색 및 실시간 시세 시뮬레이션)
     */
    @GetMapping("/search-stocks")
    public List<Map<String, Object>> searchStocks(@RequestParam String query) {
        if (query == null || query.trim().isEmpty()) {
            return List.of();
        }
        
        String cleanQuery = query.trim().toLowerCase();

        List<Map<String, String>> matchedMasters = new ArrayList<>();
        for (Map<String, String> master : STOCK_MASTER) {
            String name = master.get("name");
            String code = master.get("code");
            if (name.toLowerCase().contains(cleanQuery) || code.contains(cleanQuery)) {
                matchedMasters.add(master);
                if (matchedMasters.size() >= 10) break;
            }
        }

        return toStockItems(matchedMasters);
    }

    /** 실제 시세가 조회된 종목만 화면용 항목으로 변환합니다. */
    private List<Map<String, Object>> toStockItems(List<Map<String, String>> masters) {
        var quotes = realStockPriceService.getQuotes(masters.stream().map(m -> m.get("code")).toList());
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, String> master : masters) {
            var quote = quotes.get(master.get("code"));
            if (quote == null) {
                continue;
            }
            Map<String, Object> stock = new HashMap<>();
            stock.put("symbol", quote.symbol());
            stock.put("name", master.get("name"));
            stock.put("lastPrice", quote.price().longValue());
            stock.put("changePercent", quote.changePercent());
            stock.put("volume", quote.volume());
            items.add(stock);
        }
        return items;
    }

    /**
     * 실제 일봉 기반 매매 전략 백테스팅 엔진
     */
    @GetMapping("/backtest")
    public Map<String, Object> runBacktest(
            @RequestParam String symbol,
            @RequestParam String algorithmType,
            @RequestParam String parameters) {
        
        validator.algorithm(algorithmType);
        return backtestService.run(validator.stockCode(symbol), algorithmType, validator.parameters(algorithmType, parameters));
    }

    /**
     * Gemini AI 실시간 퀀트 차트 분석 및 대응전략 획득 (뉴스 및 예수금 추천수량 포함)
     */
    @PostMapping("/ai-analysis")
    public Map<String, Object> getAiAnalysis(@RequestParam String symbol) {
        validator.stockCode(symbol);
        List<TossDto.CandleDto> candles = apiClient.getCandles(symbol, "1d", 30);
        if (candles.isEmpty()) {
            Map<String, Object> err = new HashMap<>();
            err.put("rating", "HOLD");
            err.put("recommendedPrice", 0);
            err.put("reason", "이 종목에 대한 시세 데이터가 조회되지 않아 AI 분석이 불가능합니다.");
            err.put("alternativeStocks", List.of());
            return err;
        }

        // 종목 마스터명 매핑
        String name = "종목";
        for (Map<String, String> master : STOCK_MASTER) {
            if (symbol.equals(master.get("code"))) {
                name = master.get("name");
                break;
            }
        }

        // 1. 최신 자산 예수금 조회
        double cash = 10000000.0; // 기본 1천만 원
        Optional<AssetHistory> latestAsset = assetHistoryRepository.findFirstByOrderByRecordTimeDescIdDesc();
        if (latestAsset.isPresent()) {
            cash = latestAsset.get().getCashBalance();
        }

        // 2. Gemini AI 분석 수행 (예수금 직접 매개변수 전달)
        return geminiAiService.analyzeStock(symbol, name, candles, cash);
    }

    /**
     * 주주 본인 의지에 의한 즉시 수동 시장가 매수/매도 API
     */
    @PostMapping("/orders/manual")
    public OrderRecord manualTrade(@RequestBody ManualOrderRequest req) {
        String stockCode = validator.stockCode(req.stockCode());
        int quantity = validator.quantity(req.quantity());
        boolean isBuy = "BUY".equals(req.orderType());
        if (!isBuy && !"SELL".equals(req.orderType())) {
            throw new InvalidRequestException("주문 구분은 BUY 또는 SELL이어야 합니다.");
        }

        // 실시간 현재가 획득 (없으면 임의 가격으로 체결하지 않음)
        BigDecimal currentPrice = apiClient.getPriceMap(List.of(stockCode)).get(stockCode);
        if (currentPrice == null) {
            throw new InvalidRequestException(HttpStatus.SERVICE_UNAVAILABLE, "현재가를 조회하지 못해 주문하지 않았습니다.");
        }

        // 수동 매매용 임시 봇 객체 생성
        TradingBot tempBot = new TradingBot();
        tempBot.setStockCode(stockCode);
        tempBot.setStockName(resolveStockName(stockCode, req.stockName()));
        tempBot.setAlgorithmType("MANUAL");
        tempBot.setActive(true);

        OrderRecord orderRecord;
        if (isBuy) {
            // 정수 매수 수량 = quantity * price 금액만큼 주문 처리
            BigDecimal targetAmount = currentPrice.multiply(BigDecimal.valueOf(quantity));
            orderRecord = orderService.executeBuy(tempBot, currentPrice, targetAmount);
        } else {
            orderRecord = orderService.executeSell(tempBot, currentPrice, BigDecimal.valueOf(quantity));
        }

        if (orderRecord != null) {
            notificationService.sendOrderAlert(orderRecord);
        }
        return orderRecord;
    }

    /**
     * 일일 투자 피드백 일지(오답노트) 조회 API
     */
    @GetMapping("/diaries")
    public List<TradingDiary> getTradingDiaries() {
        // 일지는 하루 한 번만 저장되므로 장 마감(16시) 전에는 만들지 않습니다.
        if (java.time.LocalTime.now().getHour() >= 16) {
            try {
                tradingDiaryService.generateDailyDiary();
            } catch (Exception e) {
                System.err.println("Auto trigger daily diary generation failed: " + e.getMessage());
            }
        }
        return tradingDiaryRepository.findAll();
    }

    /**
     * Gemini + ChatGPT 듀얼 AI 투자위원회 종합 의견 조회 API
     */
    @PostMapping("/ai-committee")
    public Map<String, Object> getAiCommitteeReport(@RequestParam String symbol) {
        validator.stockCode(symbol);
        List<TossDto.CandleDto> candles = apiClient.getCandles(symbol, "1d", 30);
        if (candles.isEmpty()) {
            Map<String, Object> err = new HashMap<>();
            err.put("consensusRating", "HOLD");
            err.put("consensusScore", 50);
            err.put("mode", "SINGLE");
            return err;
        }

        String name = "종목";
        for (Map<String, String> master : STOCK_MASTER) {
            if (symbol.equals(master.get("code"))) {
                name = master.get("name");
                break;
            }
        }

        double cash = 10000000.0;
        Optional<AssetHistory> latestAsset = assetHistoryRepository.findFirstByOrderByRecordTimeDescIdDesc();
        if (latestAsset.isPresent()) {
            cash = latestAsset.get().getCashBalance();
        }

        return aiCommitteeService.getConsensusReport(symbol, name, candles, cash);
    }

    /**
     * 실시간 개미 여론 온도 분석 API
     */
    @PostMapping("/sentiment")
    public Map<String, Object> getSentimentGauge(@RequestParam String symbol) {
        validator.stockCode(symbol);
        String name = "종목";
        for (Map<String, String> master : STOCK_MASTER) {
            if (symbol.equals(master.get("code"))) {
                name = master.get("name");
                break;
            }
        }
        return retailSentimentService.analyzeSentiment(name);
    }

    /**
     * 전략 배틀 아레나 (리더보드) 조회 API
     */
    @GetMapping("/arena")
    public List<Map<String, Object>> getStrategyArena() {
        return backtestService.arena();
    }

    /**
     * 주주 맞춤형 AI 대화 질의 응답 API
     */
    @PostMapping("/ai-chat")
    public Map<String, Object> chatWithAi(@RequestBody Map<String, String> request) {
        String message = request.getOrDefault("message", "");
        if (message.isBlank() || message.length() > 1000) {
            throw new InvalidRequestException("질문은 1자 이상 1,000자 이하로 입력해야 합니다.");
        }
        return aiChatService.chatWithAi(message);
    }
}
