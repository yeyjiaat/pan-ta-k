package com.pantak;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

class ScanCoverageTest {
    private final DriverManagerDataSource data = new DriverManagerDataSource(
        "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    private final JdbcTemplate db = new JdbcTemplate(data);
    private final TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(data));

    ScanCoverageTest() {
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(data);
    }

    @Test void restartRecoversEntireMissingTradingDayAndExcludesPreinstallMinutesAndHolidays() {
        var fri = LocalDate.of(2026,12,4);
        var tue = fri.plusDays(4);
        Function<LocalDate,Optional<Boolean>> calendar = day -> Optional.of(!day.equals(fri.plusDays(3)));
        var first = new ScanCoverage(db, tx, calendar);
        first.check(fri.atTime(14,57,15));
        db.update("INSERT INTO tail_scan(scan_minute,snapshot) VALUES (?,?)", "2026-12-04T14:58", "{}");

        var restarted = new ScanCoverage(db, tx, calendar);
        var now = tue.plusDays(1).atTime(14,51,37);
        restarted.check(now);
        var minutes = restarted.gaps(fri.atStartOfDay(), now);
        assertEquals(13, minutes.size());
        assertTrue(minutes.contains("2026-12-04T14:57"));
        assertTrue(minutes.contains("2026-12-04T14:59"));
        assertTrue(minutes.contains("2026-12-09T14:50"));
        assertFalse(minutes.contains("2026-12-09T14:51"));
        for (int i = 50; i <= 59; i++) assertTrue(minutes.contains("2026-12-08T14:" + i));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM tail_scan", Integer.class));
    }

    @Test void twoCheckersCanRetryAnUnconfirmedDateWithoutBlockingLaterDatesOrFetchingOnRead() throws Exception {
        var firstDay = LocalDate.of(2026,12,2);
        var nextDay = firstDay.plusDays(1);
        var confirmed = new ConcurrentHashMap<LocalDate,Boolean>();
        confirmed.put(nextDay, true);
        Function<LocalDate,Optional<Boolean>> calendar = day -> Optional.ofNullable(confirmed.get(day));
        var a = new ScanCoverage(db, tx, calendar);
        var b = new ScanCoverage(db, tx, calendar);
        a.check(firstDay.atTime(14,59));
        LocalDateTime now = nextDay.atTime(15,0);
        var start = new CountDownLatch(1);
        Callable<Void> job1 = () -> { start.await(); a.check(now); return null; };
        Callable<Void> job2 = () -> { start.await(); b.check(now); return null; };
        var threads = Executors.newFixedThreadPool(2);
        try {
            var run1 = threads.submit(job1);
            var run2 = threads.submit(job2);
            start.countDown();
            run1.get(10, TimeUnit.SECONDS);
            run2.get(10, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }
        var readOnly = new ScanCoverage(db, tx, day -> { throw new AssertionError("页面读取请求了交易日历"); });
        assertEquals(10, readOnly.gaps(null, now).size());
        confirmed.put(firstDay, true);
        a.check(now);
        b.check(now);
        assertEquals(11, readOnly.gaps(null, now).size());
        // 一个在途扫描若稍后提交，页面应立即看到已存在的快照。
        db.update("INSERT INTO tail_scan(scan_minute,snapshot) VALUES (?,?)", "2026-12-02T14:59", "{}");
        assertEquals(10, readOnly.gaps(null, now).size());
    }
}
