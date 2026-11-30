package de.drremote.dsp408.decode;

import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MatrixWriteDecodeTest {
    private static final HexFormat HEX = HexFormat.ofDelimiter(" ");

    @ParameterizedTest
    @CsvSource({"00 01 03 3A 04 00, Out1, none", "00 01 03 3A 0B 0F, Out8, InA + InB + InC + InD"})
    void v0104RouteDecodesEmptyAndCombinedMasks(String payload, String output, String inputs) throws Exception {
        var result = v0104().decode(capture(payload, false));
        assertTrue(result.matched(), result::format);
        assertTrue(result.headline().contains(output), result::format);
        assertTrue(result.format().contains("inputs     = " + inputs), result::format);
    }

    @ParameterizedTest
    @CsvSource({"00 01 05 41 04 00 00 00, Out1 <- InA, -60.0 dB (raw 0)",
            "00 01 05 41 0B 03 18 01, Out8 <- InD, 0.0 dB (raw 280)"})
    void v0104MatrixGainDecodesBothRawLimits(String payload, String crosspoint, String gain) throws Exception {
        var result = v0104().decode(capture(payload, false));
        assertTrue(result.matched(), result::format);
        assertTrue(result.headline().contains(crosspoint), result::format);
        assertTrue(result.format().contains(gain), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "00 01 02 3A 04", "00 01 04 3A 04 01 00", "01 01 03 3A 04 01", "00 01 04 3A 04 01",
            "00 01 04 41 04 00 18", "00 01 06 41 04 00 18 01 00", "01 01 05 41 04 00 18 01",
            "00 01 06 41 04 00 18 01"
    })
    void v0104RejectsMalformedMatrixRequests(String payload) throws Exception {
        var decoder = v0104();
        var frame = capture(payload, false);
        var result = assertDoesNotThrow(() -> decoder.decode(frame));
        assertFalse(result.matched(), result::format);
        assertTrue(result.format().contains(frame.payloadHex()), result::format);
    }

    @ParameterizedTest
    @CsvSource({"00 01 03 3A 03 01, output=3", "00 01 03 3A 0C 01, output=12", "00 01 03 3A 04 10, mask=0x10",
            "00 01 05 41 03 00 18 01, output=3", "00 01 05 41 0C 00 18 01, output=12",
            "00 01 05 41 04 04 18 01, input=4", "00 01 05 41 04 00 19 01, raw=281"})
    void v0104RejectsMatrixFieldsOutsideTheEditorRange(String payload, String rawField) throws Exception {
        var frame = capture(payload, false);
        var result = v0104().decode(frame);
        assertFalse(result.matched(), result::format);
        assertTrue(result.format().contains(rawField), result::format);
        assertTrue(result.format().contains(frame.payloadHex()), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00 01 03 3A 04 01", "00 01 05 41 04 00 18 01"})
    void v0104RejectsMatrixRequestsWithInvalidChecksum(String payload) throws Exception {
        var frame = capture(payload, true);
        assertFalse(frame.checksumOk());
        var result = v0104().decode(frame);
        assertFalse(result.matched(), result::format);
        assertTrue(result.format().contains(frame.payloadHex()), result::format);
    }

    @Test
    void fir408MatchesValidMatrixGainsOnly() throws Exception {
        var lib = DspLibLookup.load(Path.of("DspLib-408-fir.json"));
        var decoder = new WriteDecodeService(lib);
        assertMatrixDecode(decoder);
        assertFalse(decoder.decode(capture("00 01 03 3A 04 11", false)).matched());
    }

    @Test
    void unknownProtocolDoesNotInventPositiveMatrixGains() throws Exception {
        var lib = DspLibLookup.load("{}".getBytes(StandardCharsets.UTF_8));
        assertMatrixDecode(new WriteDecodeService(lib));
    }

    private static void assertMatrixDecode(WriteDecodeService decoder) {
        var route = decoder.decode(capture("00 01 04 3A 04 01 00", false));
        assertTrue(route.matched(), route::format);
        var gain = decoder.decode(capture("00 01 05 41 04 00 18 01", false));
        assertTrue(gain.matched(), gain::format);
        assertTrue(gain.format().contains("0.0 dB (raw 280)"), gain::format);
        var invalid = decoder.decode(capture("00 01 05 41 04 00 19 01", false));
        assertFalse(invalid.matched(), invalid::format);
        assertTrue(invalid.format().contains("raw=281"), invalid::format);
    }

    private static WriteDecodeService v0104() throws Exception {
        return new WriteDecodeService(DspLibLookup.load(Path.of("DspLib-408.json")));
    }

    private static SniffedFrame capture(String hex, boolean corruptChecksum) {
        byte[] payload = HEX.parseHex(hex);
        byte[] frame = DspFrameCodec.encode(payload);
        if (corruptChecksum) {
            frame[frame.length - 1] ^= 1;
        }
        return new SniffedFrame("PC_TO_DSP", frame, payload, null, payload.length,
                DspFrameCodec.decode(frame).checksumValid());
    }
}
