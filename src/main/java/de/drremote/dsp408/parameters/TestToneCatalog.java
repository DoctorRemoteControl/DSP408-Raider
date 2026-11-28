package de.drremote.dsp408.parameters;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.Map;

/** Test-tone labels shared by command and snapshot decoders. */
public final class TestToneCatalog {
    public static final int SOURCE_MAX = 3;
    public static final int SINE_SELECTOR_MAX = 30;

    private final Map<Integer, String> sources = new HashMap<>();
    private final Map<Integer, String> frequencies = new HashMap<>();

    public TestToneCatalog(JsonNode root) {
        root.at("/parameters/test_tone_generator/write/source_index_mapping").properties().forEach(entry -> {
            if (entry.getValue().isTextual()) {
                String key = entry.getKey().trim();
                int index = key.regionMatches(true, 0, "0x", 0, 2)
                        ? Integer.parseInt(key.substring(2), 16) : Integer.parseInt(key);
                sources.put(index, entry.getValue().asText());
            }
        });
        root.at("/value_models/test_tone_sine_frequency/selector_mapping").properties().forEach(entry -> {
            if (entry.getValue().canConvertToInt()) {
                frequencies.put(entry.getValue().asInt(), entry.getKey());
            }
        });
    }

    public String source(int index) {
        return sources.getOrDefault(index, "source#" + index);
    }

    public String frequency(int index) {
        return frequencies.getOrDefault(index, "freq#" + index);
    }
}
