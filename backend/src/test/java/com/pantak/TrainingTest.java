package com.pantak;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.jupiter.api.Assertions;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import java.time.LocalDate;

@SpringBootTest(properties = "spring.datasource.url=${PAN_TA_K_TEST_DB_URL:jdbc:h2:mem:test;MODE=MySQL;DB_CLOSE_DELAY=-1}")
@AutoConfigureMockMvc
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class TrainingTest {
    @TempDir
    static Path quotes;

    @DynamicPropertySource
    static void localQuotes(DynamicPropertyRegistry registry) {
        registry.add("pantak.stock-list", () -> "classpath:stocks.csv");
        registry.add("pantak.market-cache", () -> quotes.toString());
    }

    @BeforeAll
    static void seedOfflineQuotes() throws Exception {
        var mapper = new ObjectMapper();
        var rows = mapper.createArrayNode();
        for (int i = 0; i < 610; i++) {
            rows.addObject().put("day", LocalDate.of(2010, 1, 1).plusDays(i).toString())
                .put("open", "10").put("high", "12").put("low", "9").put("close", "11").put("volume", "100");
        }
        var futures = mapper.createArrayNode();
        for (int i = 0; i < 599; i++) {
            futures.addObject().put("d", LocalDate.of(2010, 1, 1).plusDays(i).toString())
                .put("o", "3000.000").put("h", "3040").put("l", "2960")
                .put("c", i == 300 ? "2980" : "3000").put("v", "12345");
        }
        for (String code : HistoricalMarket.FUTURES.keySet()) {
            Files.writeString(quotes.resolve(code + ".jsonp"), "var data=(" + futures + ");");
        }
        var pool = new ClassPathResource("stocks.csv")
            .getContentAsString(StandardCharsets.UTF_8).lines().toList();
        Assertions.assertEquals(50, pool.stream().map(line -> line.split(",")[0]).distinct().count());
        for (String stock : pool) Files.write(quotes.resolve(stock.substring(0, 6) + ".json"), mapper.writeValueAsBytes(rows));
    }

    private static final String HEADER = "X-Training-Profile";
    private final String profile = java.util.UUID.randomUUID().toString();

    @Autowired ClosedTradeUpgrade upgrade;
    @Autowired HistoricalMarket history;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;

    @Test
    void malformedFuturesCacheDoesNotHideOtherCachedHistory(@TempDir Path directory) throws Exception {
        for (String code : HistoricalMarket.FUTURES.keySet()) {
            Files.writeString(directory.resolve(code + ".jsonp"), "var data=([{\"d\":\"bad\"}]);");
        }
        Files.copy(quotes.resolve("RB0.jsonp"), directory.resolve("RB0.jsonp"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        var source = new HistoricalMarket(json, new StockUniverse(new ClassPathResource("stocks.csv")), directory.toString());
        for (int i = 0; i < 12; i++) Assertions.assertTrue(source.sampleFutures().symbol().contains("RB0"));
    }

    @Test
    void futuresBlindRoundIsIndependentAndRestorable() throws Exception {
        var response = mvc.perform(post("/api/futures").header(HEADER, profile))
            .andExpect(status().isOk()).andExpect(jsonPath("$.futures").value(true))
            .andExpect(jsonPath("$.candles.length()").value(300)).andExpect(jsonPath("$.total").value(299))
            .andExpect(jsonPath("$.symbol").doesNotExist()).andReturn();
        var id = json.readTree(response.getResponse().getContentAsByteArray()).get("id").asText();
        String url = "/api/sessions/" + id;
        mvc.perform(post(url + "/buy?version=0").header(HEADER, profile)).andExpect(status().isConflict());
        mvc.perform(post(url + "/short?version=0").header(HEADER, profile))
            .andExpect(jsonPath("$.shares").value(-1)).andExpect(jsonPath("$.margin").value(3000.0));
        mvc.perform(post(url + "/long?version=1").header(HEADER, profile)).andExpect(status().isConflict());
        mvc.perform(post(url + "/next?version=1").header(HEADER, profile)).andExpect(jsonPath("$.equity").value(100200.0));
        mvc.perform(post(url + "/close?version=2").header(HEADER, profile)).andExpect(jsonPath("$.shares").value(0));
        mvc.perform(get(url).header(HEADER, profile)).andExpect(jsonPath("$.cash").value(100200.0))
            .andExpect(jsonPath("$.trades[1].side").value("CLOSE_SHORT"));
        mvc.perform(get("/api/history").header(HEADER, profile)).andExpect(jsonPath("$[0].futures").value(true))
            .andExpect(jsonPath("$[0].symbol").doesNotExist());
        mvc.perform(post(url + "/reset?version=3").header(HEADER, profile)).andExpect(jsonPath("$.futures").value(true))
            .andExpect(jsonPath("$.shown").value(0)).andExpect(jsonPath("$.trades").isEmpty());
        mvc.perform(post(url + "/switch?version=4").header(HEADER, profile)).andExpect(jsonPath("$.futures").value(true));
        mvc.perform(post(start() + "/short?version=0").header(HEADER, profile)).andExpect(status().isConflict());
        Assertions.assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM closed_trade WHERE profile_id=?", Integer.class, profile));
    }

    @Test
    void futuresSettlementCountsBothSidesAndClosesLastPosition() {
        var round = TrainingRound.start(history.sampleFutures()).futuresTrade("short").advance().futuresTrade("close")
            .futuresTrade("short").advance().futuresTrade("close").futuresTrade("long");
        while (round.shown() < round.total()) round = round.advance();
        var view = round.view("id", 1);
        Assertions.assertNotNull(view.symbol());
        Assertions.assertEquals(0, view.shares());
        Assertions.assertEquals("CLOSE_LONG", view.trades().get(5).side());
        Assertions.assertEquals(3, view.result().sellCount());
        Assertions.assertEquals("33.33", view.result().winRatePct().toString());
        Assertions.assertEquals("1.00", view.result().profitLossRatio().toString());
        Assertions.assertEquals(0, view.equity().compareTo(view.curve().get(299).equity()));
    }

    @Test
    void futuresMarginIsCheckedAtEntryAndEachClose() {
        var market = history.sampleFutures();
        var round = new TrainingRound(market, 0, new java.math.BigDecimal("3000"), 0, null, java.util.List.of(), java.util.List.of());
        var closed = round.futuresTrade("long").advance();
        Assertions.assertEquals(0, closed.shares());
        Assertions.assertEquals(2800, closed.cash().intValueExact());
        Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class, () -> closed.futuresTrade("long"));
    }

    @Test
    void revealsHistoricalStockAndCompleteWindowOnlyAfterLastStep() {
        var market = history.sample();
        var round = TrainingRound.start(market);
        for (int i = 0; i < 299; i++) {
            var view = round.view("history", i);
            Assertions.assertNull(view.symbol());
            Assertions.assertNull(view.result());
            Assertions.assertEquals(300 + i, view.candles().size());
            round = round.advance();
        }
        var finalView = round.view("history", 299);
        Assertions.assertTrue(finalView.done());
        Assertions.assertTrue(finalView.symbol().matches(".+（[0-9]{6}）"));
        Assertions.assertNotNull(finalView.result());
        Assertions.assertEquals(599, finalView.candles().size());
        Assertions.assertEquals(market.candles(), finalView.candles());
    }

    @Test
    void revealsOneCandleAndRejectsStaleAdvance() throws Exception {
        String url = start();
        mvc.perform(get(url).header(HEADER, profile)).andExpect(jsonPath("$.candles.length()").value(300))
            .andExpect(jsonPath("$.symbol").doesNotExist())
            .andExpect(jsonPath("$.total").value(299))
            .andExpect(jsonPath("$.historical").value(true))
            .andExpect(jsonPath("$.result").doesNotExist());
        mvc.perform(post(url + "/next").header(HEADER, profile).param("version", "0"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.candles.length()").value(301));
        mvc.perform(post(url + "/next").header(HEADER, profile).param("version", "0")).andExpect(status().isConflict());
    }

    @Test
    void validatesTradesAndResetsRound() throws Exception {
        String url = start();
        mvc.perform(post(url + "/sell").header(HEADER, profile).param("version", "0")).andExpect(status().isConflict());
        mvc.perform(post(url + "/buy").header(HEADER, profile).param("version", "0"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.trades.length()").value(1));
        mvc.perform(post(url + "/buy").header(HEADER, profile).param("version", "1")).andExpect(status().isConflict());
        mvc.perform(post(url + "/reset").header(HEADER, profile).param("version", "1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.trades.length()").value(0))
            .andExpect(jsonPath("$.cash").value(100000)).andExpect(jsonPath("$.shown").value(0));
    }

    @Test
    void settlesOpenPositionOnFinalCandleAndRevealsSymbol() throws Exception {
        StringBuilder csv = new StringBuilder("\"date\",open,high,low,close,volume\n");
        for (int day = 0; day < 301; day++) {
            int close = day == 300 ? 12 : 10;
            csv.append(LocalDate.of(2020, 1, 1).plusDays(day))
                .append(",10,12,9,\"").append(close).append("\",100\n");
        }
        var upload = new MockMultipartFile("file", "history.csv", "text/csv",
            csv.toString().getBytes(StandardCharsets.UTF_8));
        String response = mvc.perform(multipart("/api/import").file(upload).header(HEADER, profile).param("symbol", "测试标的"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.symbol").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        String url = "/api/sessions/" + json.readTree(response).get("id").asText();
        mvc.perform(post(url + "/buy").header(HEADER, profile).param("version", "0")).andExpect(status().isOk());
        mvc.perform(post(url + "/next").header(HEADER, profile).param("version", "1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.done").value(true))
            .andExpect(jsonPath("$.symbol").value("测试标的"))
            .andExpect(jsonPath("$.equity").value(120000))
            .andExpect(jsonPath("$.result.score").value(100))
            .andExpect(jsonPath("$.result.buyCount").value(1))
            .andExpect(jsonPath("$.result.sellCount").value(0))
            .andExpect(jsonPath("$.result.winRatePct").doesNotExist())
            .andExpect(jsonPath("$.trades.length()").value(1));
        mvc.perform(post(url + "/sell").header(HEADER, profile).param("version", "2")).andExpect(status().isConflict());
    }

    @Test
    void oversizedPositionReturnsConflictWithoutChangingCurrentState() throws Exception {
        StringBuilder csv = new StringBuilder("date,open,high,low,close,volume\n");
        for (int day = 0; day < 303; day++) {
            String price = day == 300 ? "9999999" : "0.0001";
            csv.append(LocalDate.of(2020, 1, 1).plusDays(day)).append(',')
                .append(String.join(",", price, price, price, price, "100")).append('\n');
        }
        var upload = new MockMultipartFile("file", "history.csv", "text/csv",
            csv.toString().getBytes(StandardCharsets.UTF_8));
        String response = mvc.perform(multipart("/api/import").file(upload).header(HEADER, profile).param("symbol", "极端测试行情"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String url = "/api/sessions/" + json.readTree(response).get("id").asText();
        mvc.perform(post(url + "/buy").header(HEADER, profile).param("version", "0")).andExpect(status().isOk());
        mvc.perform(post(url + "/next").header(HEADER, profile).param("version", "1")).andExpect(status().isOk());
        mvc.perform(post(url + "/sell").header(HEADER, profile).param("version", "2")).andExpect(status().isOk());
        mvc.perform(post(url + "/next").header(HEADER, profile).param("version", "3")).andExpect(status().isOk());
        mvc.perform(post(url + "/buy").header(HEADER, profile).param("version", "4")).andExpect(status().isConflict());
        mvc.perform(get(url).header(HEADER, profile)).andExpect(jsonPath("$.version").value(4))
            .andExpect(jsonPath("$.trades.length()").value(2));
    }

    @Test
    void upgradesAnExistingFortyBarDemoWithoutResettingTrades() throws Exception {
        var demo = MarketData.demo(0);
        var oldMarket = new MarketData(demo.symbol(), 0, demo.candles().subList(0, 120), null);
        var oldRound = TrainingRound.start(oldMarket).trade(true).advance();
        String id = java.util.UUID.randomUUID().toString();
        db.update("INSERT INTO training_round (id, version, state) VALUES (?, ?, ?)",
            id, 2, json.writeValueAsString(oldRound));
        mvc.perform(get("/api/sessions/" + id).header(HEADER, profile)).andExpect(status().isOk())
            .andExpect(jsonPath("$.total").value(299)).andExpect(jsonPath("$.shown").value(1))
            .andExpect(jsonPath("$.candles.length()").value(81)).andExpect(jsonPath("$.trades.length()").value(1));
    }

    @Test
    void calculatesWinRateAndAverageProfitLossRatioFromClosedPairs() {
        var candles = new java.util.ArrayList<>(MarketData.demo(0).candles().subList(0, 305));
        int[] closes = {10, 12, 10, 9, 9, 9};
        for (int i = 0; i < closes.length; i++) {
            int index = 299 + i;
            var price = java.math.BigDecimal.valueOf(closes[i]);
            candles.set(index, new MarketData.Candle(candles.get(index).date(), price, price, price, price, 100));
        }
        var market = new MarketData("指标测试", -1, candles, 300);
        var round = TrainingRound.start(market).trade(true).advance().trade(false)
            .advance().trade(true).advance().trade(false).advance().advance();
        var result = round.view("test", 0).result();
        Assertions.assertEquals(76, result.score());
        Assertions.assertEquals("1.67", result.profitLossRatio().toPlainString());
        Assertions.assertEquals("50.00", result.winRatePct().toPlainString());
        Assertions.assertEquals(2, result.buyCount());
        Assertions.assertEquals(2, result.sellCount());
    }

    @Test
    void protectsProfilesAndPreservesHistoryAcrossResetAndSwitch() throws Exception {
        mvc.perform(post("/api/sessions")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/history").header(HEADER, "1-1-1-1-1")).andExpect(status().isBadRequest());
        String url = start();
        String other = java.util.UUID.randomUUID().toString();
        mvc.perform(get(url).header(HEADER, other)).andExpect(status().isNotFound());
        mvc.perform(post(url + "/buy").header(HEADER, other).param("version", "0")).andExpect(status().isNotFound());
        mvc.perform(get("/api/history").header(HEADER, other)).andExpect(jsonPath("$.length()").value(0));
        String reset = action(url, "reset", 0);
        Assertions.assertNotEquals(url, reset);
        mvc.perform(post(url + "/reset").header(HEADER, profile).param("version", "0"))
            .andExpect(status().isConflict());
        action(reset, "switch", 0);
        mvc.perform(get(url).header(HEADER, profile)).andExpect(status().isOk()).andExpect(jsonPath("$.shown").value(0));
        mvc.perform(get("/api/history").header(HEADER, profile)).andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[2].id").value(url.substring(url.lastIndexOf('/') + 1)))
            .andExpect(jsonPath("$[2].symbol").doesNotExist()).andExpect(jsonPath("$[2].total").value(299))
            .andExpect(jsonPath("$[2].trades").value(0)).andExpect(jsonPath("$[2].candles").doesNotExist());
    }

    @Test
    void recordedBuyClosesOnlyAtItsRealSellAndReplayCannotAddSamples() throws Exception {
        String url = legacyHistory("工商银行（601398）", HistoricalMarket.SOURCE_ID);
        action(url, "buy", 0);
        String replay = action(url, "reset", 1);
        action(replay, "buy", 0);
        action(replay, "sell", 1);
        Assertions.assertEquals(0, closedSamples());
        action(url, "next", 2);
        long beforeSell = System.currentTimeMillis();
        action(url, "sell", 3);
        mvc.perform(post(url + "/sell").header(HEADER, profile).param("version", "3"))
            .andExpect(status().isConflict());
        action(replay, "buy", 2);
        action(replay, "sell", 3);
        var sample = db.queryForMap("SELECT * FROM closed_trade WHERE profile_id = ?", profile);
        Assertions.assertEquals(10.0, ((Number) sample.get("return_pct")).doubleValue());
        Assertions.assertEquals(1, ((Number) sample.get("win")).intValue());
        Assertions.assertTrue(((Number) sample.get("closed_at")).longValue() >= beforeSell);
        mvc.perform(get("/api/history").header(HEADER, profile))
            .andExpect(jsonPath("$[1].done").value(false)).andExpect(jsonPath("$[1].trades").value(2));
    }

    @Test
    void skipsPreviouslySeenFutureImportedNamesAndOutOfPoolHistory() throws Exception {
        String url = legacyHistory("工商银行（601398）", HistoricalMarket.SOURCE_ID);
        action(url, "next", 0);
        String replay = action(url, "reset", 1);
        action(replay, "buy", 0);
        action(replay, "sell", 1);
        for (String fake : new String[]{legacyHistory("工商银行（601398）", -1),
                                        legacyHistory("虚构（999999）", HistoricalMarket.SOURCE_ID)}) {
            action(fake, "buy", 0);
            action(fake, "sell", 1);
        }
        Assertions.assertEquals(0, closedSamples());
    }

    @Test
    void countFlatAndLosingClosesButNeverAutoSellAtSettlement() throws Exception {
        String url = legacyHistory("工商银行（601398）", HistoricalMarket.SOURCE_ID);
        action(url, "buy", 0);
        action(url, "sell", 1);
        action(url, "buy", 2);
        action(url, "sell", 3);
        action(url, "next", 4);
        action(url, "buy", 5);
        action(url, "next", 6);
        action(url, "sell", 7);
        action(url, "buy", 8);
        action(url, "next", 9);
        mvc.perform(get("/api/history").header(HEADER, profile))
            .andExpect(jsonPath("$[0].done").value(true)).andExpect(jsonPath("$[0].symbol").value("工商银行（601398）"));
        Assertions.assertEquals(3, closedSamples());
        Assertions.assertEquals(0, db.queryForObject("SELECT SUM(win) FROM closed_trade WHERE profile_id = ?", Integer.class, profile));
        Assertions.assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM closed_trade WHERE profile_id = ? AND return_pct < 0", Integer.class, profile));
        Assertions.assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM closed_trade WHERE profile_id = ? AND return_pct = 0", Integer.class, profile));
    }

    @Test
    void restoresLegacyPairsAtClaimTimeAndKeepsTheActualOpenPurchase() throws Exception {
        var round = legacyRound("工商银行（601398）", HistoricalMarket.SOURCE_ID)
            .trade(true).advance().trade(false).trade(true);
        String id = java.util.UUID.randomUUID().toString();
        db.update("INSERT INTO training_round (id, version, state) VALUES (?, 4, ?)", id, json.writeValueAsString(round));
        long claimTime = System.currentTimeMillis();
        String url = "/api/sessions/" + id;
        mvc.perform(get(url).header(HEADER, profile)).andExpect(status().isOk());
        mvc.perform(get(url).header(HEADER, profile)).andExpect(status().isOk());
        Assertions.assertEquals(1, closedSamples());
        Assertions.assertTrue(db.queryForObject("SELECT MIN(closed_at) FROM closed_trade WHERE profile_id = ?", Long.class, profile) >= claimTime);
        action(url, "next", 4);
        action(url, "sell", 5);
        Assertions.assertEquals(2, closedSamples());
    }

    @Test
    void upgradesSameDayPairsOnceAndPreservesKnownCloseTime() throws Exception {
        var round = legacyRound("工商银行（601398）", HistoricalMarket.SOURCE_ID)
            .trade(true).trade(false).trade(true).advance().trade(false).trade(true);
        String id = java.util.UUID.randomUUID().toString();
        long firstClose = 123456789L;
        db.update("INSERT INTO training_round(id,version,state) VALUES(?,?,?)", id, 6, json.writeValueAsString(round));
        db.update("""
            INSERT INTO buy_sample(profile_id,stock_code,buy_day,round_id,trade_index,shape,return_pct,closed_at,win)
            VALUES(?,?,?,?,0,'ABOVE_FLAT',0,?,0)
            """, profile, "601398", round.trades().get(0).date(), id, firstClose);
        long before = System.currentTimeMillis();
        upgrade.run(null);
        upgrade.run(null);
        Assertions.assertEquals(2, closedSamples());
        var timestamps = db.queryForList("SELECT closed_at FROM closed_trade WHERE round_id=? ORDER BY trade_index",
            Long.class, id);
        Assertions.assertEquals(firstClose, timestamps.get(0));
        Assertions.assertTrue(timestamps.get(1) >= before);
        Assertions.assertEquals(1, db.queryForObject("SELECT SUM(win) FROM closed_trade WHERE round_id=?", Integer.class, id));
    }

    private int closedSamples() {
        return db.queryForObject("SELECT COUNT(*) FROM closed_trade WHERE profile_id = ?", Integer.class, profile);
    }

    private String action(String url, String action, int version) throws Exception {
        String response = mvc.perform(post(url + "/" + action).header(HEADER, profile).param("version", Integer.toString(version)))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return "/api/sessions/" + json.readTree(response).get("id").asText();
    }

    private TrainingRound legacyRound(String symbol, int source) {
        var bars = new java.util.ArrayList<MarketData.Candle>();
        for (int i = 0; i < 303; i++) {
            var price = java.math.BigDecimal.valueOf(i == 300 ? 11 : 10);
            bars.add(new MarketData.Candle(LocalDate.of(2010, 1, 1).plusDays(i), price, price, price, price, 100));
        }
        return TrainingRound.start(new MarketData(symbol, source, bars, 300));
    }

    private String legacyHistory(String symbol, int source) throws Exception {
        String id = java.util.UUID.randomUUID().toString();
        var round = legacyRound(symbol, source);
        db.update("INSERT INTO training_round (id, version, state) VALUES (?, 0, ?)", id, json.writeValueAsString(round));
        String url = "/api/sessions/" + id;
        mvc.perform(get(url).header(HEADER, profile)).andExpect(status().isOk());
        mvc.perform(get(url).header(HEADER, java.util.UUID.randomUUID().toString())).andExpect(status().isNotFound());
        return url;
    }

    private String start() throws Exception {
        String response = mvc.perform(post("/api/sessions").header(HEADER, profile)).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return "/api/sessions/" + json.readTree(response).get("id").asText();
    }
}
