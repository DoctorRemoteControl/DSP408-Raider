package de.drremote.dsp408.capture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaptureMeterReportTest {
    @Test
    void compactCrossoverUsesTheIdentityAtTheRequestAddress() throws Exception {
        identity(1, "DSP204 V0104");
        identity(2, "DSP206 V0104P");
        add("PC_TO_DSP", Hex.parse("00 01 05 32 02 AA 00 14"));
        add("PC_TO_DSP", Hex.parse("00 02 05 31 07 2C 01 00"));
        add("PC_TO_DSP", Hex.parse("00 01 05 32 07 AA 00 14"));
        add("PC_TO_DSP", Hex.parse("00 02 06 32 07 AA 00 14 0A"));
        add("PC_TO_DSP", Hex.parse("00 01 01 10"));
        add("PC_TO_DSP", Hex.parse("00 01 05 32 02 AA 00 14"));

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));

        assertTrue(report.contains("HighPass Out1"), report);
        assertTrue(report.contains("LowPass Out6"), report);
        assertTrue(report.contains("HighPass InC"), report);
        assertTrue(report.contains("LR -48"), report);
        assertTrue(report.contains("20.16 kHz"), report);
        assertEquals(2, report.lines().filter(row -> row.startsWith("[UNKNOWN] 0x32")).count(), report);
    }

    @Test
    void compactScalarCaptureUsesDenseSelectorsAndRejectsTheFirstMissingChannel() throws Exception {
        identity(1, "DSP204 V0104");
        identity(2, "DSP206 V0104P");
        add("PC_TO_DSP", Hex.parse("00 01 04 34 02 DC 00"));
        add("PC_TO_DSP", Hex.parse("00 01 03 35 05 01"));
        add("PC_TO_DSP", Hex.parse("00 02 04 38 07 60 00"));
        add("PC_TO_DSP", Hex.parse("00 01 03 35 06 01"));
        add("PC_TO_DSP", Hex.parse("00 02 04 34 08 DC 00"));

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));

        assertTrue(report.contains("[MATCH] 0x34  Gain Out1"), report);
        assertTrue(report.contains("[MATCH] 0x35  Mute Out4"), report);
        assertTrue(report.contains("[MATCH] 0x38  Delay Out6"), report);
        assertTrue(report.contains("[UNKNOWN] 0x35"), report);
        assertTrue(report.contains("[UNKNOWN] 0x34"), report);
    }

    @Test
    void compactPeqCaptureDistinguishesBandAndGlobalBypassAndRejectsWrongBandOrChannel() throws Exception {
        identity(1, "DSP204 V0104");
        identity(2, "DSP206 V0104P");
        add("PC_TO_DSP", Hex.parse("00 01 0A 33 02 05 84 00 AA 00 0A 03 01"));
        add("PC_TO_DSP", Hex.parse("00 02 03 3C 07 01"));
        add("PC_TO_DSP", Hex.parse("00 01 0A 33 01 08 84 00 AA 00 0A 03 01"));
        add("PC_TO_DSP", Hex.parse("00 01 0A 33 06 05 84 00 AA 00 0A 03 01"));
        add("PC_TO_DSP", Hex.parse("00 02 03 3C 08 01"));

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));

        assertTrue(report.contains("[MATCH] 0x33  PEQ Out1 / band 6"), report);
        assertTrue(report.contains("freq      = 1.00 kHz (raw 170)"), report);
        assertTrue(report.contains("type_raw  = 3 -> LP -6dB"), report);
        assertTrue(report.contains("[MATCH] 0x3C  Global PEQ bypass Out6"), report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x33")).count(), report);
        assertEquals(1, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x3C")).count(), report);
    }

    @Test
    void compactMatrixCaptureValidatesPhysicalInputsOutputsAndFullRequests() throws Exception {
        identity(1, "DSP204 V0104P");
        identity(2, "DSP206 V0104");
        identity(3, "DSP408 V0104");
        add("PC_TO_DSP", Hex.parse("00 01 03 3A 02 03"));
        add("PC_TO_DSP", Hex.parse("00 01 03 3A 05 00"));
        add("PC_TO_DSP", Hex.parse("00 02 05 41 07 01 DA 00"));
        add("PC_TO_DSP", Hex.parse("00 01 05 41 06 01 18 01"));
        add("PC_TO_DSP", Hex.parse("00 01 05 41 02 02 18 01"));
        add("PC_TO_DSP", Hex.parse("00 02 05 41 07 00 19 01"));
        add("PC_TO_DSP", Hex.parse("00 02 03 3A 07 04"));
        add("PC_TO_DSP", Hex.parse("00 02 04 3A 07 03 00"));
        add("PC_TO_DSP", Hex.parse("00 03 03 3A 04 08"));

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));

        assertTrue(report.contains("[MATCH] 0x3A  Matrix routing Out1"), report);
        assertTrue(report.contains("[MATCH] 0x3A  Matrix routing Out4"), report);
        assertTrue(report.contains("[MATCH] 0x41  Matrix gain Out6 <- InB"), report);
        assertTrue(report.contains("-6.2 dB (raw 218)"), report);
        assertTrue(report.contains("inputs     = InD"), report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x3A")).count(), report);
        assertEquals(3, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x41")).count(), report);
    }

    @Test
    void compactDynamicsCaptureDistinguishesInputGateAndOutputDynamics() throws Exception {
        identity(1, "DSP204 V0104");
        identity(2, "DSP206 V0104P");
        add("PC_TO_DSP", Hex.parse("00 01 0A 3E 01 04 00 63 00 09 00 3C 00"));
        add("PC_TO_DSP", Hex.parse("00 02 0C 30 02 05 00 04 00 63 00 02 00 A0 00"));
        add("PC_TO_DSP", Hex.parse("00 02 0A 3F 07 04 00 63 00 02 00 DC 00"));
        add("PC_TO_DSP", Hex.parse("00 01 0C 30 00 05 00 04 00 63 00 02 00 A0 00"));
        add("PC_TO_DSP", Hex.parse("00 01 10 30 01 05 00 04 00 63 00 02 00 A0 00 AA 00 00 00"));
        add("PC_TO_DSP", Hex.parse("00 01 0A 3F 06 04 00 63 00 02 00 DC 00"));
        add("PC_TO_DSP", Hex.parse("00 02 0A 3E 02 04 00 63 00 09 00 3C 00"));
        add("PC_TO_DSP", Hex.parse("00 02 0A 3F 03 04 00 63 00 0D 00 DC 00"));

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));

        assertTrue(report.contains("[MATCH] 0x3E  Gate InB"), report);
        assertTrue(report.contains("[MATCH] 0x30  Compressor Out1"), report);
        assertTrue(report.contains("[MATCH] 0x3F  Limiter Out6"), report);
        assertTrue(report.contains("bypass        = on"), report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x30")).count(), report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x3F")).count(), report);
        assertEquals(1, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x3E")).count(), report);
    }

    private final ObjectNode capture = new ObjectMapper().createObjectNode().put("ok", true).put("type", "capture");

    CaptureMeterReportTest() {
        capture.putArray("frames");
    }

    @ParameterizedTest
    @CsvSource({"DSP204 V0104, 2, 4", "DSP206 V0104, 2, 6", "DSP408 V0104, 4, 8",
            "DSP204 V0104P, 2, 4", "DSP206 V0104P, 2, 6", "DSP408 V0104P, 4, 8"})
    void decodesOnlyPhysicalChannelsWithTheClassicNativeScale(String firmware, int inputs, int outputs) throws IOException {
        identity(1, firmware);
        meter(1, 1, 2, "00 80 00 35 3F 3B C0 7F 00 00 FF 00 B4 3F CE B4 3F CF");
        meter(1, 0, 0, "35 3F 3A 35 3F 3C 00 3F 00 00 00 00 B4 3F CD");
        String report = decode();

        assertEquals(2L * inputs, report.lines().filter(line -> line.startsWith("  In")).count(), report);
        assertEquals(2L * outputs, report.lines().filter(line -> line.startsWith("  Out")).count(), report);
        assertTrue(report.contains("  payload: 01 00 27 40 00 80 00 35 3F 3B"), report);
        assertTrue(report.contains("InA: level=-140.00 dB, CLIP=off"), report);
        assertTrue(report.contains("InB: level=-3.00 dB, CLIP=unknown"), report);
        assertTrue(report.contains("InA: level=-3.00 dB, CLIP=off"), report);
        assertTrue(report.contains("InB: level=-3.00 dB, CLIP=on"), report);
        assertTrue(report.contains("Out1: level=3.00 dB, CLIP=unknown, compressor_raw=on, limiter_raw=off, LIMIT=unknown"), report);
        assertTrue(report.contains("Out2: level=3.00 dB, CLIP=on, compressor_raw=off, limiter_raw=on, LIMIT=unknown"), report);
        assertTrue(report.contains("Out1: level=3.00 dB, CLIP=off, compressor_raw=off, limiter_raw=off, LIMIT=off"), report);
        if (inputs == 4) {
            assertTrue(report.contains("InC: level=unknown, CLIP=unknown"), report);
            assertTrue(report.contains("InD: level=unknown, CLIP=unknown"), report);
            assertTrue(report.contains("InC: level=-6.02 dB, CLIP=off"), report);
            assertTrue(report.contains("InD: level=-140.00 dB, CLIP=off"), report);
        }
    }

    @ParameterizedTest
    @CsvSource({"DSP204 V0104, 13, 20, 36, 4", "DSP206 V0104, 17, 20, 36, 6", "DSP408 V0104, 27, 32, 48, 8",
            "DSP204 V0104P, 13, 20, 36, 4", "DSP206 V0104P, 17, 20, 36, 6", "DSP408 V0104P, 27, 32, 48, 8"})
    void gatesIndependentRawDynamicsWithMatchingOutputReadback(String firmware, int block, int ratioOffset,
                                                                int thresholdOffset, int output) throws IOException {
        int bit = 1 << (output - 1);
        identity(1, firmware);
        request(1, 0x27, block);
        config(1, block, ratioOffset, 0, thresholdOffset, 180);
        request(1, 0x12);
        meter(1, bit, 0, "00 00 00");
        meter(1, 0, bit, "00 00 00");
        request(1, 0x27, block);
        config(1, block, ratioOffset, 1, thresholdOffset, 220);
        meter(1, bit, 0, "00 00 00");
        meter(1, 0, bit, "00 00 00");
        String report = decode();

        assertEquals(List.of(
                "compressor_raw=on, limiter_raw=off, LIMIT=off",
                "compressor_raw=off, limiter_raw=on, LIMIT=on",
                "compressor_raw=on, limiter_raw=off, LIMIT=on",
                "compressor_raw=off, limiter_raw=on, LIMIT=off"),
                dynamicsLines(report, output), report);
    }

    @Test
    void neverBorrowsProfileFromAnotherUnitOrFromTheFuture() throws IOException {
        meter(1, 0, 0, "40 3F 00");
        identity(1, "DSP204 V0104");
        meter(2, 0, 0, "40 3F 00");
        identity(2, "DSP206 V0105P");
        meter(2, 0, 0, "40 3F 00");
        identity(2, "DSP2\u000006 V0104");
        meter(2, 0, 0, "40 3F 00");
        meter(1, 0, 0, "40 3F 00");
        identity(1, "DSP204 V0104PX");
        meter(1, 0, 0, "40 3F 00");
        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));

        assertEquals(1, report.lines().filter(line -> line.startsWith("  InA:")).count(), report);
        assertEquals(5, report.lines().filter(line -> line.contains("[UNKNOWN] 0x40")).count(), report);
        assertEquals(6, report.lines().filter(line -> line.startsWith("  payload:") && line.contains(" 27 40 ")).count(), report);
    }

    @Test
    void requiresAFullMeterReplyAndClearsIdentityAtAnObservedSessionBoundary() throws IOException {
        identity(1, "DSP206 V0104");
        add("DSP_TO_PC", new byte[]{1, 0, 2, 0x40, 0});
        request(1, 0x40);
        meter(1, 0, 0, "00 00 00");
        add("DSP_TO_PC", new byte[]{1, 0, 1, (byte) 0xBE});
        meter(1, 0, 0, "00 00 00");
        String report = decode();

        assertEquals(1, report.lines().filter(line -> line.startsWith("  InA:")).count(), report);
        assertEquals(2, report.lines().filter(line -> line.contains("[UNKNOWN] 0x40")).count(), report);
    }

    @Test
    void requiresMatchingReadRequestsAndDiscardsEarlierSettingsAfterPotentialWrites() throws IOException {
        identity(1, "DSP204 V0104");
        request(1, 0x27, 7);
        config(2, 7, 20, 1, 36, 180);
        config(1, 9, 20, 1, 36, 180);
        meter(1, 1, 0, "00 00 00");
        config(1, 7, 20, 1, 36, 180);
        meter(1, 1, 0, "00 00 00");
        request(1, 0x27, 7);
        config(1, 7, 20, 1, 36, 180);
        meter(1, 1, 1, "00 00 00");
        request(1, 0x30, 2);
        meter(1, 1, 1, "00 00 00");
        String report = decode();

        assertEquals(List.of(
                "compressor_raw=on, limiter_raw=off, LIMIT=unknown",
                "compressor_raw=on, limiter_raw=off, LIMIT=unknown",
                "compressor_raw=on, limiter_raw=on, LIMIT=on",
                "compressor_raw=on, limiter_raw=on, LIMIT=unknown"),
                dynamicsLines(report, 1), report);
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010", "4x4MINIPRO V010"})
    void readsTheMiniFamilySlotsAsUnsignedQ27WithSeparateGlobalInputFlags(String firmware) throws IOException {
        identity(1, firmware);
        byte[] payload = familyMeter(31, "00 04 00 00 08 00 00 10 00 FF FE FF",
                "00 08 00 00 04 00 FF FF FF 00 08 00");
        payload[28] = 1;
        payload[29] = 1;
        payload[30] = 0;
        add("DSP_TO_PC", payload);
        String report = decode();

        assertTrue(report.contains("InA: level=-6.02 dB, CLIP=unknown"), report);
        assertTrue(report.contains("InB: level=0.00 dB, CLIP=unknown"), report);
        assertTrue(report.contains("InC: level=6.02 dB, CLIP=unknown"), report);
        assertTrue(report.contains("InD: level=30.07 dB, CLIP=unknown"), report);
        assertTrue(report.contains("Out1: level=0.00 dB, CLIP=unknown, compressor_raw=on"), report);
        assertTrue(report.contains("Out3: level=-282.56 dB, CLIP=unknown"), report);
        assertTrue(report.contains("Out4: level=0.00 dB, CLIP=unknown, compressor_raw=off"), report);
        assertTrue(report.contains("Inputs (combined): signal=on, CLIP=off"), report);
        assertEquals(4L, report.lines().filter(line -> line.startsWith("  Out")).count(), report);
    }

    @Test
    void readsTheMatrixEditorSlotsAndReportsAnIndependentEffectChannel() throws IOException {
        identity(1, "8x8Matrix V0100");
        byte[] payload = familyMeter(59, "00 3F 00" + " 00 00 00".repeat(7),
                "00 3F 00" + " 00 00 00".repeat(6) + " 80 3F 00", "FF FF FF");
        payload[55] = (byte) 0x80;
        payload[58] = 1;
        add("DSP_TO_PC", payload);
        String report = decode();

        assertTrue(report.contains("InA: level=-6.02 dB, CLIP=unknown"), report);
        assertTrue(report.contains("InH: level=-140.00 dB, CLIP=unknown"), report);
        assertTrue(report.contains("Out1: level=-6.02 dB, CLIP=unknown, compressor_raw=off"), report);
        assertTrue(report.contains("Out8: level=0.00 dB, CLIP=unknown, compressor_raw=on"), report);
        assertTrue(report.contains("Effect: level=-140.00 dB, CLIP=unknown, compressor_raw=on"), report);
        assertEquals(8L, report.lines().filter(line -> line.startsWith("  Out")).count(), report);
    }

    @ParameterizedTest
    @CsvSource({"Out1, 0x0D, 16, 1", "Out2, 0x0E, 42, 2", "Out3, 0x10, 18, 4",
            "Out4, 0x11, 44, 8", "Out5, 0x13, 20, 16", "Out6, 0x14, 46, 32",
            "Out7, 0x16, 22, 64", "Out8, 0x17, 48, 128", "Effect, 0x0B, 46, 0"})
    void gatesMatrixEditorIndicatorsWithCorrelatedLittleEndianSettings(String channel, int block,
                                                                       int offset, int outputBit) throws IOException {
        identity(1, "8x8Matrix V0100");
        byte[] active = familyMeter(59, "00 3F 00");
        active[55] = (byte) outputBit;
        active[58] = 1;
        config(1, block, offset, 0x0100, 0, 0);
        add("DSP_TO_PC", active);
        request(1, 0x27, block);
        config(1, block, offset, 0, 0, 0);
        add("DSP_TO_PC", active);
        request(1, 0x27, block);
        config(1, block, offset, 0x0100, 0, 0);
        request(1, 0x12);
        add("DSP_TO_PC", active);
        request(1, 0x30, 4);
        add("DSP_TO_PC", active);
        String report = decode();

        assertEquals(List.of("compressor_raw=on, editor_LIMIT=unknown", "compressor_raw=on, editor_LIMIT=off",
                "compressor_raw=on, editor_LIMIT=on", "compressor_raw=on, editor_LIMIT=unknown"),
                report.lines().filter(line -> line.startsWith("  " + channel + ":"))
                        .map(line -> line.substring(line.indexOf("compressor_raw="))).toList(), report);
    }

    @ParameterizedTest
    @CsvSource({
            "4x4MINI V010, 1, 3, 20", "4x4MINI V010, 2, 4, 44",
            "4x4MINI V010, 3, 6, 18", "4x4MINI V010, 4, 7, 42",
            "4x4MINIPRO V010, 1, 3, 20", "4x4MINIPRO V010, 2, 4, 44",
            "4x4MINIPRO V010, 3, 6, 18", "4x4MINIPRO V010, 4, 7, 42"
    })
    void miniEditorLimitUsesTheOneByteRatioFromACorrelatedBlock(String firmware, int output, int block,
                                                               int ratioOffset) throws IOException {
        identity(1, firmware);
        byte[] active = familyMeter(31, "00 08 00");
        active[28] = (byte) (1 << (output - 1));
        request(1, 0x27, block);
        // The byte after the ratio is a different setting.
        config(1, block, ratioOffset, 0xFF00, 0, 0);
        add("DSP_TO_PC", active);
        request(1, 0x27, block);
        config(1, block, ratioOffset, 0xFF01, 0, 0);
        add("DSP_TO_PC", active);
        request(1, 0x30, 4);
        add("DSP_TO_PC", active);
        String report = decode();

        assertEquals(List.of(
                "compressor_raw=on, editor_LIMIT=off",
                "compressor_raw=on, editor_LIMIT=on",
                "compressor_raw=on, editor_LIMIT=unknown"), dynamicsLines(report, output), report);
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010", "4x4MINIPRO V010"})
    void annotatesOnlyExactMiniRecallRequestsAndIndependentSlotReplies(String firmware) throws IOException {
        request(1, 0x20, 7);
        add("DSP_TO_PC", Hex.parse("01 00 02 14 07"));
        identity(1, firmware);
        request(2, 0x20, 8);
        add("DSP_TO_PC", Hex.parse("02 00 02 14 08"));
        request(1, 0x20, 0);
        add("DSP_TO_PC", Hex.parse("01 00 01 01"));
        request(1, 0x20, 1);
        request(1, 0x20, 30);
        request(1, 0x20);
        request(1, 0x20, 31);
        request(1, 0x20, 1, 0);
        request(1, 0x14, 7);
        add("DSP_TO_PC", Hex.parse("01 00 02 20 07"));
        add("DSP_TO_PC", Hex.parse("01 00 01 14"));
        add("DSP_TO_PC", Hex.parse("01 00 03 14 01 00"));
        add("DSP_TO_PC", Hex.parse("01 00 02 14 1F"));
        add("DSP_TO_PC", Hex.parse("01 00 02 14 1E"));
        request(1, 0x10);
        request(1, 0x20, 9);
        identity(1, firmware + "0");
        add("DSP_TO_PC", Hex.parse("01 00 02 14 09"));

        String report = decode();
        assertEquals(List.of("  Mini preset recall request: F00", "  Mini preset recall request: U01",
                "  Mini preset recall request: U30", "  Mini active preset slot: U30"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertTrue(report.contains("DSP_TO_PC 0x01"), report);
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010", "4x4MINIPRO V010"})
    void leavesKnownMiniRecallOutsideTheOptionalLibraryEvenWhenSessionStateIsLost(String firmware) throws IOException {
        request(1, 0x20, 1);
        identity(1, firmware);
        request(1, 0x20, 2);
        request(1, 0x20, 31);
        request(1, 0x20, 2, 0);
        request(1, 0x10);
        request(1, 0x20, 3);
        request(2, 0x20, 4);
        identity(1, "DSP408 V0104");
        request(1, 0x20, 5);

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));
        assertEquals(List.of("  Mini preset recall request: U02"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertEquals(List.of("  slot_raw = 0x01", "  slot_raw = 0x04", "  slot_raw = 0x05"),
                report.lines().filter(line -> line.startsWith("  slot_raw = ")).toList(), report);
        assertEquals(0, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x20")).count(), report);
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010", "4x4MINIPRO V010"})
    void displaysMiniStoreRequestsWithoutReinterpretingAcknowledgements(String firmware) throws IOException {
        identity(1, firmware);
        identity(2, "DSP408 V0104");
        request(1, 0x26, 'N', 'u', 'l', 0, 'A', 0xE4, ' ', ' ', 'R', 'A', 'W', ' ', ' ', ' ');
        String nameReply = "01 00 10 01 05 4E 75 6C 20 20 20 20 20 20 20 20 20 20 20";
        add("DSP_TO_PC", Hex.parse(nameReply));
        request(1, 0x21, 30);
        add("DSP_TO_PC", Hex.parse("01 00 01 01"));
        add("DSP_TO_PC", Hex.parse("01 00 02 14 05"));
        request(1, 0x21, 1);
        request(1, 0x21, 0);
        request(1, 0x21, 31);
        request(1, 0x21, 10, 0);
        request(1, 0x26, 'S');
        request(1, 0x26, ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ');
        request(1, 0x10);
        request(1, 0x21, 7);
        request(2, 0x21, 3);

        String report = CaptureAnalysis.decode(capture, Path.of("DspLib-408.json"));
        assertEquals(List.of(
                "  Mini preset name request: \"Nul\"",
                "  Mini preset store request: U30",
                "  Mini active preset slot: U05",
                "  Mini preset store request: U01",
                "  Mini preset name request: \"\""),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("DSP_TO_PC 0x01")).count(), report);
        assertTrue(report.contains("  payload: " + nameReply + "\n"), report);
        assertEquals(List.of("[MATCH] 0x21  Store preset slot"),
                report.lines().filter(line -> line.matches("^\\[(MATCH|UNKNOWN)\\] 0x(21|26).*")).toList(), report);
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010", "4x4MINIPRO V010"})
    void keepsMiniDynamicsEvidenceForValidStoreRequests(String firmware) throws IOException {
        identity(1, firmware);
        byte[] active = familyMeter(31, "00 08 00");
        active[28] = 1;
        request(1, 0x27, 3);
        config(1, 3, 20, 1, 36, 180);
        request(1, 0x26, 0xE4, ' ', 'H', 'i', 'g', 'h', ' ', 'b', 'y', 't', 'e', ' ', ' ', ' ');
        add("DSP_TO_PC", active);
        request(1, 0x21, 30);
        add("DSP_TO_PC", active);
        request(1, 0x21, 0);
        add("DSP_TO_PC", active);
        request(1, 0x27, 3);
        config(1, 3, 20, 1, 36, 180);
        request(1, 0x26, 'x');
        add("DSP_TO_PC", active);

        String report = decode();
        assertTrue(report.contains("  Mini preset name request: \". High byte\""), report);
        assertEquals(List.of("editor_LIMIT=on", "editor_LIMIT=on", "editor_LIMIT=unknown", "editor_LIMIT=unknown"),
                report.lines().filter(line -> line.startsWith("  Out1: "))
                        .map(line -> line.substring(line.indexOf("editor_LIMIT="))).toList(), report);
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010", "4x4MINIPRO V010"})
    void preservesMiniRatioEvidenceOnPresetReadsAndInvalidatesItOnRecall(String firmware) throws IOException {
        identity(1, firmware);
        byte[] active = familyMeter(31, "00 08 00");
        active[28] = 1;
        request(1, 0x27, 3);
        config(1, 3, 20, 1, 36, 180);
        request(1, 0x14);
        add("DSP_TO_PC", Hex.parse("01 00 02 14 1E"));
        add("DSP_TO_PC", active);
        request(1, 0x22);
        add("DSP_TO_PC", active);
        request(1, 0x29, 29);
        add("DSP_TO_PC", active);
        request(1, 0x29, 30);
        add("DSP_TO_PC", active);
        request(1, 0x27, 3);
        config(1, 3, 20, 1, 36, 180);
        request(1, 0x20, 2);
        add("DSP_TO_PC", Hex.parse("01 00 01 01"));
        add("DSP_TO_PC", active);
        request(1, 0x27, 3);
        config(1, 3, 20, 1, 36, 180);
        request(1, 0x12);
        add("DSP_TO_PC", Hex.parse("01 00 01 01"));
        add("DSP_TO_PC", active);
        request(1, 0x20);
        add("DSP_TO_PC", active);

        String report = decode();
        assertEquals(List.of("compressor_raw=on, editor_LIMIT=on", "compressor_raw=on, editor_LIMIT=on",
                "compressor_raw=on, editor_LIMIT=on", "compressor_raw=on, editor_LIMIT=unknown",
                "compressor_raw=on, editor_LIMIT=unknown", "compressor_raw=on, editor_LIMIT=on",
                "compressor_raw=on, editor_LIMIT=unknown"),
                dynamicsLines(report, 1), report);
    }

    @Test
    void keepsMeterLayoutsScopedToTheirIdentityAndPayloadSize() throws IOException {
        identity(1, "4x4MINI V010");
        add("DSP_TO_PC", familyMeter(42, "00 08 00"));
        identity(1, "8x8Matrix V0100");
        add("DSP_TO_PC", familyMeter(31, "00 08 00"));
        identity(1, "DSP408 V0104");
        add("DSP_TO_PC", familyMeter(59, "00 3F 00"));
        String report = decode();
        assertEquals(3L, report.lines().filter(line -> line.contains("[UNKNOWN] 0x40")).count(), report);
        assertEquals(0L, report.lines().filter(line -> line.startsWith("  In")).count(), report);
    }

    private static byte[] familyMeter(int size, String... samples) {
        byte[] payload = new byte[size];
        payload[0] = 1;
        payload[2] = (byte) (size - 3);
        payload[3] = 0x40;
        byte[] slots = HexFormat.of().parseHex(String.join(" ", samples).replace(" ", ""));
        System.arraycopy(slots, 0, payload, 4, slots.length);
        return payload;
    }

    private static List<String> dynamicsLines(String report, int output) {
        return report.lines().filter(line -> line.startsWith("  Out" + output + ":"))
                .map(line -> line.substring(line.indexOf("compressor_raw="))).toList();
    }

    @Test void reservedOrReversedHeadersCannotEstablishMiniFirmware() throws IOException {
        for (int id : new int[]{0, 255, 254}) {
            identity(id, "4x4MINI V010");
            request(id, 0x20, 2);
        }
        byte[] reversed = Hex.parse("00 02 0D 13 34 78 34 4D 49 4E 49 20 56 30 31 30");
        add("DSP_TO_PC", reversed);
        add("PC_TO_DSP", Hex.parse("02 00 02 20 03"));
        assertEquals(List.of("  Mini preset recall request: U02"),
                decode().lines().filter(line -> line.contains("Mini preset recall request")).toList());
    }

    private void identity(int unit, String version) {
        byte[] name = version.getBytes(StandardCharsets.US_ASCII);
        byte[] payload = new byte[4 + name.length];
        payload[0] = (byte) unit;
        payload[2] = (byte) (1 + name.length);
        payload[3] = 0x13;
        System.arraycopy(name, 0, payload, 4, name.length);
        add("DSP_TO_PC", payload);
    }

    private void request(int unit, int command, int... args) {
        byte[] payload = new byte[4 + args.length];
        payload[1] = (byte) unit;
        payload[2] = (byte) (1 + args.length);
        payload[3] = (byte) command;
        for (int i = 0; i < args.length; i++) payload[4 + i] = (byte) args[i];
        add("PC_TO_DSP", payload);
    }

    private void config(int unit, int block, int ratioOffset, int ratio, int thresholdOffset, int threshold) {
        byte[] payload = new byte[55];
        payload[0] = (byte) unit;
        payload[2] = 52;
        payload[3] = 0x24;
        payload[4] = (byte) block;
        payload[5 + ratioOffset] = (byte) ratio;
        payload[6 + ratioOffset] = (byte) (ratio >>> 8);
        payload[5 + thresholdOffset] = (byte) threshold;
        payload[6 + thresholdOffset] = (byte) (threshold >>> 8);
        add("DSP_TO_PC", payload);
    }

    private void meter(int unit, int compressor, int limiter, String samples) {
        byte[] payload = new byte[42];
        payload[0] = (byte) unit;
        payload[2] = 0x27;
        payload[3] = 0x40;
        byte[] slots = HexFormat.of().parseHex(samples.replace(" ", ""));
        System.arraycopy(slots, 0, payload, 4, slots.length);
        payload[40] = (byte) compressor;
        payload[41] = (byte) limiter;
        add("DSP_TO_PC", payload);
    }

    private void add(String direction, byte[] payload) {
        capture.withArray("frames").addObject().put("direction", direction)
                .put("payload_hex", Hex.bytes(payload)).put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
    }

    private String decode() throws IOException {
        return CaptureAnalysis.decode(capture, null);
    }
}
