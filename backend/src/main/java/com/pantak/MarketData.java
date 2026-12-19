package com.pantak;

import java.io.*;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

record MarketData(String symbol, int demoIndex, List<Candle> candles, Integer warmup) {
    static final int WARMUP = 300;
    static final int DEMO_REPLAY_BARS = 299;
    private static final int MAX_ROWS = 500;
    private static final String HEADER = "date,open,high,low,close,volume";

    record Candle(LocalDate date, BigDecimal open, BigDecimal high, BigDecimal low,
                  BigDecimal close, long volume) {}

    boolean futures() {
        return demoIndex == HistoricalMarket.FUTURES_ID;
    }

    int initialCount() {
        // 旧训练局中未保存预显示数量，按创建时的 80 根恢复。
        return warmup == null ? 80 : warmup;
    }

    static MarketData readCsv(String symbol, InputStream input) throws IOException {
        if (symbol == null || symbol.isBlank() || symbol.strip().length() > 50) {
            throw invalid("请输入 1 至 50 字的标的名称");
        }
        try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            String header = reader.readLine();
            if (header == null || !String.join(",", splitFields(header.replaceFirst("^\uFEFF", ""))).equalsIgnoreCase(HEADER)) {
                throw invalid("CSV 表头应为 " + HEADER);
            }
            List<Candle> candles = new ArrayList<>();
            String line;
            int lineNumber = 1;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) continue;
                if (candles.size() >= MAX_ROWS) throw invalid("CSV 最多支持 500 根日 K");
                try {
                    String[] fields = splitFields(line);
                    if (fields.length != 6) throw new IllegalArgumentException();
                    var date = LocalDate.parse(fields[0].strip());
                    BigDecimal open = price(fields[1]);
                    BigDecimal high = price(fields[2]);
                    BigDecimal low = price(fields[3]);
                    BigDecimal close = price(fields[4]);
                    long volume = Long.parseLong(fields[5].strip());
                    if (volume < 0 || volume > 1_000_000_000_000L
                        || high.compareTo(open.max(close)) < 0 || low.compareTo(open.min(close)) > 0
                        || (!candles.isEmpty() && !date.isAfter(candles.get(candles.size() - 1).date()))) {
                        throw new IllegalArgumentException();
                    }
                    candles.add(new Candle(date, open, high, low, close, volume));
                } catch (IllegalArgumentException | java.time.DateTimeException invalidRow) {
                    throw invalid("CSV 第 " + lineNumber + " 行无效，请检查日期顺序和 OHLCV");
                }
            }
            if (candles.size() <= WARMUP) throw invalid("CSV 至少需要 301 根日 K");
            return new MarketData(symbol.strip(), -1, List.copyOf(candles), WARMUP);
        }
    }

    private static String[] splitFields(String line) {
        // 日期和数字字段内部没有分隔符，可接受常见导出文件中的外层双引号。
        return Arrays.stream(line.split(",", -1)).map(String::strip)
            .map(value -> value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1) : value)
            .toArray(String[]::new);
    }

    private static BigDecimal price(String field) {
        String raw = field.strip();
        if (!raw.matches("[0-9]{1,7}(\\.[0-9]{1,4})?")) throw new IllegalArgumentException();
        BigDecimal value = new BigDecimal(raw);
        if (value.signum() <= 0) throw new IllegalArgumentException();
        return value;
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    static MarketData demo(int index) {
        var random = new Random(8028L + index * 71);
        List<Candle> candles = new ArrayList<>();
        LocalDate day = LocalDate.of(2025, 2, 10).plusWeeks(index * 5L);
        double close = 26 + index * 2.4;
        for (int i = 0; i < WARMUP + DEMO_REPLAY_BARS; i++) {
            while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
                day = day.plusDays(1);
            }
            double open = close + random.nextGaussian() * .24;
            double delta = Math.sin(i / 8.0 + index) * .26 + random.nextGaussian() * .51;
            close = Math.max(10, open + delta);
            double high = Math.max(open, close) + .10 + random.nextDouble() * .35;
            double low = Math.min(open, close) - .10 - random.nextDouble() * .35;
            long volume = Math.round(85000 + Math.abs(delta) * 260000 + random.nextDouble() * 125000);
            candles.add(new Candle(day, rounded(open), rounded(high), rounded(low), rounded(close), volume));
            day = day.plusDays(1);
        }
        return new MarketData("演示标的 " + (index + 1), index, List.copyOf(candles), WARMUP);
    }

    private static BigDecimal rounded(double number) {
        return BigDecimal.valueOf(number).setScale(2, RoundingMode.HALF_UP);
    }
}
