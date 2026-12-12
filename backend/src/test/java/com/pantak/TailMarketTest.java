package com.pantak;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.util.concurrent.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class TailMarketTest {
    private final LocalDate day = LocalDate.of(2026, 12, 7);
    private final LocalDate holiday = day.minusDays(3);
    private final ObjectMapper json = new ObjectMapper();
    private final AtomicInteger histories = new AtomicInteger();
    private String snapshot;
    private LocalDate gap;
    private boolean brokenCalendar;

    private final List<TailMarket> markets = new ArrayList<>();
    @AfterEach void closeMarkets() { markets.forEach(TailMarket::shutdown); }

    private StockUniverse fixture() throws IOException {
        return new StockUniverse(new org.springframework.core.io.ClassPathResource("stocks.csv"));
    }

    private TailMarket market(TailFeed.Get get, Clock clock) throws IOException {
        var market = new TailMarket(json, get, clock, fixture());
        markets.add(market);
        return market;
    }

    private TailMarket market() throws IOException {
        // 接收时刻允许比扫描启动晚几秒，同时拒绝源端未来时标。
        var clock = Clock.fixed(day.atTime(14,51,15).atZone(TailScanner.SHANGHAI).toInstant(), TailScanner.SHANGHAI);
        return market(this::get, clock);
    }

    private boolean open(LocalDate date) {
        return date.getDayOfWeek().getValue() <= 5 && !date.equals(holiday);
    }

    private byte[] get(java.net.URI uri) throws IOException {
        if (uri.getHost().equals("www.szse.cn")) {
            if (brokenCalendar) throw new IOException();
            var month = YearMonth.parse(uri.getQuery().split("=")[1]);
            var rows = new ArrayList<Map<String, String>>();
            for (int i = 1; i <= month.lengthOfMonth(); i++) {
                var date = month.atDay(i);
                rows.add(Map.of("jyrq", date.toString(), "jybz", open(date) ? "1" : "0"));
            }
            return json.writeValueAsBytes(Map.of("data", rows));
        }
        if (uri.getHost().equals("hq.sinajs.cn")) return snapshot.getBytes(Charset.forName("GB18030"));
        histories.incrementAndGet();
        var bars = new ArrayList<Map<String, String>>();
        for (LocalDate date = day.minusYears(2); !date.isAfter(day); date = date.plusDays(1)) {
            if (open(date) && !date.equals(gap)) bars.add(Map.of("day", date.toString(), "volume", "100",
                "close", date.equals(day) ? "99999" : "10", "open", "10", "high", date.equals(day) ? "99999" : "10", "low", "10"));
        }
        return json.writeValueAsBytes(bars);
    }

    private String row(String symbol, String time, String state, String bid, String ask, int sellSize) {
        var fields = new String[33];
        Arrays.fill(fields, "0");
        fields[0] = "示例"; fields[1] = "10"; fields[3] = "11"; fields[8] = "502";
        fields[10] = "50"; fields[11] = bid; fields[20] = Integer.toString(sellSize); fields[21] = ask;
        fields[30] = day.toString(); fields[31] = time; fields[32] = state;
        return "var hq_str_" + symbol + "=\"" + String.join(",", fields) + "\";\n";
    }

    @Test void usesOnlyFreshWhitelistedQuotesAndCompletedSessions() throws Exception {
        var market = market();
        snapshot = row("sh601398","14:51:02","00","9","10",5)
            + row("sz000333","14:50:58","00","9","10",5)
            + row("sz000895","14:51:40","00","9","10",5)
            + row("sh600030","14:51:01","02","9","10",5)
            + row("sz123456","14:51:00","00","9","10",5);
        var result = market.scan(day.atTime(14,51,12));
        assertTrue(result.tradingDay());
        assertEquals(49, result.skipped().size());
        assertEquals(day.atTime(14,51,15), result.observedAt());
        var quote = result.quotes().get(0);
        assertEquals("601398", quote.code());
        assertEquals("ABOVE_UP", quote.shape());
        assertEquals("最新成交价", quote.kind());
        assertEquals(day.atTime(14,51,2),quote.time());
        assertEquals(new BigDecimal("11"),quote.price());
        assertFalse(result.skipped().containsKey("123456"));
        assertEquals(Optional.of(false),market.cachedTradingDay(holiday));
        snapshot = row("sh601398","14:51:14","00","9","10",5);
        assertEquals("ABOVE_UP",market.scan(day.atTime(14,51,12)).quotes().get(0).shape());
        assertEquals(1,histories.get());
    }

    @Test void rejectsInternalMissingSessionAndMissingPreviousTradingDay() throws Exception {
        snapshot = row("sh601398","14:51:00","00","9","10",5);
        for (var missing : List.of(day.minusDays(4),day.minusDays(12))) {
            gap = missing;
            var result = market().scan(day.atTime(14,51,8));
            assertTrue(result.quotes().isEmpty());
            assertTrue(result.skipped().get("601398").contains("日线"));
        }
    }

    @Test void auctionRequiresCurrentPriceAndPositiveMatchingQuantityOnBothSides() throws Exception {
        var received = Clock.fixed(day.atTime(14,57,15).atZone(TailScanner.SHANGHAI).toInstant(), TailScanner.SHANGHAI);
        var market = market(this::get, received);
        snapshot = row("sh601398","14:57:01","00","12","12.00",50)
            + row("sz000333","14:57:01","00","9","10",50)
            + row("sh600030","14:57:01","00","12","12",5)
            + row("sh600887","14:56:58","00","11","11",50);
        var result = market.scan(day.atTime(14,57,15));
        assertEquals(1,result.quotes().size());
        assertEquals("集合竞价参考价",result.quotes().get(0).kind());
        assertEquals(0,new BigDecimal("12").compareTo(result.quotes().get(0).price()));
        assertTrue(result.skipped().get("000333").contains("竞价"));
    }

    @Test void queryForPastDateCachesTheWholeMonthAndRetriesOnFailure() throws Exception {
        var market = market();
        var historical = LocalDate.of(2025,1,2);
        brokenCalendar = true;
        assertEquals(Optional.empty(), market.tradingDay(historical));
        brokenCalendar = false;
        assertEquals(Optional.of(true), market.tradingDay(historical));
        brokenCalendar = true;
        assertEquals(Optional.of(false), market.tradingDay(historical.plusDays(2)));
    }

    @Test void scanCapturesQuoteWhileWarmupIsRunningAndSharesItsHistoryDownload() throws Exception {
        var firstDownload = new CountDownLatch(1);
        var releaseDownload = new CountDownLatch(1);
        var capturedQuote = new CountDownLatch(1);
        var firstStockDownloads = new AtomicInteger();
        var clock = Clock.fixed(day.atTime(14,51,15).atZone(TailScanner.SHANGHAI).toInstant(), TailScanner.SHANGHAI);
        var market = new TailMarket(json, uri -> {
            if (uri.getHost().equals("hq.sinajs.cn")) capturedQuote.countDown();
            if (uri.toString().contains("symbol=sh601398")) {
                firstStockDownloads.incrementAndGet();
                firstDownload.countDown();
                try { if (!releaseDownload.await(5,TimeUnit.SECONDS)) throw new IOException("timeout"); }
                catch (InterruptedException e) { throw new IOException(e); }
            }
            return get(uri);
        },clock,fixture());
        try {
            snapshot = row("sh601398","14:51:01","00","9","10",5);
            market.warmHistory();
            assertTrue(firstDownload.await(2,TimeUnit.SECONDS));
            var result = CompletableFuture.supplyAsync(() -> market.scan(day.atTime(14,51,12)));
            assertTrue(capturedQuote.await(2,TimeUnit.SECONDS), "首扫被预热阻塞");
            releaseDownload.countDown();
            assertEquals(1,result.get(3,TimeUnit.SECONDS).quotes().size());
            assertEquals(1,firstStockDownloads.get());
        } finally {
            releaseDownload.countDown();
            market.shutdown();
        }
    }

    @Test void coldScanUsesReadyStocksWhenOneDownloadMissesTheMinuteDeadline() throws Exception {
        var release = new CountDownLatch(1);
        var delayedDownloads = new AtomicInteger();
        var received = day.atTime(14,51,59,750_000_000);
        var clock = Clock.fixed(received.atZone(TailScanner.SHANGHAI).toInstant(),TailScanner.SHANGHAI);
        var market = market(uri -> {
            if (uri.toString().contains("symbol=sh601398")) {
                delayedDownloads.incrementAndGet();
                try { if (!release.await(5,TimeUnit.SECONDS)) throw new IOException("timeout"); }
                catch (InterruptedException e) { throw new IOException(e); }
            }
            return get(uri);
        },clock);
        try {
            snapshot = row("sh601398","14:51:01","00","9","10",5)
                + row("sz000333","14:51:01","00","9","10",5);
            var partial = market.scan(received);
            assertEquals(List.of("000333"), partial.quotes().stream().map(TailMarket.Quote::code).toList());
            assertTrue(partial.skipped().get("601398").contains("加载"));
            release.countDown();
            assertEquals(2, market.scan(received).quotes().size());
            assertEquals(1,delayedDownloads.get());
        } finally { release.countDown(); }
    }

    @Test void confirmedClosureAndUnverifiedCalendarRemainDistinguishable() throws Exception {
        var market = market();
        assertFalse(market.scan(holiday.atTime(14,52)).tradingDay());
        assertEquals(Optional.of(false),market.cachedTradingDay(holiday));
        brokenCalendar = true;
        var unknown = market().scan(day.atTime(14,52));
        assertTrue(unknown.tradingDay());
        assertTrue(unknown.status().contains("日历"));
        assertEquals(50,unknown.skipped().size());
        assertEquals(0,histories.get());
    }
}
