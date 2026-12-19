package com.pantak;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class TrainingJournal {
    static final String HEADER = "X-Training-Profile";
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final HistoricalMarket market;
    private final TrainingSamples samples;

    TrainingJournal(JdbcTemplate db, ObjectMapper json, HistoricalMarket market, TrainingSamples samples) {
        this.db = db;
        this.json = json;
        this.market = market;
        this.samples = samples;
    }

    static String profile(String header) {
        if (header != null && header.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) {
            return UUID.fromString(header).toString();
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少有效的训练档案凭证");
    }

    record Summary(String id, int shown, int total, boolean done, String symbol, BigDecimal returnPct, int trades, boolean futures) {}
    private record Stored(TrainingRound round, long version) {}

    List<Summary> history(String profile) {
        return db.query("""
            SELECT round_id, shown, total, done, symbol, return_pct, trade_count,
                EXISTS (SELECT 1 FROM futures_round f WHERE f.round_id = training_archive.round_id)
            FROM training_archive
            WHERE profile_id = ? ORDER BY sequence_id DESC
            """, (rs, i) -> new Summary(rs.getString(1), rs.getInt(2), rs.getInt(3), rs.getBoolean(4),
                rs.getString(5), rs.getBigDecimal(6), rs.getInt(7), rs.getBoolean(8)), profile);
    }

    @Transactional
    public TrainingRound.View start(String profile, MarketData data) {
        lockProfile(profile);
        return create(profile, data);
    }

    @Transactional
    public TrainingRound.View get(String profile, String id) {
        var row = loadOwned(profile, id);
        var extended = row.round().extendLegacyDemo();
        if (extended == row.round()) return row.round().view(id, row.version());
        return save(id, extended, row.version());
    }

    @Transactional
    public TrainingRound.View mutate(String profile, String id, String action, long version) {
        var row = loadOwned(profile, id);
        if (row.version() != version) throw TrainingRound.conflict("本局已更新，请重试");
        var round = row.round().extendLegacyDemo();
        if (action.equals("reset") || action.equals("switch")) {
            // 原局仍可继续；消耗版本号，使重试同一次换局请求不会多建一局。
            save(id, round, version);
            MarketData next = round.market();
            if (action.equals("switch")) next = next.futures() ? market.sampleFutures() : market.sample();
            if (action.equals("reset") && next.demoIndex() >= 0) next = MarketData.demo(next.demoIndex());
            return create(profile, next);
        }
        var next = switch (action) {
            case "next" -> round.advance();
            case "buy" -> round.trade(true);
            case "sell" -> round.trade(false);
            case "long", "short", "close" -> round.futuresTrade(action);
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        };
        if (next.market().futures()) return save(id, next, version);
        if (action.equals("next")) samples.reveal(profile, next);
        else samples.record(profile, id, next, next.trades().size() - 1, System.currentTimeMillis());
        return save(id, next, version);
    }

    private void lockProfile(String profile) {
        // 同一人的两个窗口可能跨局买入或揭示行情。写锁串行化资格判断和首次买入。
        db.update("INSERT INTO training_profile (id) VALUES (?) ON DUPLICATE KEY UPDATE id = VALUES(id)", profile);
    }

    private Stored loadOwned(String profile, String id) {
        lockProfile(profile);
        var row = db.query("SELECT state, version FROM training_round WHERE id = ? FOR UPDATE",
            (rs, i) -> new Stored(decode(rs.getString(1)), rs.getLong(2)), id)
            .stream().findFirst().orElseThrow(TrainingJournal::missing);
        var owners = db.queryForList("SELECT profile_id FROM training_archive WHERE round_id = ?", String.class, id);
        if (owners.isEmpty()) {
            archive(profile, row.round().view(id, row.version()));
            samples.migrate(profile, id, row.round());
            samples.reveal(profile, row.round());
        } else if (!profile.equals(owners.get(0))) {
            throw missing();
        }
        return row;
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "训练局不存在");
    }

    private TrainingRound.View create(String profile, MarketData data) {
        String id = UUID.randomUUID().toString();
        var round = TrainingRound.start(data);
        db.update("INSERT INTO training_round (id, version, state) VALUES (?, 0, ?)", id, encode(round));
        var view = round.view(id, 0);
        archive(profile, view);
        if (!data.futures()) samples.reveal(profile, round);
        return view;
    }

    private void archive(String profile, TrainingRound.View view) {
        if (view.futures()) db.update("INSERT INTO futures_round (round_id) VALUES (?)", view.id());
        db.update("""
            INSERT INTO training_archive (round_id, profile_id, shown, total, done, symbol, return_pct, trade_count)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """, view.id(), profile, view.shown(), view.total(), view.done(), view.symbol(), view.returnPct(), view.trades().size());
    }

    private TrainingRound.View save(String id, TrainingRound next, long version) {
        if (db.update("UPDATE training_round SET state = ?, version = ? WHERE id = ? AND version = ?",
            encode(next), version + 1, id, version) != 1) throw TrainingRound.conflict("本局已更新，请重试");
        var view = next.view(id, version + 1);
        db.update("""
            UPDATE training_archive SET shown = ?, total = ?, done = ?, symbol = ?, return_pct = ?, trade_count = ?
            WHERE round_id = ?
            """, view.shown(), view.total(), view.done(), view.symbol(), view.returnPct(), view.trades().size(), id);
        return view;
    }

    private String encode(TrainingRound round) {
        try {
            return json.writeValueAsString(round);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法保存训练数据", failure);
        }
    }

    private TrainingRound decode(String state) {
        try {
            return json.readValue(state, TrainingRound.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("无法读取训练数据", failure);
        }
    }
}
