package com.pantak;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.UUID;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

class StrategyHistoryTest {
    @TempDir Path directory;

    @Test void listsOnlyCompleteRunsAndReadsStockFromTheRequestedRun() throws Exception {
        var api = new StrategyHistoryApi(directory.toString(), new ObjectMapper());
        String profile = UUID.randomUUID().toString(), id = "a".repeat(64);
        Files.writeString(directory.resolve("in-progress.tmp"), "partial");
        assertTrue(api.list(profile).isEmpty());
        try (var out = new ZipOutputStream(Files.newOutputStream(directory.resolve(id + ".zip")))) {
            out.putNextEntry(new ZipEntry("summary.json"));
            out.write("{\"closed\":1}".getBytes());
            out.closeEntry();
            out.putNextEntry(new ZipEntry("000333.json"));
            out.write("{\"trades\":[{\"side\":\"BUY\"},{\"side\":\"SELL\"}]}".getBytes());
            out.closeEntry();
        }
        assertEquals(id, api.list(profile).get(0).path("id").asText());
        assertEquals("SELL", api.stock(profile,id,"000333").path("trades").get(1).path("side").asText());
        assertThrows(ResponseStatusException.class, () -> api.stock(profile,id,"summary.json"));
        assertThrows(ResponseStatusException.class, () -> api.stock(profile,id,"601398"));
        assertThrows(ResponseStatusException.class, () -> api.list(null));
    }
}
