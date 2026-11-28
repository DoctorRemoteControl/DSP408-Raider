package de.drremote.dsp408.validate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ParameterProfiles;
import de.drremote.dsp408.parameters.ParameterValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Fir408MuteLibraryTest {
    @Test
    void raiderReadsEveryRecordedMuteToggle() throws IOException {
        var profile = ParameterProfiles.forVersion("FIR408 V0113P").orElseThrow();
        var muteDefinitions = profile.definitions().stream()
                .filter(definition -> definition.kind() == ParameterKind.MUTE)
                .toList();
        var blocks = capturedBlocks();
        assertEquals(12, muteDefinitions.size());
        assertEquals(13, blocks.size());
        for (var entry : blocks.entrySet()) {
            BlockData data = BlockData.of(Map.of(0x1C, entry.getValue()));
            for (var definition : muteDefinitions) {
                var reading = definition.read(data);
                String message = entry.getKey() + " capture, " + definition.channel();
                assertEquals(ParameterValue.Status.CONFIRMED, reading.status(), message);
                assertEquals(entry.getKey().equals(definition.channel()) ? 1.0 : 0.0, reading.value(), message);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void catalogResolvesEverySyntheticMuteToggle(String library) throws IOException {
        JsonNode read = new ObjectMapper().readTree(Path.of(library).toFile()).at("/parameters/mute/read");
        Map<String, byte[]> blocks = capturedBlocks();
        byte[] baseline = blocks.remove("baseline");
        assertEquals(12, blocks.size());
        for (var entry : blocks.entrySet()) {
            String channel = entry.getKey();
            JsonNode group = read.path(channel.startsWith("In") ? "inputs" : "outputs");
            assertEquals("1C", group.path("block_hex").asText());
            int dataOffset = group.path("offset_dec").asInt() - 5;
            int bit = Integer.decode(group.path("bit_mapping").path(channel).asText());
            assertEquals(0, baseline[dataOffset] & bit, channel);
            assertEquals(bit, entry.getValue()[dataOffset] & bit, channel);
        }
        assertTrue(read.path("all_channels_verified").asBoolean());
    }

    private static Map<String, byte[]> capturedBlocks() throws IOException {
        var blocks = new LinkedHashMap<String, byte[]>();
        try (var input = Fir408MuteLibraryTest.class.getResourceAsStream("/fixtures/fir408-mute-blocks.hex")) {
            assertNotNull(input);
            var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.US_ASCII));
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("#")) {
                    String[] fields = line.split(" ", 2);
                    byte[] block = HexFormat.of().parseHex(fields[1]);
                    assertEquals(50, block.length);
                    blocks.put(fields[0], block);
                }
            }
        }
        return blocks;
    }
}
