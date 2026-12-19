package com.pantak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

@Component
class HistoricalMarket {
    private static final ZoneId EXCHANGE_ZONE = ZoneId.of("Asia/Shanghai");
    static final int SOURCE_ID = -2;
    static final int FUTURES_ID = -3;
    static final Map<String, String> FUTURES = Map.of(
        "RB0", "螺纹钢", "HC0", "热轧卷板", "M0", "豆粕", "C0", "玉米",
        "A0", "豆一", "Y0", "豆油", "P0", "棕榈油");
    private final List<Map.Entry<String,String>> stocks;
    private final Path directory;
    private final ObjectMapper json;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6)).build();

    HistoricalMarket(ObjectMapper json, StockUniverse universe, @Value("${pantak.market-cache:./data/market}") String cache) throws IOException {
        this.json = json;
        directory = Path.of(cache);
        stocks = List.copyOf(universe.names.entrySet());
    }

    MarketData sample() {
        return sample(stocks, false);
    }

    MarketData sampleFutures() {
        return sample(FUTURES.entrySet(), true);
    }

    private MarketData sample(Collection<Map.Entry<String, String>> pool, boolean futures) {
        var random = ThreadLocalRandom.current();
        var candidates = new ArrayList<>(pool);
        Collections.shuffle(candidates, random);
        try {
            Exception lastFailure = null;
            int failures = 0;
            for (var instrument : candidates) {
                List<MarketData.Candle> candles;
                // 限制联网重试次数，但仍遍历剩余期货缓存。单个品种格式错误不影响其他品种。
                try { candles = history(instrument.getKey(), futures, failures < 3); }
                catch (IOException | DateTimeException | NumberFormatException failure) {
                    lastFailure = failure;
                    if (++failures >= 3 && !futures) throw failure;
                    continue;
                }
                if (candles.size() < MarketData.WARMUP + MarketData.DEMO_REPLAY_BARS) continue;
                int size = MarketData.WARMUP + MarketData.DEMO_REPLAY_BARS;
                int start = random.nextInt(candles.size() - size + 1);
                // 抽取相邻的真实交易日，并随局保存，以便刷新和重练精确还原。
                return new MarketData(instrument.getValue() + (futures ? "主连" : "") + "（" + instrument.getKey() + "）",
                    futures ? FUTURES_ID : SOURCE_ID,
                    List.copyOf(candles.subList(start, start + size)), MarketData.WARMUP);
            }
            throw new IOException("行情池中没有足够长的历史行情", lastFailure);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable(e);
        } catch (IOException | RuntimeException e) {
            throw unavailable(e);
        }
    }

    private ResponseStatusException unavailable(Exception cause) {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "历史日 K 暂时无法加载，请检查网络后重试", cause);
    }

    private List<MarketData.Candle> history(String code, boolean futures, boolean allowDownload) throws IOException, InterruptedException {
        Path file = directory.resolve(code + (futures ? ".jsonp" : ".json"));
        if (Files.isRegularFile(file)) {
            var downloadDate = LocalDate.ofInstant(Files.getLastModifiedTime(file).toInstant(), EXCHANGE_ZONE);
            var known = parse(Files.readAllBytes(file), downloadDate, futures);
            if (known.size() >= MarketData.WARMUP + MarketData.DEMO_REPLAY_BARS
                || downloadDate.equals(LocalDate.now(EXCHANGE_ZONE))) return known;
        }
        if (!allowDownload) return List.of();
        URI uri = futures
            ? URI.create("https://stock2.finance.sina.com.cn/futures/api/jsonp.php/var%20data=/InnerFuturesNewService.getDailyKLine?symbol=" + code)
            : URI.create("https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol="
                + TailFeed.symbol(code) + "&scale=240&ma=no&datalen=1500");
        var response = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(futures ? 8 : 15)).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("行情服务未返回数据");
        var bars = parse(response.body(), LocalDate.now(EXCHANGE_ZONE), futures);
        Files.createDirectories(directory);
        Path temp = Files.createTempFile(directory, code, ".tmp");
        try {
            Files.write(temp, response.body());
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
        return bars;
    }

    private List<MarketData.Candle> parse(byte[] raw, LocalDate downloadDate, boolean futures) throws IOException {
        List<MarketData.Candle> bars = new ArrayList<>();
        LocalDate previous = LocalDate.MIN;
        // 期货接口返回 JSONP，只解析数组数据，绝不执行外层脚本。
        JsonNode rows;
        if (futures) {
            String payload = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
            int start = payload.indexOf('['), end = payload.lastIndexOf(']');
            if (start < 0 || end <= start) throw new IOException("期货行情格式异常");
            rows = json.readTree(payload.substring(start, end + 1));
        } else {
            rows = json.readTree(raw);
        }
        if (rows == null || !rows.isArray()) throw new IOException("行情格式异常");
        int first = 0, end = rows.size();
        if (futures) {
            // 部分主连的早期行情有缺失。只在最近 1000 根已结束的日线中抽样。
            while (end > 0 && !LocalDate.parse(rows.get(end - 1).path("d").asText()).isBefore(downloadDate)) end--;
            first = Math.max(0, end - 1000);
        }
        for (int i = first; i < end; i++) {
            JsonNode row = rows.get(i);
            LocalDate day = LocalDate.parse(row.path(futures ? "d" : "day").asText());
            if (!day.isAfter(previous)) throw new IOException("行情日期顺序异常");
            previous = day;
            // 排除当天可能仍在交易的日 K。
            if (!day.isBefore(downloadDate)) continue;
            var open = new BigDecimal(row.path(futures ? "o" : "open").asText());
            var high = new BigDecimal(row.path(futures ? "h" : "high").asText());
            var low = new BigDecimal(row.path(futures ? "l" : "low").asText());
            var close = new BigDecimal(row.path(futures ? "c" : "close").asText());
            long volume = Long.parseLong(row.path(futures ? "v" : "volume").asText());
            if (low.signum() <= 0 || high.compareTo(open.max(close)) < 0
                || low.compareTo(open.min(close)) > 0 || volume < 0) throw new IOException("行情数据异常");
            bars.add(new MarketData.Candle(day, open, high, low, close, volume));
        }

        return bars;
    }
}
