package com.pantak;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

@SpringBootTest(properties="spring.datasource.url=${PAN_TA_K_TEST_DB_URL:jdbc:h2:mem:scan;MODE=MySQL;DB_CLOSE_DELAY=-1}")
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class ScanSnapshotTest {
    @Autowired TailScanner scanner;
    @Autowired JdbcTemplate db;

    @Test void freezesPersonalStatsAndCoveragePerMinuteAndRecordsGaps() {
        String me = UUID.randomUUID().toString(), other = UUID.randomUUID().toString();
        var t = LocalDateTime.of(2026,12,4,14,51,10);
        long cutoff = t.atZone(TailScanner.SHANGHAI).toInstant().toEpochMilli();
        for (int i = 0; i < 11; i++) {
            // 前十笔九盈一平，第十一笔在本次扫描后才卖出。
            db.update("""
                INSERT INTO buy_sample(profile_id,stock_code,buy_day,round_id,trade_index,shape,return_pct,closed_at,win)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, me,"601398",LocalDate.of(2024,1,1).plusDays(i),UUID.randomUUID().toString(),0,
                "ABOVE_UP", i < 9 ? 10 : 0, i == 10 ? cutoff + 1000 : cutoff - 1000,i < 9 ? 1 : 0);
        }
        var q = new TailMarket.Quote("601398","工商银行",BigDecimal.TEN,t,"ABOVE_UP","最新成交价");
        var batch = new TailMarket.Batch(true,"部分行情可用",List.of(q), Map.of("601318","报价过期"));
        scanner.store(t,batch);
        scanner.store(t.plusSeconds(2),new TailMarket.Batch(true,"重复执行",List.of(),Map.of()));
        var r = scanner.read(me,null,t.plusMinutes(2));
        assertEquals(10,r.samples());
        assertEquals(1,r.covered());
        assertEquals(1,r.qualifiedGroups());
        assertEquals(9,r.candidates().get(0).wins());
        assertEquals(0,new BigDecimal("9").compareTo(r.candidates().get(0).averageReturn()));
        assertEquals("报价过期",r.skipped().get("601318"));
        assertFalse(r.gaps().contains(r.minute()));
        assertEquals(0,scanner.read(other,r.minute(),t).samples());
        assertTrue(scanner.read(other,null,t).candidates().isEmpty());
    }
}
