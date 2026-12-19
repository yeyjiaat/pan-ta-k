package com.pantak;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
class TrainingApi {
    private final TrainingJournal journal;
    private final HistoricalMarket history;

    TrainingApi(TrainingJournal journal, HistoricalMarket history) {
        this.journal = journal;
        this.history = history;
    }

    @GetMapping("/history")
    List<TrainingJournal.Summary> history(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header) {
        return journal.history(TrainingJournal.profile(header));
    }

    @PostMapping("/sessions")
    TrainingRound.View start(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header) {
        return journal.start(TrainingJournal.profile(header), history.sample());
    }

    @PostMapping("/futures")
    TrainingRound.View futures(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header) {
        return journal.start(TrainingJournal.profile(header), history.sampleFutures());
    }

    @PostMapping("/import")
    TrainingRound.View importCsv(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header,
                                 @RequestParam String symbol, @RequestParam MultipartFile file) throws IOException {
        return journal.start(TrainingJournal.profile(header), MarketData.readCsv(symbol, file.getInputStream()));
    }

    @GetMapping("/sessions/{id}")
    TrainingRound.View get(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header,
                           @PathVariable UUID id) {
        return journal.get(TrainingJournal.profile(header), id.toString());
    }

    @PostMapping("/sessions/{id}/{action}")
    TrainingRound.View mutate(@RequestHeader(value = TrainingJournal.HEADER, required = false) String header,
                              @PathVariable UUID id, @PathVariable String action, @RequestParam long version) {
        return journal.mutate(TrainingJournal.profile(header), id.toString(), action, version);
    }
}
