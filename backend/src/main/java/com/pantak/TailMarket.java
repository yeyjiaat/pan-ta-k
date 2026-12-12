package com.pantak;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class TailMarket {
    record Batch(boolean tradingDay, String status, List<Quote> quotes, Map<String,String> skipped, LocalDateTime observedAt) {
        Batch(boolean tradingDay, String status, List<Quote> quotes, Map<String,String> skipped) {
            this(tradingDay, status, quotes, skipped, null);
        }
    }
    record Quote(String code, String name, BigDecimal price, LocalDateTime time, String shape, String kind) {}
    private record Month(LocalDate fetched, Map<LocalDate,Boolean> dates) {}

    private final Map<String,String> stocks;
    private final TailFeed feed;
    private final Clock clock;
    private final Map<YearMonth,Month> months = new ConcurrentHashMap<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(8, task -> {
        var thread = new Thread(task, "tail-market-feed");
        thread.setDaemon(true);
        return thread;
    });
    // 快照与历史预热各用自己的线程池，避免全市场日线下载阻塞盘中报价。
    private final ExecutorService snapshotWorkers = Executors.newFixedThreadPool(6);
    private final ExecutorService calendarWorker = Executors.newSingleThreadExecutor(task -> {
        var thread = new Thread(task, "tail-market-calendar");
        thread.setDaemon(true);
        return thread;
    });
    private static final class DailyHistory {
        final LocalDate date;
        CompletableFuture<List<LocalDate>> sessions;
        final Map<String,CompletableFuture<List<BigDecimal>>> closes = new HashMap<>();
        final Map<String,Quote> lastTrades = new ConcurrentHashMap<>();

        DailyHistory(LocalDate date) { this.date = date; }
    }
    private DailyHistory cached;

    @Autowired
    TailMarket(ObjectMapper json, StockUniverse universe) {
        this(json, TailFeed.http(), Clock.system(TailScanner.SHANGHAI), universe);
    }

    TailMarket(ObjectMapper json, TailFeed.Get get, Clock clock, StockUniverse universe) {
        this.clock = clock.withZone(TailScanner.SHANGHAI);
        feed = new TailFeed(json, get);
        stocks = universe.names;
    }

    int poolSize() { return stocks.size(); }

    @PreDestroy
    void shutdown() {
        snapshotWorkers.shutdownNow();
        calendarWorker.shutdownNow();
        workers.shutdownNow();
    }

    private synchronized DailyHistory daily(LocalDate date) {
        if (cached == null || !cached.date.equals(date)) cached = new DailyHistory(date);
        return cached;
    }

    Optional<Boolean> tradingDay(LocalDate date) {
        try {
            return Optional.ofNullable(month(YearMonth.from(date), LocalDate.now(clock)).dates.get(date));
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    Optional<Boolean> cachedTradingDay(LocalDate date) {
        var month = months.get(YearMonth.from(date));
        return month == null ? Optional.empty() : Optional.ofNullable(month.dates.get(date));
    }

    private Month month(YearMonth period, LocalDate today) throws IOException {
        try {
            return months.compute(period, (key, known) -> {
                if (known != null && (known.fetched.equals(today) || known.fetched.isAfter(period.atEndOfMonth()))) return known;
                try { return new Month(today, feed.month(period)); }
                catch (IOException e) { throw new CompletionException(e); }
            });
        } catch (CompletionException e) { throw new IOException(e.getCause()); }
    }

    @Scheduled(cron = "${pantak.calendar-cron:0 5 * * * *}", zone = "Asia/Shanghai")
    void warmCalendar() {
        LocalDate today = LocalDate.now(clock);
        try {
            month(YearMonth.from(today),today);
            month(YearMonth.from(today).minusMonths(1),today);
        } catch (IOException | RuntimeException ignored) {
            // 调度仍会在扫描时重新读取；未获取的日历不能用于推断漏扫。
        }
    }

    private List<LocalDate> loadSessions(LocalDate today) {

        // 300 根完整日 K 与训练图的预热长度一致。按交易所日历校验，包括跨月、长假和个股停牌。
        var current = YearMonth.from(today);
        var requests = new ArrayList<CompletableFuture<Month>>();
        for (int i=0; i<17; i++) {
            var period = current.minusMonths(i);
            requests.add(CompletableFuture.supplyAsync(() -> {
                try { return month(period,today); }
                catch (IOException e) { throw new CompletionException(e); }
            }, workers));
        }
        var dates = new TreeSet<LocalDate>();
        for (var request : requests) {
            request.join().dates.forEach((date,open) -> { if (open && date.isBefore(today)) dates.add(date); });
            if (dates.size() >= MarketData.WARMUP) break;
        }
        var ordered = new ArrayList<>(dates);
        if (ordered.size() < MarketData.WARMUP) throw new IllegalStateException("日历数据不足");
        return List.copyOf(ordered.subList(ordered.size()-MarketData.WARMUP, ordered.size()));
    }

    private CompletableFuture<List<BigDecimal>> history(DailyHistory day, String code) {
        synchronized (day) {
            // 预热与扫描共享同一交易日的下载。月底或日界线的旧任务只能写自己的对象。
            if (day.sessions == null || day.sessions.isCompletedExceptionally()) {
                day.sessions = CompletableFuture.supplyAsync(() -> loadSessions(day.date), calendarWorker);
            }
            var existing = day.closes.get(code);
            if (existing != null && !existing.isCompletedExceptionally()) return existing;
            var next = day.sessions.thenApplyAsync(sessions -> {
                try { return feed.closes(code,sessions); }
                catch (IOException e) { throw new CompletionException(e); }
            }, workers);
            day.closes.put(code,next);
            return next;
        }
    }

    @Scheduled(cron = "${pantak.history-warmup-cron:0 0 13 * * MON-FRI}", zone = "Asia/Shanghai")
    void warmHistory() {
        // 调度线程立即返回，14:50 首次取价不等待整池下载完毕。
        var today = LocalDate.now(clock);
        calendarWorker.execute(() -> {
            if (!tradingDay(today).orElse(false)) return;
            var day = daily(today);
            for (var code : stocks.keySet()) history(day,code);
        });
    }

    private Map<String,String[]> snapshots() throws IOException {
        var codes = List.copyOf(stocks.keySet());
        var requests = new ArrayList<CompletableFuture<Map<String,String[]>>>();
        // 控制单个请求的 URL 长度。单批行情缺失时，其他批次仍可参与匹配。
        for (int start = 0; start < codes.size(); start += 120) {
            var batch = new LinkedHashSet<>(codes.subList(start, Math.min(start + 120, codes.size())));
            requests.add(CompletableFuture.supplyAsync(() -> {
                try { return feed.snapshots(batch); }
                catch (IOException failure) { throw new CompletionException(failure); }
            }, snapshotWorkers));
        }
        var result = new HashMap<String,String[]>();
        int failures = 0;
        for (var request : requests) {
            try { result.putAll(request.join()); }
            catch (CompletionException failure) { failures++; }
        }
        if (failures == requests.size()) throw new IOException("盘中行情服务不可用");
        return result;
    }

    Batch scan(LocalDateTime minute) {
        var today = minute.toLocalDate();
        var isTradingDay = tradingDay(today);
        if (isTradingDay.isEmpty()) return unavailable("交易日历无法确认");
        if (!isTradingDay.get()) return new Batch(false, "交易所休市", List.of(), Map.of());
        if (minute.getHour() != 14 || minute.getMinute() < 50) return unavailable("当前不在尾盘扫描时段");
        var day = daily(today);

        Map<String,String[]> snapshots;
        try { snapshots = snapshots(); }
        catch (IOException | RuntimeException e) { return unavailable("盘中行情服务不可用"); }
        // 网络传输可能跨秒；报价与接收时刻比较，但始终限制在本轮分钟内。
        var received = LocalDateTime.now(clock);
        var endOfMinute = minute.withSecond(59).withNano(999999999);
        var asOf = received.isBefore(endOfMinute) ? received : endOfMinute;
        if (asOf.isBefore(minute.withSecond(0).withNano(0))) return unavailable("行情接收时钟与扫描时段不符");
        var skipped = new LinkedHashMap<String,String>();
        var prices = new LinkedHashMap<String,TailFeed.Price>();
        for (String code : stocks.keySet()) {
            try { prices.put(code, TailFeed.price(snapshots.get(TailFeed.symbol(code)), asOf)); }
            catch (IllegalArgumentException e) {
                var last = day.lastTrades.get(code);
                String reason = e.getMessage();
                if (minute.getMinute() >= 57 && last != null) {
                    reason += "；此前成交价 " + last.price.toPlainString() + "，行情时刻 " + last.time.toLocalTime();
                }
                skipped.put(code, reason);
            }
        }
        List<Quote> quotes = new ArrayList<>();
        var requests = new LinkedHashMap<String,CompletableFuture<List<BigDecimal>>>();
        prices.keySet().forEach(code -> requests.put(code, history(day,code)));
        // 冷启动或上游迟缓时保留该分钟已取得的行情。未结束的日线下载可供下一轮使用。
        var ready = CompletableFuture.allOf(requests.values().toArray(CompletableFuture[]::new));
        long remaining = Duration.between(LocalDateTime.now(clock),endOfMinute).toMillis();
        try { ready.get(Math.max(0, Math.min(12_000, remaining)), TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (TimeoutException | ExecutionException ignored) { /* 逐股处理。 */ }
        requests.forEach((code,request) -> {
            if (!request.isDone()) {
                skipped.put(code, "日线仍在加载");
                return;
            }
            try {
                var price = prices.get(code);
                // 每分钟从同一组完整日线重新计算，只追加本轮一个价格。
                var values = new ArrayList<>(request.join());
                values.add(price.value());
                var quote = new Quote(code,stocks.get(code),price.value(),price.time(),BuyPatterns.shape(values),price.kind());
                quotes.add(quote);
                if (minute.getMinute() < 57) day.lastTrades.put(code,quote);
            } catch (CompletionException e) {
                skipped.put(code, "历史交易日历或截至上一交易日的连续日线不可用");
            }
        });
        String status = quotes.isEmpty() ? "本分钟无有效行情" : skipped.isEmpty() ? "已扫描全部股票" : "部分股票行情不可用";
        return new Batch(true,status,List.copyOf(quotes),Map.copyOf(skipped),asOf);
    }

    private Batch unavailable(String reason) {
        var skipped = new LinkedHashMap<String,String>();
        stocks.keySet().forEach(code -> skipped.put(code,reason));
        return new Batch(true,reason,List.of(),Map.copyOf(skipped));
    }
}
