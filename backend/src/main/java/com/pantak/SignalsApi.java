package com.pantak;

import java.time.LocalDateTime;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
class SignalsApi {
    private final TailScanner scanner;
    SignalsApi(TailScanner scanner) { this.scanner = scanner; }

    @GetMapping("/health")
    Map<String, String> health() { return Map.of("service", "pantak"); }

    @GetMapping("/signals")
    TailScanner.Result signals(@RequestHeader(value = TrainingJournal.HEADER, required = false) String profile,
                               @RequestParam(required=false) String minute) {
        return scanner.read(TrainingJournal.profile(profile), minute, LocalDateTime.now(TailScanner.SHANGHAI));
    }
}
