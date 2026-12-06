package com.pantak;

import java.io.IOException;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class TrainingSamples {
    private static final Pattern SYMBOL_CODE = Pattern.compile("（([0-9]{6})）$");
    private final JdbcTemplate db;
    private final Set<String> pool;

    TrainingSamples(JdbcTemplate db) throws IOException {
        this.db = db;
        this.pool = new ClassPathResource("stocks.csv").getContentAsString(StandardCharsets.UTF_8)
            .lines().map(line -> line.split(",", 2)[0]).collect(Collectors.toUnmodifiableSet());
    }

    private String code(MarketData market) {
        if (market.demoIndex() != HistoricalMarket.SOURCE_ID) return null;
        var matcher = SYMBOL_CODE.matcher(market.symbol());
        return matcher.find() && pool.contains(matcher.group(1)) ? matcher.group(1) : null;
    }

    void reveal(String profile, TrainingRound round) {
        var market = round.market();
        String code = code(market);
        if (code == null) return;
        LocalDate day = market.candles().get(market.initialCount() + round.shown() - 1).date();
        db.update("""
            INSERT INTO training_seen (profile_id, stock_code, seen_through) VALUES (?, ?, ?)
            ON DUPLICATE KEY UPDATE seen_through = GREATEST(seen_through, VALUES(seen_through))
            """, profile, code, day);
    }

    void migrate(String profile, String id, TrainingRound round) {
        // 旧局只保存模拟交易日，没有实际操作时刻。认领后才让已有平仓进入统计。
        long claimedAt = System.currentTimeMillis();
        for (int i = 0; i < round.trades().size(); i++) record(profile, id, round, i, claimedAt);
    }

    void record(String profile, String id, TrainingRound round, int index, long now) {
        String code = code(round.market());
        if (code == null) return;
        var trade = round.trades().get(index);
        if (trade.side().equals("BUY")) {
            addBuy(profile, code, id, index, round, trade.date());
            return;
        }
        recordClose(profile, id, round, index, now, code);
    }

    private void recordClose(String profile, String id, TrainingRound round, int index, long now, String code) {
        // 每笔卖出与紧邻的买入配对。买点登记负责盲测资格，成交序号负责区分同一天的多次操作。
        var trade = round.trades().get(index);
        var buy = round.trades().get(index - 1);
        var pnl = trade.price().subtract(buy.price()).movePointRight(2).divide(buy.price(), 8, RoundingMode.HALF_UP);
        db.update("""
            INSERT INTO closed_trade(profile_id,round_id,trade_index,shape,return_pct,win,closed_at)
            SELECT profile_id,round_id,?,shape,?,?,
                   CASE WHEN trade_index = ? THEN COALESCE(closed_at, ?) ELSE ? END
            FROM buy_sample
            WHERE profile_id = ? AND stock_code = ? AND buy_day = ? AND round_id = ? AND trade_index <= ?
            ON DUPLICATE KEY UPDATE closed_at = closed_trade.closed_at
            """, index - 1, pnl, trade.price().compareTo(buy.price()) > 0 ? 1 : 0,
            index - 1, now, now, profile, code, buy.date(), id, index - 1);
    }

    void restoreCloses(String profile, String id, TrainingRound round, long now) {
        String code = code(round.market());
        if (code == null) return;
        for (int i = 1; i < round.trades().size(); i++) {
            if (round.trades().get(i).side().equals("SELL")) recordClose(profile, id, round, i, now, code);
        }
    }

    private void addBuy(String profile, String code, String id, int index, TrainingRound round, LocalDate day) {
        boolean sawFuture = db.queryForObject("""
            SELECT COUNT(*) FROM training_seen WHERE profile_id = ? AND stock_code = ? AND seen_through > ?
            """, Integer.class, profile, code, day) > 0;
        if (sawFuture) return;
        boolean sampled = db.queryForObject("""
            SELECT COUNT(*) FROM buy_sample WHERE profile_id = ? AND stock_code = ? AND buy_day = ?
            """, Integer.class, profile, code, day) > 0;
        if (sampled) return;
        // 迁移时的局面可能已揭示卖出日。指标严格截断在该笔买入日。
        var closes = round.market().candles().stream().takeWhile(bar -> !bar.date().isAfter(day))
            .map(MarketData.Candle::close).toList();
        String shape = BuyPatterns.shape(closes);
        db.update("""
            INSERT INTO buy_sample (profile_id, stock_code, buy_day, round_id, trade_index, shape)
            VALUES (?, ?, ?, ?, ?, ?)
            """, profile, code, day, id, index, shape);
    }
}
