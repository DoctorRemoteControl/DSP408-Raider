package de.drremote.dsp408.decode;

import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class V0104FilterDecodeTest {
    private final WriteDecodeService decoder = new WriteDecodeService(DspLibLookup.load(Path.of("DspLib-408.json")));

    V0104FilterDecodeTest() throws IOException { }

    @Test void peqReportsAnEstimatedQAndPreservesTheRawSelector() throws IOException {
        var result = decoder.decode(frame("00 01 0A 33 00 07 78 00 64 00 5D 00 01"));

        assertTrue(result.matched(), result::format);
        assertEquals("$.parameters.peq_input.write", result.parameterPath());
        assertTrue(result.details().contains("freq      = 198.4 Hz (raw 100)"), result::format);
        assertTrue(result.details().contains("q         = 85.35 (raw 93, estimate)"), result::format);
        assertTrue(result.details().contains("bypass    = on (raw 1)"), result::format);
    }

    @Test void reportsOutputBandNineAndItsQSelector() throws IOException {
        var result = decoder.decode(frame("00 09 0A 33 0B 08 78 00 AA 00 15 00 00"));

        assertTrue(result.matched(), result::format);
        assertEquals("PEQ Out8 / band 9", result.headline());
        assertTrue(result.details().contains("freq      = 1.00 kHz (raw 170)"), result::format);
        assertTrue(result.details().contains("q         = 1.32 (raw 21, estimate)"), result::format);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            00 01 05 32 0B 64 00 00 | high_pass | 198.4 Hz (raw 100) | bypass   = on
            00 01 05 31 00 AA 00 14 | low_pass  | 1.00 kHz (raw 170) | slope    = LR -48
            """)
    void crossoverUsesTheEditorScaleAndSpecificWriteEvidence(
            String payload, String direction, String frequency, String mode) throws IOException {
        var result = decoder.decode(frame(payload));

        assertTrue(result.matched(), result::format);
        assertEquals("$.parameters.crossover.write." + direction, result.parameterPath());
        assertEquals("observed_plus_inferred_strong", result.status());
        assertTrue(result.details().contains("freq      = " + frequency), result::format);
        assertTrue(result.details().contains(mode), result::format);
    }

    @ParameterizedTest
    @CsvSource({"50,13,26.6 Hz (raw 13)", "49,300,20.16 kHz (raw 300)"})
    void decodesEveryOut8SlopeAndBypass(int command, int frequencyRaw, String frequency) throws IOException {
        List<String> slopes = List.of("BW -6", "BS -6", "BW -12", "BS -12", "LR -12", "BW -18", "BS -18",
                "BW -24", "BS -24", "LR -24", "BW -30", "BS -30", "BW -36", "BS -36", "LR -36", "BW -42",
                "BS -42", "BW -48", "BS -48", "LR -48");
        String payload = "00 01 05 %02X 0B %02X %02X ".formatted(command, frequencyRaw & 0xFF, frequencyRaw >>> 8);
        for (int index = 0; index < slopes.size(); index++) {
            var result = decoder.decode(frame(payload + "%02X".formatted(index + 1)));
            assertTrue(result.matched(), result::format);
            assertTrue(result.details().contains("channel   = Out8"), result::format);
            assertTrue(result.details().contains("freq      = " + frequency), result::format);
            assertTrue(result.details().contains("slope    = " + slopes.get(index)), result::format);
        }

        var bypass = decoder.decode(frame(payload + "00"));
        assertTrue(bypass.matched(), bypass::format);
        assertTrue(bypass.details().contains("freq      = " + frequency), bypass::format);
        assertTrue(bypass.details().contains("bypass   = on"), bypass::format);
        assertFalse(bypass.details().stream().anyMatch(detail -> detail.startsWith("slope")), bypass::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "00 01 06 32 0B AA 00 01 10",
            "00 01 04 31 0B AA 00",
            "00 01 05 31 0C AA 00 01",
            "00 01 05 32 0B 2D 01 01",
            "00 01 05 32 0B AA 00 15",
            "00 01 09 33 00 07 78 00 64 00 5D 00",
            "00 01 0B 33 00 07 78 00 64 00 5D 00 00 00",
            "00 01 0A 33 0C 07 78 00 64 00 5D 00 00",
            "00 01 0A 33 00 08 78 00 64 00 5D 00 00",
            "00 01 0A 33 0B 09 78 00 64 00 5D 00 00",
            "00 01 0A 33 00 07 F1 00 64 00 5D 00 00",
            "00 01 0A 33 00 07 78 00 2D 01 5D 00 00",
            "00 01 0A 33 00 07 78 00 64 00 65 00 00",
            "00 01 0A 33 00 07 78 00 64 00 5D 09 00",
            "00 01 0A 33 00 07 78 00 64 00 5D 00 02"
    })
    void malformedAndOutOfRangeFiltersStayUnknown(String payload) throws IOException {
        var result = decoder.decode(frame(payload));
        assertFalse(result.matched(), result::format);
    }

    private static SniffedFrame frame(String hex) throws IOException {
        byte[] payload = Hex.parse(hex);
        byte[] encoded = DspFrameCodec.encode(payload);
        return new SniffedFrame("PC_TO_DSP", encoded, payload, null, payload.length, true);
    }
}
