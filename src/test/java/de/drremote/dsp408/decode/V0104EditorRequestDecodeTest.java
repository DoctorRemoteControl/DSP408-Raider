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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class V0104EditorRequestDecodeTest {
    private final WriteDecodeService decoder;

    V0104EditorRequestDecodeTest() throws Exception {
        decoder = decoder("DspLib-408.json");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            00 09 02 15 00 | Delay display unit | unit    = ms | $.parameters.delay.write.unit_selector
            00 09 02 15 01 | Delay display unit | unit    = m  | $.parameters.delay.write.unit_selector
            00 09 02 15 02 | Delay display unit | unit    = ft | $.parameters.delay.write.unit_selector
            00 09 03 2A 01 03 | Copy channel InB -> InD | target = InD | $.parameters.copy_channel.write
            00 09 03 2A 04 0B | Copy channel Out1 -> Out8 | target = Out8 | $.parameters.copy_channel.write
            00 09 03 3B 01 09 | Link mask InB | linked = InA + InD | $.parameters.linking.write
            00 09 03 3B 04 82 | Link mask Out1 | linked = Out2 + Out8 | $.parameters.linking.write
            00 09 03 3B 0B 00 | Link mask Out8 | linked = none | $.parameters.linking.write
            00 09 03 3C 03 01 | Global PEQ bypass InD | state   = bypassed | $.parameters.peq_input.write.global_bypass
            00 09 03 3C 0B 00 | Global PEQ bypass Out8 | state   = enabled | $.parameters.peq_output.write.global_bypass
            00 09 03 49 03 01 | Global GEQ bypass InD | state   = bypassed | $.parameters.geq_input.write.bypass
            00 09 03 49 00 00 | Global GEQ bypass InA | state   = enabled | $.parameters.geq_input.write.bypass
            00 09 0A 3D 0B 4D 61 69 6E 00 00 00 00 | Channel name Out8 | name    = Main | $.parameters.channel_names.write
            """)
    void decodesEditorConfigurationRequests(String hex, String headline, String detail, String path) throws IOException {
        var result = decoder.decode(frame(hex, true));
        assertTrue(result.matched(), result::format);
        assertEquals(headline, result.headline());
        assertEquals(path, result.parameterPath());
        assertTrue(result.details().contains(detail), result::format);
        assertFalse("unknown".equals(result.status()), result::format);
    }

    @ParameterizedTest
    @CsvSource({
            "00 01 02 20 00, Recall preset, F00",
            "00 01 02 21 01, Store preset slot, U01",
            "00 01 02 21 13, Store preset slot, U19",
            "00 01 02 21 14, Store preset slot, U20",
            "00 01 02 29 00, Read preset directory name, U01",
            "00 01 02 29 13, Read preset directory name, U20"
    })
    void distinguishesRecallStoreAndNameDirectorySelectors(String hex, String headline, String slot) throws IOException {
        var result = decoder.decode(frame(hex, true));
        assertTrue(result.matched(), result::format);
        assertEquals(headline, result.headline());
        assertTrue(result.details().contains("slot     = " + slot), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "00 01 01 15", "00 01 02 15 03", "00 01 03 15 00", "00 01 03 15 00 00",
            "01 00 02 15 00", "00 01 02 21 00", "00 01 02 21 15", "00 01 02 29 14",
            "00 01 03 2A 03 04", "00 01 03 2A 05 05", "00 01 03 2A 05 0C",
            "00 01 03 3B 03 80", "00 01 03 3B 0C FF",
            "00 01 03 3C 0B 02", "00 01 03 3C 0C 01", "00 01 03 49 04 01", "00 01 03 49 01 02",
            "00 01 01 3D", "00 01 0A 3D 0C 41 00 00 00 00 00 00 00",
            "00 01 0B 3D 0B 41 00 00 00 00 00 00 00 00"
    })
    void malformedOrOutOfScopeRequestsStayUnknown(String hex) throws IOException {
        var result = decoder.decode(frame(hex, true));
        assertFalse(result.matched(), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00 01 01 39", "00 01 03 39 04 00", "00 01 03 39 03 1F", "00 01 02 39 03 00"})
    void malformedTestToneWritesRemainAvailableInTheCaptureReport(String hex) throws IOException {
        var result = decoder.decode(frame(hex, true));
        assertFalse(result.matched(), result::format);
    }

    @Test
    void decodesAllV0104SinePositionsAndRetainsTheSelectorForOtherSources() throws IOException {
        String[] labels = {"20Hz", "25Hz", "31.5Hz", "40Hz", "50Hz", "63Hz", "80Hz", "100Hz",
                "125Hz", "160Hz", "200Hz", "250Hz", "315Hz", "400Hz", "500Hz", "630Hz", "800Hz",
                "1KHz", "1.25KHz", "1.6KHz", "2KHz", "2.5KHz", "3.15KHz", "4KHz", "5KHz", "6.3KHz",
                "8KHz", "10KHz", "12.5KHz", "16KHz", "20KHz"};
        for (int position = 0; position < labels.length; position++) {
            var result = decoder.decode(frame("00 01 03 39 03 %02X".formatted(position), true));
            assertTrue(result.matched(), result::format);
            assertTrue(result.details().contains("freq_sel    = " + labels[position]), result::format);
        }
        var analog = decoder.decode(frame("00 01 03 39 00 1E", true));
        assertTrue(analog.details().contains("source      = ANALOG INPUT"), analog::format);
        assertTrue(analog.details().contains("freq_sel    = 20KHz"), analog::format);
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 6})
    void validatesCompactToneWritesAgainstTheirCatalogProfile(int outputs) throws Exception {
        var good = decoder.decode(frame("00 09 03 39 03 11", true), outputs);
        assertTrue(good.matched(), good::format);
        assertEquals("$.parameters.compact_classic_test_tone.write", good.parameterPath());
        assertTrue(good.details().contains("freq_sel    = 1KHz"), good::format);
        for (String encoded : new String[]{"00 09 03 39 04 11", "00 09 03 39 03 1F", "00 09 04 39 03 11 00"}) {
            var malformed = decoder.decode(frame(encoded, true), outputs);
            assertFalse(malformed.matched(), malformed::format);
        }
        assertFalse(decoder.decode(frame("00 09 03 39 03 11", false), outputs).matched());
        assertFalse(decoder("DspLib-408-fir.json").decode(frame("00 09 03 39 03 11", true), outputs).matched());
    }

    @Test void rejectsBadChecksumForV0104Request() throws IOException {
        var result = decoder.decode(frame("00 01 03 49 00 01", false));
        assertFalse(result.matched(), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00 01 02 15 01", "00 01 02 29 00", "00 01 03 3C 04 01", "00 01 03 49 01 01"})
    void v0104RequestDecodersRequireTheOrdinaryCatalog(String hex) throws Exception {
        var result = decoder("DspLib-408-fir.json").decode(frame(hex, true));
        assertFalse(result.matched(), result::format);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            00 09 03 2A 00 01 | Copy channel InA -> InB | target = InB | $.parameters.copy_channel.write
            00 09 03 2A 04 05 | Copy channel Out1 -> Out2 | target = Out2 | $.parameters.copy_channel.write
            00 09 03 3B 00 03 | Link mask InA | linked = InA + InB | $.parameters.linking.write
            00 09 03 3B 0B 00 | Link mask Out8 | linked = none | $.parameters.linking.write
            """)
    void decodesFirChannelCopyAndLinkRequests(String hex, String headline, String detail, String path) throws Exception {
        var result = decoder("DspLib-408-fir.json").decode(frame(hex, true));

        assertTrue(result.matched(), result::format);
        assertEquals(headline, result.headline());
        assertEquals(path, result.parameterPath());
        assertTrue(result.details().contains(detail), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00 09 02 3B 00", "00 09 04 3B 00 03 00", "01 09 03 3B 00 03",
            "00 09 03 3B 01 10", "00 09 03 3B 0C 00", "00 09 03 2A 03 04", "00 09 03 2A 04 04"})
    void rejectsMalformedFirChannelCopyAndLinkRequests(String hex) throws Exception {
        var result = decoder("DspLib-408-fir.json").decode(frame(hex, true));

        assertFalse(result.matched(), result::format);
    }

    private static WriteDecodeService decoder(String catalog) throws Exception {
        return new WriteDecodeService(DspLibLookup.load(Path.of(catalog)));
    }

    private static SniffedFrame frame(String hex, boolean validChecksum) throws IOException {
        byte[] payload = Hex.parse(hex);
        byte[] raw = DspFrameCodec.encode(payload);
        if (!validChecksum) {
            raw[raw.length - 1] ^= 1;
        }
        return new SniffedFrame("PC_TO_DSP", raw, payload, null, payload.length,
                DspFrameCodec.decode(raw).checksumValid());
    }
}
