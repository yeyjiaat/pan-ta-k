package com.pantak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.Charset;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

final class TailFeed {
    @FunctionalInterface
    interface Get { byte[] read(URI uri) throws IOException; }

    private static final Pattern ROW = Pattern.compile("var hq_str_((?:sh|sz|bj)\\d{6})=\"([^\"]*)\";");
    private final ObjectMapper json;
    private final Get get;

    TailFeed(ObjectMapper json, Get get) {
        this.json = json;
        this.get = get;
    }

    static Get http() {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        return uri -> {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4))
                .header("Referer", "https://" + (uri.getHost().endsWith("szse.cn") ? "www.szse.cn" : "finance.sina.com.cn") + "/")
                .GET().build();
            try {
                var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200) throw new IOException("行情服务访问失败");
                return response.body();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
            }
        };
    }

    Map<LocalDate,Boolean> month(YearMonth month) throws IOException {
        var uri = URI.create("https://www.szse.cn/api/report/exchange/onepersistenthour/monthList?month=" + month);
        var result = new HashMap<LocalDate,Boolean>();
        for (JsonNode row : json.readTree(get.read(uri)).path("data")) {
            var day = LocalDate.parse(row.path("jyrq").asText());
            String flag = row.path("jybz").asText();
            if (!month.equals(YearMonth.from(day)) || !Set.of("0","1").contains(flag)
                || result.put(day, flag.equals("1")) != null) throw new IOException("交易日历数据异常");
        }
        if (result.size() != month.lengthOfMonth()) throw new IOException("交易日历日期不完整");
        return Map.copyOf(result);
    }

    static String symbol(String code) {
        return (code.startsWith("6") ? "sh" : code.startsWith("92") ? "bj" : "sz") + code;
    }

    Map<String,String[]> snapshots(Set<String> codes) throws IOException {
        String symbols = String.join(",", codes.stream().map(TailFeed::symbol).toList());
        var uri = URI.create("https://hq.sinajs.cn/list=" + symbols);
        var matcher = ROW.matcher(new String(get.read(uri), Charset.forName("GB18030")));
        var result = new HashMap<String,String[]>();
        while (matcher.find()) result.put(matcher.group(1), matcher.group(2).split(",", -1));
        return result;
    }

    record Price(BigDecimal value, LocalDateTime time, String kind) {}

    static Price price(String[] fields, LocalDateTime asOf) {
        if (fields == null || fields.length < 33) throw new IllegalArgumentException("缺少带交易状态的行情快照");
        if (!fields[32].equals("00")) throw new IllegalArgumentException("停牌或交易状态未确认");
        LocalDateTime time;
        try { time = LocalDateTime.of(LocalDate.parse(fields[30]), LocalTime.parse(fields[31])); }
        catch (DateTimeException e) { throw new IllegalArgumentException("缺少有效行情时标"); }
        if (time.isAfter(asOf) || time.isBefore(asOf.withSecond(0).withNano(0)))
            throw new IllegalArgumentException("行情时标不在本次扫描时段");
        if (asOf.getMinute() >= 57) {
            // 沪深集合竞价在买一、卖一同时揭示虚拟撮合价及匹配量。最新成交价可能仍是 14:57 前的值。
            var bid = decimal(fields[11]);
            var ask = decimal(fields[21]);
            var bidSize = decimal(fields[10]);
            var askSize = decimal(fields[20]);
            if (bid.signum() <= 0 || bid.compareTo(ask) != 0 || bidSize.signum() <= 0 || bidSize.compareTo(askSize) != 0)
                throw new IllegalArgumentException("集合竞价缺少有效参考价或匹配量");
            return new Price(bid, time, "集合竞价参考价");
        }
        var last = decimal(fields[3]);
        if (last.signum() <= 0 || decimal(fields[8]).signum() <= 0 || decimal(fields[1]).signum() <= 0)
            throw new IllegalArgumentException("当日尚无有效成交");
        return new Price(last, time, "最新成交价");
    }

    private static BigDecimal decimal(String field) {
        if (field.length() > 24 || !field.matches("\\d+(?:\\.\\d+)?")) throw new IllegalArgumentException("行情数字缺失或无效");
        return new BigDecimal(field);
    }

    List<BigDecimal> closes(String code, List<LocalDate> sessions) throws IOException {
        var uri = URI.create("https://quotes.sina.cn/cn/api/json_v2.php/CN_MarketDataService.getKLineData?symbol="
            + symbol(code) + "&scale=240&ma=no&datalen=" + (sessions.size() + 1));
        var result = new ArrayList<BigDecimal>();
        LocalDate previous = LocalDate.MIN;
        for (JsonNode row : json.readTree(get.read(uri))) {
            var date = LocalDate.parse(row.path("day").asText());
            if (!date.isAfter(previous)) throw new IOException("日线日期异常");
            previous = date;
            if (date.isBefore(sessions.get(0)) || date.isAfter(sessions.get(sessions.size()-1))) continue;
            if (result.size() >= sessions.size() || !date.equals(sessions.get(result.size())))
                throw new IOException("日线交易日不连续");
            var close = decimal(row.path("close").asText());
            var open = decimal(row.path("open").asText());
            var low = decimal(row.path("low").asText());
            var high = decimal(row.path("high").asText());
            if (low.signum() <= 0 || high.compareTo(open.max(close)) < 0 || low.compareTo(open.min(close)) > 0
                || decimal(row.path("volume").asText()).signum() <= 0) throw new IOException("日线成交数据异常");
            result.add(close);
        }
        if (result.size() != sessions.size()) throw new IOException("日线交易日缺失");
        return List.copyOf(result);
    }
}
