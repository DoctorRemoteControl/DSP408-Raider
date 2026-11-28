package de.drremote.dsp408.decode;

import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class LimiterWriteDecodeTest {
    private static final String ORDINARY = "DspLib-408.json";
    private static final String FIR = "DspLib-408-fir.json";
    private static final String OUT8 = "00 01 0A 3F 0B 80 01 09 00 00 00 CF 00";
    private static final String FIR_OUT8 = "00 01 0C 3F 0B 0F 00 80 01 09 00 0C 00 CF 00";

    @Test void ordinaryCaptureDecodesTheFourLimiterWords() throws IOException {
        var result = decode(ORDINARY, OUT8, true);
        assertTrue(result.matched(), result::format);
        assertEquals("Limiter Out8", result.headline());
        assertEquals("$.parameters.limiter.write", result.parameterPath());
        assertTrue(result.format().contains("384 -> 385 ms"), result::format);
        assertTrue(result.format().contains("9 -> 10 ms"), result::format);
        assertTrue(result.format().contains("0 -> 0 dB"), result::format);
        assertTrue(result.format().contains("207 -> 13.5 dB"), result::format);
        assertFalse(result.format().contains("ratio_raw"), result::format);
        assertFalse(result.format().contains("pad_warning"), result::format);
    }

    @Test void ordinaryKneeUsesTheFullUnsignedWord() throws IOException {
        var result = decode(ORDINARY, "00 01 0A 3F 0B 80 01 09 00 FF FF CF 00", true);
        assertTrue(result.matched(), result::format);
        assertTrue(result.details().contains("knee_raw      = 65535 (outside editor range)"), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "00 01 09 3F 0B 80 01 09 00 00 00 CF",
            "00 01 0B 3F 0B 80 01 09 00 00 00 CF 00",
            "00 01 0A 3F 03 80 01 09 00 00 00 CF 00",
            "00 01 0A 3F 0C 80 01 09 00 00 00 CF 00",
            FIR_OUT8
    })
    void invalidOrdinaryLimiterReturnsAnUnknownResult(String payload) throws IOException {
        var result = decode(ORDINARY, payload, true);
        assertFalse(result.matched(), result::format);
    }

    @Test void ordinaryLimiterWithInvalidChecksumReturnsAnUnknownResult() throws IOException {
        var result = decode(ORDINARY, OUT8, false);
        assertFalse(result.matched(), result::format);
    }

    @Test void firLimiterKeepsItsRatioAndItsOwnWordOffsets() throws IOException {
        var result = decode(FIR, FIR_OUT8, true);
        assertTrue(result.matched(), result::format);
        assertTrue(result.format().contains("15 -> Limit"), result::format);
        assertTrue(result.format().contains("384 -> 385 ms"), result::format);
        assertTrue(result.format().contains("9 -> 10 ms"), result::format);
        assertTrue(result.format().contains("12 -> 12 dB"), result::format);
        assertTrue(result.format().contains("207 -> 13.5 dB"), result::format);
    }

    @Test void firLimiterReportsCompleteRatioAndKneeWordsOutsideTheEditorRange() throws IOException {
        var result = decode(FIR, "00 01 0C 3F 0B 0F 01 80 01 09 00 0C 02 CF 00", true);

        assertTrue(result.matched(), result::format);
        assertTrue(result.details().contains("ratio_raw     = 271 -> ratio#271"), result::format);
        assertTrue(result.details().contains("knee_raw      = 524 (outside editor range)"), result::format);
        assertFalse(result.format().contains("pad_warning"), result::format);
    }

    @Test void ordinaryWireShapeIsUnknownWithTheFirCatalog() throws IOException {
        var result = decode(FIR, OUT8, true);
        assertFalse(result.matched(), result::format);
    }

    private static WriteDecodeResult decode(String catalog, String hex, boolean checksumValid) throws IOException {
        byte[] payload = Hex.parse(hex);
        byte[] raw = DspFrameCodec.encode(payload);
        if (!checksumValid) raw[raw.length - 1] ^= 1;
        var frame = new SniffedFrame("PC_TO_DSP", raw, payload, null, payload.length,
                DspFrameCodec.decode(raw).checksumValid());
        return new WriteDecodeService(DspLibLookup.load(Path.of(catalog))).decode(frame);
    }
}
