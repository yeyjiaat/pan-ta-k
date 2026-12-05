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
        var pool = new ClassPathResource("stocks.csv")
            .getContentAsString(StandardCharsets.UTF_8).lines().toList();
        Assertions.assertEquals(50, pool.stream().map(line -> line.split(",")[0]).distinct().count());
        for (String stock : pool) Files.write(quotes.resolve(stock.substring(0, 6) + ".json"), mapper.writeValueAsBytes(rows));
    }

    @Autowired HistoricalMarket history;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;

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
        mvc.perform(get(url)).andExpect(jsonPath("$.candles.length()").value(300))
            .andExpect(jsonPath("$.symbol").doesNotExist())
            .andExpect(jsonPath("$.total").value(299))
            .andExpect(jsonPath("$.historical").value(true))
            .andExpect(jsonPath("$.result").doesNotExist());
        mvc.perform(post(url + "/next").param("version", "0"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.candles.length()").value(301));
        mvc.perform(post(url + "/next").param("version", "0")).andExpect(status().isConflict());
    }

    @Test
    void validatesTradesAndResetsRound() throws Exception {
        String url = start();
        mvc.perform(post(url + "/sell").param("version", "0")).andExpect(status().isConflict());
        mvc.perform(post(url + "/buy").param("version", "0"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.trades.length()").value(1));
        mvc.perform(post(url + "/buy").param("version", "1")).andExpect(status().isConflict());
        mvc.perform(post(url + "/reset").param("version", "1"))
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
        String response = mvc.perform(multipart("/api/import").file(upload).param("symbol", "测试标的"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.symbol").doesNotExist())
            .andReturn().getResponse().getContentAsString();
        String url = "/api/sessions/" + json.readTree(response).get("id").asText();
        mvc.perform(post(url + "/buy").param("version", "0")).andExpect(status().isOk());
        mvc.perform(post(url + "/next").param("version", "1"))
            .andExpect(status().isOk()).andExpect(jsonPath("$.done").value(true))
            .andExpect(jsonPath("$.symbol").value("测试标的"))
            .andExpect(jsonPath("$.equity").value(120000))
            .andExpect(jsonPath("$.result.score").value(100))
            .andExpect(jsonPath("$.result.buyCount").value(1))
            .andExpect(jsonPath("$.result.sellCount").value(0))
            .andExpect(jsonPath("$.result.winRatePct").doesNotExist())
            .andExpect(jsonPath("$.trades.length()").value(1));
        mvc.perform(post(url + "/sell").param("version", "2")).andExpect(status().isConflict());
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
        String response = mvc.perform(multipart("/api/import").file(upload).param("symbol", "极端测试行情"))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String url = "/api/sessions/" + json.readTree(response).get("id").asText();
        mvc.perform(post(url + "/buy").param("version", "0")).andExpect(status().isOk());
        mvc.perform(post(url + "/next").param("version", "1")).andExpect(status().isOk());
        mvc.perform(post(url + "/sell").param("version", "2")).andExpect(status().isOk());
        mvc.perform(post(url + "/next").param("version", "3")).andExpect(status().isOk());
        mvc.perform(post(url + "/buy").param("version", "4")).andExpect(status().isConflict());
        mvc.perform(get(url)).andExpect(jsonPath("$.version").value(4))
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
        mvc.perform(get("/api/sessions/" + id)).andExpect(status().isOk())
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

    private String start() throws Exception {
        String response = mvc.perform(post("/api/sessions")).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return "/api/sessions/" + json.readTree(response).get("id").asText();
    }
}
