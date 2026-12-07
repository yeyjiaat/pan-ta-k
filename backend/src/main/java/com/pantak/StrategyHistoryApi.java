package com.pantak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipFile;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/strategy-history")
class StrategyHistoryApi {
    private final Path directory;
    private final ObjectMapper json;

    StrategyHistoryApi(@Value("${pantak.strategy-history:./data/strategy-history}") String directory, ObjectMapper json) {
        this.directory = Path.of(directory);
        this.json = json;
    }

    @GetMapping
    List<ObjectNode> list(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header) throws IOException {
        TrainingJournal.profile(header);
        if (!Files.exists(directory)) return List.of();
        var result = new ArrayList<ObjectNode>();
        try (var files = Files.list(directory)) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("[a-f0-9]{64}\\.zip")).toList()) {
                var summary = (ObjectNode) read(file, "summary.json");
                summary.put("id", file.getFileName().toString().substring(0, 64));
                result.add(summary);
            }
        }
        // 同一区间先展示限价复核，再展示基线。浏览历史不会写入个人盲盘样本。
        result.sort(Comparator.comparing((ObjectNode n) -> n.path("end").asText()).reversed()
            .thenComparing(Comparator.comparingDouble((ObjectNode n) -> n.path("discountPct").asDouble()).reversed())
            .thenComparing(n -> n.path("id").asText()));
        return result;
    }

    @GetMapping("/{id}/{code}")
    JsonNode stock(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header,
                   @PathVariable String id, @PathVariable String code) throws IOException {
        TrainingJournal.profile(header);
        if (!id.matches("[a-f0-9]{64}") || !code.matches("[0-9]{6}")) throw missing();
        return read(directory.resolve(id + ".zip"), code + ".json");
    }

    private JsonNode read(Path path, String member) throws IOException {
        if (!Files.isRegularFile(path)) throw missing();
        try (var archive = new ZipFile(path.toFile())) {
            var entry = archive.getEntry(member);
            if (entry == null) throw missing();
            try (var input = archive.getInputStream(entry)) {
                return json.readTree(input);
            }
        }
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "找不到这条策略复盘记录");
    }
}
