package de.drremote.dsp408.decode;

import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompressorWriteDecodeTest {
    private static final String ORDINARY = "DspLib-408.json";
    private static final String FIR = "DspLib-408-fir.json";
    private static final String OUT1 = "00 01 0C 30 04 0F 00 E6 03 B7 0B 0C 00 DC 00";
    private static final String FIR_INC = "00 01 10 30 02 05 00 7A 00 6B 03 07 00 9B 00 D2 00 01 00";

    @Test void ordinaryCompressorDecodesTheFiveWords() throws IOException {
        var result = decode(ORDINARY, OUT1, true);

        assertTrue(result.matched(), result::format);
        assertEquals("Compressor Out1", result.headline());
        assertEquals("$.parameters.compressor.write", result.parameterPath());
        assertEquals("observed_plus_predicted_strong", result.status());
        assertTrue(result.details().contains("ratio_raw     = 15 -> LIMIT"), result::format);
        assertTrue(result.details().contains("attack_raw    = 998 -> 999 ms"), result::format);
        assertTrue(result.details().contains("release_raw   = 2999 -> 3000 ms"), result::format);
        assertTrue(result.details().contains("knee_raw      = 12 -> 12 dB"), result::format);
        assertTrue(result.details().contains("threshold_raw = 220 -> 20.0 dB"), result::format);
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 5, 6, 7, 8, 9, 10, 11})
    void ordinaryCompressorAcceptsEveryOutputSelector(int selector) throws IOException {
        byte[] payload = Hex.parse(OUT1);
        payload[4] = (byte) selector;
        var result = decode(ORDINARY, Hex.bytes(payload), true);

        assertTrue(result.matched(), result::format);
        assertEquals("Compressor Out" + (selector - 3), result.headline());
    }

    @Test void ordinaryRatioAndKneeKeepTheirHighBytes() throws IOException {
        var result = decode(ORDINARY, "00 01 0C 30 04 0F 01 E6 03 B7 0B 0C 01 DC 00", true);

        assertTrue(result.matched(), result::format);
        assertTrue(result.details().contains("ratio_raw     = 271 -> ratio#271"), result::format);
        assertTrue(result.details().contains("knee_raw      = 268 (outside editor range)"), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "00 01 01 30",
            "00 01 0B 30 04 0F 00 E6 03 B7 0B 0C 00 DC",
            "00 01 0D 30 04 0F 00 E6 03 B7 0B 0C 00 DC 00 00",
            "00 01 0B 30 04 0F 00 E6 03 B7 0B 0C 00 DC 00",
            "01 01 0C 30 04 0F 00 E6 03 B7 0B 0C 00 DC 00",
            "00 01 0C 30 03 0F 00 E6 03 B7 0B 0C 00 DC 00",
            "00 01 0C 30 0C 0F 00 E6 03 B7 0B 0C 00 DC 00",
            FIR_INC
    })
    void invalidOrdinaryCompressorReturnsUnknown(String payload) throws IOException {
        var result = decode(ORDINARY, payload, true);

        assertFalse(result.matched(), result::format);
    }

    @Test void ordinaryCompressorWithBadChecksumReturnsUnknown() throws IOException {
        var result = decode(ORDINARY, OUT1, false);

        assertFalse(result.matched(), result::format);
    }

    @Test void firInputCompressorStillDecodesTheCapturedLayout() throws IOException {
        var result = decode(FIR, FIR_INC, true);

        assertTrue(result.matched(), result::format);
        assertEquals("Input compressor InC", result.headline());
        assertEquals("$.parameters.input_compressor.write", result.parameterPath());
        assertTrue(result.details().contains("type_raw      = 0 -> Bypass"), result::format);
        assertTrue(result.details().contains("type_context  = 0x01"), result::format);
    }

    @Test void firInputCompressorKeepsTheRatioAndKneeHighBytes() throws IOException {
        var result = decode(FIR, "00 01 10 30 02 05 01 7A 00 6B 03 07 02 9B 00 D2 00 01 00", true);

        assertTrue(result.matched(), result::format);
        assertTrue(result.details().contains("ratio_raw     = 261 -> ratio#261"), result::format);
        assertTrue(result.details().stream().anyMatch(line -> line.startsWith("knee_raw      = 519 ")), result::format);
    }

    private static WriteDecodeResult decode(String catalog, String hex, boolean checksumValid) throws IOException {
        byte[] payload = Hex.parse(hex);
        byte[] raw = DspFrameCodec.encode(payload);
        if (!checksumValid) {
            raw[raw.length - 1] ^= 1;
        }
        var frame = new SniffedFrame("PC_TO_DSP", raw, payload, null, payload.length,
                DspFrameCodec.decode(raw).checksumValid());
        return new WriteDecodeService(DspLibLookup.load(Path.of(catalog))).decode(frame);
    }
}
