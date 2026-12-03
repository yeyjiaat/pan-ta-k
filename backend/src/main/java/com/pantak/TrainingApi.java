package com.pantak;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class TrainingApi {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    TrainingApi(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    @PostMapping("/sessions")
    TrainingRound.View start() {
        return create(MarketData.demo(ThreadLocalRandom.current().nextInt(4)));
    }

    @PostMapping("/import")
    TrainingRound.View importCsv(@RequestParam String symbol, @RequestParam MultipartFile file)
        throws IOException {
        return create(MarketData.readCsv(symbol, file.getInputStream()));
    }

    @GetMapping("/sessions/{id}")
    TrainingRound.View get(@PathVariable UUID id) {
        var row = load(id);
        var extended = row.round().extendLegacyDemo();
        if (extended == row.round()) return extended.view(id.toString(), row.version());
        if (save(id, row.version(), extended)) return extended.view(id.toString(), row.version() + 1);
        var current = load(id);
        return current.round().view(id.toString(), current.version());
    }

    @PostMapping("/sessions/{id}/{action}")
    TrainingRound.View mutate(@PathVariable UUID id, @PathVariable String action,
                              @RequestParam long version) {
        var row = load(id);
        String stale = "本局已更新，请重试";
        if (version != row.version()) throw TrainingRound.conflict(stale);
        var round = row.round().extendLegacyDemo();
        var next = switch (action) {
            case "next" -> round.advance();
            case "buy" -> round.trade(true);
            case "sell" -> round.trade(false);
            case "reset" -> TrainingRound.start(round.market().demoIndex() >= 0
                ? MarketData.demo(round.market().demoIndex()) : round.market());
            case "switch" -> TrainingRound.start(MarketData.demo((round.market().demoIndex() + 1) % 4));
            default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        };
        // 用版本号原子更新，避免双击或多个标签页重复推进、成交。
        if (!save(id, version, next)) throw TrainingRound.conflict(stale);
        return next.view(id.toString(), version + 1);
    }

    private boolean save(UUID id, long version, TrainingRound next) {
        return db.update("UPDATE training_round SET state = ?, version = ? WHERE id = ? AND version = ?",
            encode(next), version + 1, id.toString(), version) == 1;
    }

    private TrainingRound.View create(MarketData market) {
        String id = UUID.randomUUID().toString();
        var round = TrainingRound.start(market);
        db.update("INSERT INTO training_round (id, version, state) VALUES (?, ?, ?)", id, 0, encode(round));
        return round.view(id, 0);
    }

    private StoredRound load(UUID id) {
        return db.query("SELECT version, state FROM training_round WHERE id = ?",
            (rs, index) -> new StoredRound(rs.getLong("version"), decode(rs.getString("state"))), id.toString())
            .stream().findFirst().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "训练局不存在"));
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

    private record StoredRound(long version, TrainingRound round) {}
}
