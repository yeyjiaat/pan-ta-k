package com.pantak;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
class TailScanner {
    static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm");
    private static final Logger LOG = LoggerFactory.getLogger(TailScanner.class);
    private static final String GROUPS = """
        SELECT profile_id, shape, SUM(win) wins, COUNT(*) sample_count, AVG(return_pct) mean_return
        FROM closed_trade WHERE closed_at <= ? GROUP BY profile_id, shape
        """;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    private final TailMarket market;
    private final ScanCoverage coverage;
    private String lastAttempt;

    TailScanner(JdbcTemplate db, ObjectMapper json, TransactionTemplate transaction, TailMarket market, ScanCoverage coverage) {
        this.db = db;
        this.json = json;
        this.transaction = transaction;
        this.market = market;
        this.coverage = coverage;
    }

    record Candidate(String code, String name, BigDecimal price, LocalDateTime time, String shape,
                     String kind, long wins, long count, BigDecimal averageReturn) {}
    record Result(String minute, String status, int covered, int poolSize, Map<String, String> skipped,
                  List<String> gaps, List<String> available, long samples, long matureGroups, long qualifiedGroups,
                  List<Candidate> candidates) {}
    private record Stats(long wins, long count, BigDecimal average) {
        boolean qualified() { return BuyPatterns.qualifies(wins, count); }
    }

    static boolean inWindow(LocalDateTime time) {
        return time.getDayOfWeek().getValue() <= 5 && time.getHour() == 14 && time.getMinute() >= 50;
    }

    @Scheduled(cron = "${pantak.scan-cron:5/10 50-59 14 * * MON-FRI}", zone = "Asia/Shanghai")
    void tick() {
        var now = LocalDateTime.now(SHANGHAI);
        // 给该分钟的首批报价留出发布时间；在窗口内启动后仍可执行当前分钟。
        if (!inWindow(now)) return;
        String key = MINUTE.format(now);
        if (key.equals(lastAttempt)) return;
        if (db.queryForObject("SELECT COUNT(*) FROM tail_scan WHERE scan_minute=?", Integer.class, key) == 0) {
            TailMarket.Batch batch;
            try {
                batch = market.scan(now);
            } catch (RuntimeException failure) {
                LOG.warn("尾盘行情读取失败 {}", key, failure);
                batch = new TailMarket.Batch(true, "未能取得本分钟行情", List.of(), Map.of());
            }
            if (batch.tradingDay()) store(now, batch);
        }
        lastAttempt = key;
    }

    void store(LocalDateTime time, TailMarket.Batch batch) {
        String key = MINUTE.format(time);
        String encoded;
        try {
            encoded = json.writeValueAsString(batch);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("扫描快照无法写入", e);
        }
        var observed = batch.observedAt() == null ? time : batch.observedAt();
        long cutoff = observed.atZone(SHANGHAI).toInstant().toEpochMilli();
        try {
            transaction.executeWithoutResult(tx -> {
                // 行情和扫描时已完成的个人统计一起落库。以后完成的交易不会改变旧提示。
                db.update("INSERT INTO tail_scan(scan_minute,snapshot) VALUES(?,?)", key, encoded);
                db.update("""
                    INSERT INTO tail_stats(scan_minute,profile_id,shape,wins,sample_count,mean_return)
                    SELECT ?, profile_id, shape, wins, sample_count, mean_return FROM (
                    """ + GROUPS + ") grouped_stats", key, cutoff);
            });
        } catch (DuplicateKeyException e) {
            // 多实例碰到同一分钟时，由先提交的快照负责该分钟。
            if (db.queryForObject("SELECT COUNT(*) FROM tail_scan WHERE scan_minute=?", Integer.class, key) == 0) throw e;
        }
    }

    Result read(String profile, String requested, LocalDateTime now) {
        List<String> available = db.queryForList(
            "SELECT scan_minute FROM tail_scan ORDER BY scan_minute DESC LIMIT 100", String.class);
        String key = requested == null ? available.stream().findFirst().orElse(null) : requested;
        if (key == null) {
            var stats = stats(profile, null, now);
            return result(null, "尚无扫描记录。交易日 14:50–14:59 自动扫描", List.of(),
                Map.of(), coverage.gaps(null, now), available, stats);
        }
        LocalDateTime time;
        try {
            time = LocalDateTime.parse(key, MINUTE);
            if (!inWindow(time) || !MINUTE.format(time).equals(key)) throw new IllegalArgumentException();
        } catch (DateTimeException | IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "扫描分钟无效");
        }
        var rows = db.queryForList("SELECT snapshot FROM tail_scan WHERE scan_minute=?", String.class, key);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "该分钟没有扫描记录");
        TailMarket.Batch batch;
        try {
            batch = json.readValue(rows.get(0), TailMarket.Batch.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("无法读取行情快照", e);
        }
        return result(key, batch.status(), batch.quotes(), batch.skipped(), coverage.gaps(time, now),
            available, stats(profile, key, now));
    }

    private Map<String, Stats> stats(String profile, String key, LocalDateTime now) {
        String sql;
        Object[] params;
        if (key == null) {
            sql = """
                SELECT shape, SUM(win) wins, COUNT(*) sample_count, AVG(return_pct) mean_return
                FROM closed_trade WHERE profile_id=? AND closed_at<=? GROUP BY shape
                """;
            params = new Object[]{profile, now.atZone(SHANGHAI).toInstant().toEpochMilli()};
        } else {
            sql = "SELECT shape,wins,sample_count,mean_return FROM tail_stats WHERE profile_id=? AND scan_minute=?";
            params = new Object[]{profile, key};
        }
        Map<String, Stats> groups = new HashMap<>();
        db.query(sql, rs -> {
            groups.put(rs.getString("shape"), new Stats(rs.getLong("wins"), rs.getLong("sample_count"),
                rs.getBigDecimal("mean_return")));
        }, params);
        return groups;
    }

    private Result result(String key, String status, List<TailMarket.Quote> quotes, Map<String, String> skipped,
                          List<String> gaps, List<String> available, Map<String, Stats> groups) {
        List<Candidate> matches = new ArrayList<>();
        for (var q : quotes) {
            var stats = groups.get(q.shape());
            if (stats != null && stats.qualified()) {
                matches.add(new Candidate(q.code(), q.name(), q.price(), q.time(), q.shape(), q.kind(),
                    stats.wins(), stats.count(), stats.average()));
            }
        }
        matches.sort(Comparator.comparing(Candidate::averageReturn).reversed().thenComparing(Candidate::code));
        return new Result(key, status, quotes.size(), key == null ? market.poolSize() : quotes.size() + skipped.size(), skipped, gaps, available,
            groups.values().stream().mapToLong(Stats::count).sum(),
            groups.values().stream().filter(s -> s.count() >= 10).count(),
            groups.values().stream().filter(Stats::qualified).count(), matches);
    }

}
