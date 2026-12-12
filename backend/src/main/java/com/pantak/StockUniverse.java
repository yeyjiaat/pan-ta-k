package com.pantak;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
class StockUniverse {
    final Map<String, String> names;

    StockUniverse(@Value("${pantak.stock-list:classpath:a-shares.csv}") Resource resource) throws IOException {
        var entries = new LinkedHashMap<String, String>();
        for (String line : resource.getContentAsString(StandardCharsets.UTF_8).lines().toList()) {
            String[] fields = line.split(",", 2);
            if (fields.length != 2 || !fields[0].matches("(?:6[08]|00|30)[0-9]{4}|920[0-9]{3}")
                || fields[1].isBlank() || entries.putIfAbsent(fields[0], fields[1].strip()) != null)
                throw new IOException("A 股名录格式有误");
        }
        if (entries.isEmpty()) throw new IOException("A 股名录为空");
        names = Collections.unmodifiableMap(entries);
    }
}
