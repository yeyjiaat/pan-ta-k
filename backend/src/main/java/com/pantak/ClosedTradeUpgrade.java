package com.pantak;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class ClosedTradeUpgrade implements ApplicationRunner {
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final TrainingSamples samples;
    private final ObjectMapper json;

    ClosedTradeUpgrade(JdbcTemplate db, TransactionTemplate transaction, TrainingSamples samples, ObjectMapper json) {
        this.db = db;
        this.transaction = transaction;
        this.samples = samples;
        this.json = json;
    }

    @Override
    public void run(ApplicationArguments args) {
        // 旧版只记每天第一笔。以缺少该笔为迁移标记，整局一起提交，重启后可继续。
        var rounds = db.query("""
            SELECT DISTINCT b.profile_id,b.round_id FROM buy_sample b
            WHERE b.closed_at IS NOT NULL AND NOT EXISTS (
                SELECT 1 FROM closed_trade c WHERE c.round_id=b.round_id AND c.trade_index=b.trade_index)
            """, (rs, i) -> new LegacyRound(rs.getString(1), rs.getString(2)));
        for (var round : rounds) {
            transaction.executeWithoutResult(tx -> {
                String state = db.queryForObject("SELECT state FROM training_round WHERE id=? FOR UPDATE",
                    String.class, round.id());
                try {
                    // 可还原的同日后续卖出从升级时生效，已保存的扫描快照仍使用当时的统计。
                    samples.restoreCloses(round.profile(), round.id(), json.readValue(state, TrainingRound.class),
                        System.currentTimeMillis());
                } catch (JsonProcessingException e) {
                    throw new IllegalStateException("无法从训练记录还原逐笔平仓", e);
                }
            });
        }
    }

    private record LegacyRound(String profile, String id) {}
}
