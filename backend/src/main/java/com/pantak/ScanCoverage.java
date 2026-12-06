package com.pantak;

import jakarta.annotation.PreDestroy;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class ScanCoverage {
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm");
    private static final Logger LOG = LoggerFactory.getLogger(ScanCoverage.class);
    private static final String MISSING = """
        SELECT c.scan_minute FROM tail_coverage_minute c
        WHERE c.confirmed = TRUE AND c.scan_minute < ?
          AND NOT EXISTS (SELECT 1 FROM tail_scan s WHERE s.scan_minute = c.scan_minute)
        """;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Function<LocalDate,Optional<Boolean>> calendar;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(task -> {
        var thread = new Thread(task, "scan-coverage");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    ScanCoverage(JdbcTemplate db, TransactionTemplate tx, TailMarket market) {
        this(db, tx, date -> market.cachedTradingDay(date).or(() -> market.tradingDay(date)));
    }

    ScanCoverage(JdbcTemplate db, TransactionTemplate tx, Function<LocalDate,Optional<Boolean>> calendar) {
        this.db = db;
        this.tx = tx;
        this.calendar = calendar;
    }

    @EventListener(ApplicationReadyEvent.class)
    void monitor() {
        // 首次安装时刻即为监控起点。交易日历的补查在独立后台线程运行。
        initialize(LocalDateTime.now(TailScanner.SHANGHAI));
        worker.scheduleWithFixedDelay(() -> {
            try {
                check(LocalDateTime.now(TailScanner.SHANGHAI));
            } catch (RuntimeException failure) {
                LOG.warn("尾盘漏扫核对暂未完成，将继续重试", failure);
            }
        }, 0, 1, TimeUnit.MINUTES);
    }

    @PreDestroy
    void shutdown() { worker.shutdownNow(); }

    private void initialize(LocalDateTime now) {
        db.update("""
            INSERT INTO tail_coverage_cursor(worker_id,next_minute) VALUES (1,?)
            ON DUPLICATE KEY UPDATE worker_id=VALUES(worker_id)
            """, MINUTE.format(now));
    }

    void check(LocalDateTime now) {
        var until = now.truncatedTo(ChronoUnit.MINUTES);
        tx.executeWithoutResult(status -> enqueue(until));
        var days = db.queryForList("""
            SELECT DISTINCT SUBSTRING(scan_minute,1,10) FROM tail_coverage_minute
            WHERE confirmed=FALSE ORDER BY 1 DESC
            """, String.class);
        for (String day : days) {
            var date = LocalDate.parse(day);
            var trading = calendar.apply(date);
            if (trading.isPresent()) confirm(date, trading.get());
        }
    }

    private void enqueue(LocalDateTime until) {
        initialize(until);
        String cursor = db.queryForObject("SELECT next_minute FROM tail_coverage_cursor WHERE worker_id=1 FOR UPDATE", String.class);
        var from = LocalDateTime.parse(cursor, MINUTE);
        if (!from.isBefore(until)) return;
        // 推进游标与登记待查分钟同事务；后续若缺交易日历，仍可处理其他日期。
        for (var day = from.toLocalDate(); !day.isAfter(until.toLocalDate()); day = day.plusDays(1)) {
            if (day.getDayOfWeek().getValue() > 5) continue;
            for (int i = 50; i <= 59; i++) {
                var minute = day.atTime(14,i);
                if (minute.isBefore(from) || !minute.isBefore(until)) continue;
                String key = MINUTE.format(minute);
                db.update("""
                    INSERT INTO tail_coverage_minute(scan_minute,confirmed)
                    SELECT ?,FALSE WHERE NOT EXISTS (SELECT 1 FROM tail_scan WHERE scan_minute=?)
                    """, key, key);
            }
        }
        db.update("UPDATE tail_coverage_cursor SET next_minute=? WHERE worker_id=1", MINUTE.format(until));
    }

    private void confirm(LocalDate day, boolean trading) {
        String start = MINUTE.format(day.atTime(14,50)), end = MINUTE.format(day.atTime(14,59));
        if (trading) {
            db.update("UPDATE tail_coverage_minute SET confirmed=TRUE WHERE confirmed=FALSE AND scan_minute BETWEEN ? AND ?",
                start,end);
        } else {
            db.update("DELETE FROM tail_coverage_minute WHERE confirmed=FALSE AND scan_minute BETWEEN ? AND ?", start,end);
        }
    }

    List<String> gaps(LocalDateTime selected, LocalDateTime now) {
        String until = MINUTE.format(now);
        var missing = new TreeSet<>(db.queryForList(MISSING + " ORDER BY c.scan_minute DESC LIMIT 100", String.class, until));
        if (selected != null) {
            var day = selected.toLocalDate();
            missing.addAll(db.queryForList(MISSING + " AND c.scan_minute BETWEEN ? AND ?", String.class,
                until, MINUTE.format(day.atTime(14,50)), MINUTE.format(day.atTime(14,59))));
        }
        return List.copyOf(missing);
    }
}
