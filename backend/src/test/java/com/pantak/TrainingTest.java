package com.pantak;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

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
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired org.springframework.jdbc.core.JdbcTemplate db;

    @Test
    void revealsOneCandleAndRejectsStaleAdvance() throws Exception {
        String url = start();
        mvc.perform(get(url)).andExpect(jsonPath("$.candles.length()").value(300))
            .andExpect(jsonPath("$.symbol").doesNotExist())
            .andExpect(jsonPath("$.total").value(299))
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
            csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
            csv.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
        org.junit.jupiter.api.Assertions.assertEquals(76, result.score());
        org.junit.jupiter.api.Assertions.assertEquals("1.67", result.profitLossRatio().toPlainString());
        org.junit.jupiter.api.Assertions.assertEquals("50.00", result.winRatePct().toPlainString());
        org.junit.jupiter.api.Assertions.assertEquals(2, result.buyCount());
        org.junit.jupiter.api.Assertions.assertEquals(2, result.sellCount());
    }

    private String start() throws Exception {
        String response = mvc.perform(post("/api/sessions")).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString();
        return "/api/sessions/" + json.readTree(response).get("id").asText();
    }
}
