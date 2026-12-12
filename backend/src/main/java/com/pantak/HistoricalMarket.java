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
        var random = ThreadLocalRandom.current();
        var candidates = new ArrayList<>(stocks);
        Collections.shuffle(candidates, random);
        try {
            IOException lastFailure = null;
            int failures = 0;
            for (var stock : candidates) {
                List<MarketData.Candle> candles;
                try { candles = history(stock.getKey()); }
                catch (IOException failure) {
                    lastFailure = failure;
                    if (++failures >= 3) throw failure;
                    continue;
                }
                if (candles.size() < MarketData.WARMUP + MarketData.DEMO_REPLAY_BARS) continue;
                int size = MarketData.WARMUP + MarketData.DEMO_REPLAY_BARS;
                int start = random.nextInt(candles.size() - size + 1);
                // 抽取相邻的真实交易日，并随局保存，以便刷新和重练精确还原。
                return new MarketData(stock.getValue() + "（" + stock.getKey() + "）", SOURCE_ID,
                    List.copyOf(candles.subList(start, start + size)), MarketData.WARMUP);
            }
            throw new IOException("股票池中没有足够长的历史行情", lastFailure);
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

    private List<MarketData.Candle> history(String code) throws IOException, InterruptedException {
        Path file = directory.resolve(code + ".json");
        if (Files.isRegularFile(file)) {
            var downloadDate = LocalDate.ofInstant(Files.getLastModifiedTime(file).toInstant(), EXCHANGE_ZONE);
            var known = parse(Files.readAllBytes(file), downloadDate);
            if (known.size() >= MarketData.WARMUP + MarketData.DEMO_REPLAY_BARS
                || downloadDate.equals(LocalDate.now(EXCHANGE_ZONE))) return known;
        }
        String symbol = TailFeed.symbol(code);
        URI uri = URI.create("https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol="
            + symbol + "&scale=240&ma=no&datalen=1500");
        var response = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15)).GET().build(),
            HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) throw new IOException("行情服务未返回数据");
        var bars = parse(response.body(), LocalDate.now(EXCHANGE_ZONE));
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

    private List<MarketData.Candle> parse(byte[] raw, LocalDate downloadDate) throws IOException {
        List<MarketData.Candle> bars = new ArrayList<>();
        LocalDate previous = LocalDate.MIN;
        var rows = json.readTree(raw);
        if (rows == null || !rows.isArray()) throw new IOException("行情格式异常");
        for (JsonNode row : rows) {
            LocalDate day = LocalDate.parse(row.path("day").asText());
            if (!day.isAfter(previous)) throw new IOException("行情日期顺序异常");
            previous = day;
            // 排除当天可能仍在交易的日 K。
            if (!day.isBefore(downloadDate)) continue;
            var open = new BigDecimal(row.path("open").asText());
            var high = new BigDecimal(row.path("high").asText());
            var low = new BigDecimal(row.path("low").asText());
            var close = new BigDecimal(row.path("close").asText());
            long volume = Long.parseLong(row.path("volume").asText());
            if (low.signum() <= 0 || high.compareTo(open.max(close)) < 0
                || low.compareTo(open.min(close)) > 0 || volume < 0) throw new IOException("行情数据异常");
            bars.add(new MarketData.Candle(day, open, high, low, close, volume));
        }

        return bars;
    }
}
