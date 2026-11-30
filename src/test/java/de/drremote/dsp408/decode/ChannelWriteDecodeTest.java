package de.drremote.dsp408.decode;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class ChannelWriteDecodeTest {
    private WriteDecodeResult decode(byte[] payload) throws Exception {
        var lib=DspLibLookup.load(Path.of("DspLib-408-fir.json"));
        return new WriteDecodeService(lib).decode(new SniffedFrame("PC_TO_DSP",DspFrameCodec.encode(payload),payload,null,payload.length,true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408.json", "DspLib-408-fir.json"})
    void distinguishesIndividualDeviceRequestsFromOtherHeaders(String library) throws Exception {
        var decoder = new WriteDecodeService(DspLibLookup.load(Path.of(library)));
        for (int[] pair : new int[][]{{0,1},{0,2},{0,254},{0,0},{0,255},{1,0},{2,254}}) {
            byte[] payload = {(byte) pair[0], (byte) pair[1], 3, 0x35, 0, 1};
            var frame = new SniffedFrame("PC_TO_DSP", DspFrameCodec.encode(payload), payload, null, payload.length, true);
            assertEquals(pair[0] == 0 && pair[1] >= 1 && pair[1] <= 254, decoder.decode(frame).matched(),
                    frame::payloadHex);
        }
    }

    @Test void sharedBuilderAndPassiveDecoderAgreeOnKnownValues() throws Exception {
        var gain=decode(ParameterKind.GAIN.writePayload(4,-6));
        var delay=decode(ParameterKind.DELAY.writePayload(11,20));
        var mute=decode(ParameterKind.MUTE.writePayload(3,1));
        assertTrue(gain.matched());assertTrue(gain.format().contains("-6.0 dB (raw 220)"));
        assertTrue(delay.matched());assertTrue(delay.format().contains("ms      = 20.0"));
        assertTrue(mute.matched());assertTrue(mute.format().contains("state   = mute"));
    }

    @ParameterizedTest @CsvSource({"GAIN,401","DELAY,65535","MUTE,2"})
    void outOfRangeRawIsUnknownInsteadOfAFalseValue(ParameterKind kind,int raw) throws Exception {
        byte[] payload=kind.writePayload(0,0);
        payload[5]=(byte)raw;if(payload.length==7)payload[6]=(byte)(raw>>>8);
        var result=decode(payload);
        assertFalse(result.matched(),result.format());
        assertTrue(result.format().contains("raw="+raw),result.format());
        assertTrue(result.format().contains("invalid"),result.format());
    }

    @Test void invalidChannelAndExtraBytesAreNotMatchedAsScalarWrites() throws Exception {
        byte[] payload=ParameterKind.GAIN.writePayload(0,0);payload[4]=12;
        assertFalse(decode(payload).matched());
        payload=java.util.Arrays.copyOf(ParameterKind.MUTE.writePayload(0,1),7);payload[2]=4;
        assertFalse(decode(payload).matched());
    }

    @ParameterizedTest
    @CsvSource({"01 01 04 34 00 18 01,false", "00 01 03 34 00 18,false", "00 01 04 34 0B 90 01,true"})
    void v0104GainRequiresACompleteValidRequest(String hex, boolean corruptChecksum) throws Exception {
        byte[] payload = HexFormat.ofDelimiter(" ").parseHex(hex);
        byte[] wire = DspFrameCodec.encode(payload);
        if (corruptChecksum) {
            wire[wire.length - 1] ^= 1;
        }
        var frame = new SniffedFrame("PC_TO_DSP", wire, payload, null, payload.length,
                DspFrameCodec.decode(wire).checksumValid());
        var lib = DspLibLookup.load(Path.of("DspLib-408.json"));
        var result = new WriteDecodeService(lib).decode(frame);
        assertFalse(result.matched(), result::format);
        assertTrue(result.format().contains(frame.payloadHex()), result::format);
    }

    @Test void v0104GainDecodesAValidOutputAtTheUpperEndpoint() throws Exception {
        byte[] payload = {0, 1, 4, 0x34, 11, (byte) 0x90, 1};
        var frame = new SniffedFrame("PC_TO_DSP", DspFrameCodec.encode(payload), payload, null, payload.length, true);
        var lib = DspLibLookup.load(Path.of("DspLib-408.json"));
        var result = new WriteDecodeService(lib).decode(frame);
        assertTrue(result.matched(), result::format);
        assertTrue(result.format().contains("Out8"), result::format);
        assertTrue(result.format().contains("12.0 dB (raw 400)"), result::format);
    }

    @ParameterizedTest
    @CsvSource({
            "01 01 03 35 0B 01,false", "00 01 03 35 0B 01,true",
            "00 01 03 36 00 02,false", "00 01 03 36 0C 01,false",
            "00 01 02 36 00,false", "00 01 04 36 00 01 00,false", "00 01 03 36 0B 01,true"
    })
    void v0104MuteAndPhaseRequireValidRequests(String hex, boolean corruptChecksum) throws Exception {
        byte[] payload = HexFormat.ofDelimiter(" ").parseHex(hex);
        byte[] wire = DspFrameCodec.encode(payload);
        if (corruptChecksum) {
            wire[wire.length - 1] ^= 1;
        }
        var frame = new SniffedFrame("PC_TO_DSP", wire, payload, null, payload.length,
                DspFrameCodec.decode(wire).checksumValid());
        var lib = DspLibLookup.load(Path.of("DspLib-408.json"));
        var result = new WriteDecodeService(lib).decode(frame);
        assertFalse(result.matched(), result::format);
        assertTrue(result.format().contains(frame.payloadHex()), result::format);
    }

    @ParameterizedTest
    @CsvSource({
            "00 01 03 35 04 00,Out1,unmute", "00 01 03 35 0B 01,Out8,mute",
            "00 01 03 36 00 00,InA,0", "00 01 03 36 0B 01,Out8,180"
    })
    void v0104MuteAndPhaseDecodeCanonicalStates(String hex, String channel, String state) throws Exception {
        byte[] payload = HexFormat.ofDelimiter(" ").parseHex(hex);
        var frame = new SniffedFrame("PC_TO_DSP", DspFrameCodec.encode(payload), payload, null, payload.length, true);
        var lib = DspLibLookup.load(Path.of("DspLib-408.json"));
        var result = new WriteDecodeService(lib).decode(frame);
        assertTrue(result.matched(), result::format);
        assertTrue(result.headline().endsWith(channel), result::format);
        assertTrue(result.format().lines().anyMatch(line -> line.trim().equals("state   = " + state)), result::format);
    }

    @Test void v0104DelayRequestWithInvalidChecksumRemainsUnknown() throws Exception {
        byte[] payload = {0, 1, 4, 0x38, 11, 96, 0};
        byte[] wire = DspFrameCodec.encode(payload);
        wire[wire.length - 1] ^= 1;
        var frame = new SniffedFrame("PC_TO_DSP", wire, payload, null, payload.length,
                DspFrameCodec.decode(wire).checksumValid());
        var decoder = new WriteDecodeService(DspLibLookup.load(Path.of("DspLib-408.json")));
        assertFalse(decoder.decode(frame).matched());
    }

    @Test void matrixConversionSharesStrictGainCodecAndInvalidCaptureStaysUnknown() throws Exception {
        var lib=DspLibLookup.load(Path.of("DspLib-408-fir.json"));
        assertEquals(-6,lib.gainDb(220));assertEquals(-6,lib.matrixCrosspointGainDb(220));
        assertEquals(12, lib.gainDb(400));
        assertThrows(IllegalArgumentException.class, () -> lib.matrixCrosspointGainDb(281));
        assertThrows(IllegalArgumentException.class,()->lib.gainDb(401));
        assertFalse(decode(new byte[]{0,1,5,0x41,4,0,(byte)255,(byte)255}).matched());
    }

    @Test void firCrossoverIdentifiesTheStoredQAndTheHistoricalShortForm() throws Exception {
        var complete = decode(new byte[]{0, 1, 6, 0x32, 11, (byte) 170, 0, 10, 16});
        assertTrue(complete.matched(), complete::format);
        assertEquals("$.parameters.crossover.write.high_pass", complete.parameterPath());
        assertEquals("observed_fir408_out1_out8_iir_gui_capture", complete.status());
        assertTrue(complete.format().contains("0.99 (raw 16, estimate)"), complete::format);
        var shortForm = decode(new byte[]{0, 1, 5, 0x32, 11, (byte) 170, 0, 10});
        assertTrue(shortForm.matched(), shortForm::format);
        assertEquals("$.parameters.crossover.write.high_pass.legacy_short_form_warning", shortForm.parameterPath());
        assertTrue(shortForm.format().contains("missing Q context"), shortForm::format);
        assertTrue(shortForm.format().contains("can change stored Q"), shortForm::format);
    }

    @Test void firLowPassBypassStillCarriesItsFrequencyAndQ() throws Exception {
        var result = decode(new byte[]{0, 1, 6, 0x31, 4, 44, 1, 0, 10});

        assertTrue(result.matched(), result::format);
        assertEquals("$.parameters.crossover.write.low_pass", result.parameterPath());
        assertTrue(result.details().contains("freq      = 20.16 kHz (raw 300)"), result::format);
        assertTrue(result.details().contains("bypass   = on"), result::format);
        assertTrue(result.details().contains("q         = 0.70 (raw 10, estimate)"), result::format);
        assertFalse(result.details().stream().anyMatch(detail -> detail.startsWith("slope")), result::format);
    }

    @Test void firCrossoverDoesNotAssignOutputEvidenceToInputWrites() throws Exception {
        var result = decode(new byte[]{0, 1, 6, 0x31, 0, (byte) 170, 0, 20, 10});

        assertFalse(result.matched(), result::format);
        assertTrue(result.headline().contains("FIR408 crossover support is verified for outputs"), result::format);
    }

    @Test void firCrossoverDoesNotMatchInvalidOutputFields() throws Exception {
        for (byte[] payload : new byte[][]{
                {0, 1, 6, 0x32, 12, 0, 0, 0, 10},
                {0, 1, 6, 0x32, 11, 45, 1, 0, 10},
                {0, 1, 6, 0x31, 11, 44, 1, 21, 10},
                {0, 1, 6, 0x31, 11, 44, 1, 0, 101}}) {
            var result = decode(payload);
            assertFalse(result.matched(), result::format);
        }
    }

    @Test void firCrossoverDoesNotMatchAnInvalidChecksum() throws Exception {
        byte[] payload = {0, 1, 6, 0x31, 11, 44, 1, 0, 10};
        byte[] wire = DspFrameCodec.encode(payload);
        wire[wire.length - 1] ^= 1;
        var frame = new SniffedFrame("PC_TO_DSP", wire, payload, null, payload.length,
                DspFrameCodec.decode(wire).checksumValid());
        var decoder = new WriteDecodeService(DspLibLookup.load(Path.of("DspLib-408-fir.json")));

        assertFalse(decoder.decode(frame).matched());
    }

    @Test void firPeqAndCrossoverUseTheFrequencyModelAndEstimateQ() throws Exception {
        var peq = decode(new byte[]{0, 1, 10, 0x33, 4, 0, 120, 0, 91, 0, 21, 0, 0});
        assertTrue(peq.format().contains("161.2 Hz (raw 91)"), peq::format);
        assertTrue(peq.format().contains("1.32 (raw 21, estimate)"), peq::format);
        var crossover = decode(new byte[]{0, 1, 6, 0x32, 11, 95, 0, 10, 10});
        assertTrue(crossover.format().contains("176.8 Hz (raw 95)"), crossover::format);
        assertTrue(crossover.format().contains("0.70 (raw 10, estimate)"), crossover::format);
        var unknownQ = decode(new byte[]{0, 1, 10, 0x33, 4, 0, 120, 0, 91, 0, (byte) 0xFF, 0, 0});
        assertTrue(unknownQ.format().contains("unknown (raw 255)"), unknownQ::format);
    }

    @Test void olderFirCatalogStillDecodesPeqWithTheHistoricalScale() throws Exception {
        var mapper = new ObjectMapper();
        var catalog = mapper.readTree(Path.of("DspLib-408-fir.json").toFile());
        ((ObjectNode) catalog.at("/value_models/peq_frequency")).remove("editor_v112_formula");
        ((ObjectNode) catalog.at("/value_models/peq_q")).remove("display_estimate");
        var decoder = new WriteDecodeService(DspLibLookup.load(mapper.writeValueAsBytes(catalog)));
        byte[] payload = {0, 1, 10, 0x33, 4, 0, 120, 0, 91, 0, 21, 0, 0};
        var result = decoder.decode(new SniffedFrame("PC_TO_DSP", DspFrameCodec.encode(payload),
                payload, null, payload.length, true));
        assertTrue(result.format().contains("161.3 Hz (raw 91)"), result::format);
        assertTrue(result.format().contains("1.34 (raw 21)"), result::format);
    }

    @ParameterizedTest
    @CsvSource({"0,active", "1,bypass"})
    void firInputBypassReportsTheSelectedInputAndState(int raw, String state) throws Exception {
        var result = decode(new byte[]{0, 1, 3, 0x4F, 1, (byte) raw});
        assertTrue(result.matched(), result::format);
        assertEquals("$.parameters.external_fir_upload.input_state.write", result.parameterPath());
        assertTrue(result.format().contains("InB"), result::format);
        assertTrue(result.format().contains(state + " (raw " + raw + ")"), result::format);
    }

    @ParameterizedTest
    @ValueSource(strings = {"00 01 02 4F 01", "00 01 03 4F 01 00 00", "00 01 04 4F 01 00",
            "00 01 03 4F 04 00", "00 01 03 4F 01 02"})
    void malformedOrUnknownFirInputBypassStaysUnknown(String payload) throws Exception {
        var result = decode(HexFormat.ofDelimiter(" ").parseHex(payload));
        assertFalse(result.matched(), result::format);
    }

    @Test void firInputBypassWithInvalidChecksumStaysUnknown() throws Exception {
        byte[] payload = {0, 1, 3, 0x4F, 1, 0};
        byte[] raw = DspFrameCodec.encode(payload);
        raw[raw.length - 1] ^= 1;
        var frame = new SniffedFrame("PC_TO_DSP", raw, payload, null, payload.length,
                DspFrameCodec.decode(raw).checksumValid());
        var result = new WriteDecodeService(DspLibLookup.load(Path.of("DspLib-408-fir.json"))).decode(frame);
        assertFalse(result.matched(), result::format);
    }

    @Test void classicCatalogDoesNotIdentifyFirInputBypass() throws Exception {
        byte[] payload = {0, 1, 3, 0x4F, 1, 0};
        var frame = new SniffedFrame("PC_TO_DSP", DspFrameCodec.encode(payload), payload, null, payload.length, true);
        var result = new WriteDecodeService(DspLibLookup.load(Path.of("DspLib-408.json"))).decode(frame);
        assertFalse(result.matched(), result::format);
    }
}
