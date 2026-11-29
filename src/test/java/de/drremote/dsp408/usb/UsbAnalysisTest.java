package de.drremote.dsp408.usb;

import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class UsbAnalysisTest {
    @TempDir Path directory;
    // Real saved Ethernet identity bytes in SYNTHETIC USB envelopes, not observed USB evidence.
    static final String FRAME="100201000e1346495234303820563031313350100359";
    static String words(String hex){return hex.replaceAll("(.{8})(?!$)","$1 ");}
    Path trace(String text)throws Exception {Path file=directory.resolve("trace.usbmon");Files.writeString(file,text);return file;}
    @Test void recognizesCheckedFramingWhileKeepingUsbEvidenceAndItsLimitsExplicit()throws Exception {
        Path file=trace("a 100 C Ii:5:006:1 0 22 = "+words(FRAME)+"\n");
        String report=UsbAnalysis.decode(file,5,6,null);
        assertTrue(report.contains("FIR408 V0113P"));assertTrue(report.contains("recognized DSP frames: 1"));
        assertTrue(report.contains(FRAME));assertTrue(report.contains("USB protocol compatibility is not established"));
        assertEquals("a 100 C Ii:5:006:1 0 22 = "+words(FRAME)+"\n",Files.readString(file));
    }
    @Test void foreignDevicesAndInputSubmissionsNeverBecomeDecodedFrames()throws Exception {
        Path file=trace("a 100 C Ii:5:007:1 0 22 = "+words(FRAME)+"\nb 101 S Ii:5:006:1 -115 22 = "+words(FRAME)+"\n");
        String report=UsbAnalysis.decode(file,5,6,null);
        assertFalse(report.contains("FIR408 V0113P"));assertTrue(report.contains("recognized DSP frames: 0"));
        assertTrue(report.contains("selected USB events: 1"));
    }
    @Test void badChecksumStaysRawInsteadOfReachingTheParameterDecoder()throws Exception {
        String bad=FRAME.substring(0,42)+"58";
        String report=UsbAnalysis.decode(trace("a 100 C Ii:5:006:1 0 22 = "+words(bad)+"\n"),5,6,null);
        assertTrue(report.contains("checksum-invalid: 1"));assertTrue(report.contains("recognized DSP frames: 0"));
        assertFalse(report.contains("FIR408 V0113P"));assertTrue(report.contains(bad));
    }
    @Test void truncatedOrFailedTransfersBreakReassemblyRatherThanStitchingMissingData()throws Exception {
        for(String middle:new String[]{"b 101 C Ii:5:006:1 0 64 = aa\n","b 101 E Ii:5:006:1 -5 0 >\n"}){
            Path file=trace("a 100 C Ii:5:006:1 0 11 = "+words(FRAME.substring(0,22))+"\n"+middle+"c 102 C Ii:5:006:1 0 11 = "+words(FRAME.substring(22))+"\n");
            assertTrue(UsbAnalysis.decode(file,5,6,null).contains("recognized DSP frames: 0"));
        }
    }
    @Test void completeTransfersCanReassembleAnExistingFrameInOneEndpointStream()throws Exception {
        Path file=trace("a 100 C Ii:5:006:1 0 11 = "+words(FRAME.substring(0,22))+"\nb 101 C Ii:5:006:1 0 11 = "+words(FRAME.substring(22))+"\n");
        assertTrue(UsbAnalysis.decode(file,5,6,null).contains("FIR408 V0113P"));
    }
    @Test void aSkippedMalformedEventCannotSilentlyBridgeMissingUsbData()throws Exception {
        Path file=trace("a 100 C Ii:5:006:1 0 11 = "+words(FRAME.substring(0,22))+"\nb 101 C Ii:5:006:1 bad 1 = aa\nc 102 C Ii:5:006:1 0 11 = "+words(FRAME.substring(22))+"\n");
        assertTrue(UsbAnalysis.decode(file,5,6,null).contains("recognized DSP frames: 0"));
    }
    @Test void incompleteCaptureMetadataDisablesCrossTransferReassembly()throws Exception {
        Path file=trace("a 100 C Ii:5:006:1 0 11 = "+words(FRAME.substring(0,22))+"\nb 101 C Ii:5:006:1 0 11 = "+words(FRAME.substring(22))+"\n");
        Files.writeString(file.resolveSibling(file.getFileName()+".json"),"{\"complete\":false,\"dropped\":2}");
        assertTrue(UsbAnalysis.decode(file,5,6,null).contains("recognized DSP frames: 0"));
    }
    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void annotatesMiniPresetFramesForTheObservedDspAddress(String firmware) throws Exception {
        Path file = trace(transfer(false, "00 01 02 20 04")
                + identity(firmware)
                + transfer(false, "00 02 02 20 05")
                + transfer(true, "02 00 02 14 05")
                + transfer(false, "00 01 02 20 00")
                + transfer(true, "01 00 01 01")
                + transfer(false, "00 01 02 20 1F")
                + transfer(false, "00 01 03 20 01 00")
                + transfer(false, "00 01 01 14")
                + transfer(true, "01 00 02 14 1E"));
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertEquals(List.of("  Mini preset recall request: F00", "  Mini active preset slot: U30"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertTrue(report.contains("DSP_TO_PC 0x01"), report);
        assertEquals(List.of("  slot_raw = 0x04", "  slot_raw = 0x05"),
                report.lines().filter(line -> line.startsWith("  slot_raw = ")).toList(), report);
        assertFalse(report.lines().anyMatch(line -> line.startsWith("[UNKNOWN] 0x20")), report);
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void keepsStoreAcknowledgementsRawAndDropsAnnotationsAcrossAGap(String firmware) throws Exception {
        String name = "00 01 0F 26 20 20 46 72 65 73 68 20 20 55 33 30 20 20";
        Path file = trace(identity(firmware)
                + transfer(false, name)
                + transfer(true, "01 00 10 01 05 20 20 46 72 65 73 68 20 20 55 33 30 20 20")
                + transfer(false, "00 01 02 21 1E")
                + transfer(true, "01 00 01 01")
                + transfer(true, "01 00 02 14 1E")
                + "q 101 E Ii:5:006:1 -5 0 >\n"
                + transfer(false, name)
                + transfer(false, "00 01 02 21 01")
                + identity(firmware)
                + transfer(false, "00 01 02 21 01"));
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertEquals(List.of("  Mini preset name request: \"  Fresh  U30\"",
                        "  Mini preset store request: U30", "  Mini active preset slot: U30",
                        "  Mini preset store request: U01"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("DSP_TO_PC 0x01")).count(), report);
        assertFalse(report.lines().anyMatch(line -> line.matches("^\\[(MATCH|UNKNOWN)\\] 0x(21|26).*")), report);
    }

    @ParameterizedTest
    @ValueSource(strings = {"error", "failed completion", "bad checksum"})
    void selectedStreamErrorsClearIdentityAndMiniRatioEvidence(String failure) throws Exception {
        String boundary = switch (failure) {
            case "error" -> "q 101 E Ii:5:006:1 -5 0 >\n";
            case "failed completion" -> "q 101 C Ii:5:006:1 -5 0 >\n";
            case "bad checksum" -> {
                byte[] frame = DspFrameCodec.encode(new byte[]{1, 0, 2, 0x14, 9});
                frame[frame.length - 1] ^= 1;
                yield usbEvent(true, frame);
            }
            default -> throw new IllegalArgumentException(failure);
        };
        byte[] settings = new byte[55];
        settings[0] = 1;
        settings[2] = 52;
        settings[3] = 0x24;
        settings[4] = 3;
        settings[25] = 1;
        byte[] meter = new byte[31];
        meter[0] = 1;
        meter[2] = 28;
        meter[3] = 0x40;
        meter[28] = 1;

        Path file = trace(identity("4x4MINI V010") + transfer(false, "00 01 02 27 03")
                + usbEvent(true, DspFrameCodec.encode(settings)) + usbEvent(true, DspFrameCodec.encode(meter))
                + transfer(true, "01 00 02 14 01") + boundary + usbEvent(true, DspFrameCodec.encode(meter))
                + transfer(false, "00 01 02 20 02") + transfer(true, "01 00 02 14 02")
                + identity("4x4MINI V010")
                + usbEvent(true, DspFrameCodec.encode(meter)) + transfer(true, "01 00 02 14 03"));
        String report = UsbAnalysis.decode(file, 5, 6, null);
        assertEquals(List.of("  Mini active preset slot: U01", "  Mini active preset slot: U03"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertEquals(List.of("editor_LIMIT=on", "editor_LIMIT=unknown"), report.lines()
                .filter(line -> line.startsWith("  Out1: "))
                .map(line -> line.substring(line.indexOf("editor_LIMIT="))).toList(), report);
    }

    @Test
    void anInputFailurePreservesSplitOutputFramingAndRequiresAWholeRecoveryIdentity() throws Exception {
        byte[] recall = DspFrameCodec.encode(new byte[]{0, 1, 2, 0x20, 1});
        byte[] identity = identityFrame("4x4MINI V010");
        Path file = trace(identity("4x4MINI V010")
                + usbEvent(false, Arrays.copyOfRange(recall, 0, 5))
                + "q 101 E Ii:5:006:1 -5 0 >\n"
                + usbEvent(false, Arrays.copyOfRange(recall, 5, recall.length))
                + usbEvent(true, Arrays.copyOfRange(identity, 0, 7))
                + usbEvent(true, Arrays.copyOfRange(identity, 7, identity.length))
                + transfer(false, "00 01 02 20 02")
                + identity("4x4MINI V010") + transfer(false, "00 01 02 20 03"));
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertTrue(report.contains("recognized DSP frames: 6"), report);
        assertEquals(List.of("  Mini preset recall request: U03"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertFalse(report.lines().anyMatch(UsbAnalysisTest::isLibraryRecallLine), report);
    }

    @Test
    void aGoodFramePrefixAfterABadCompleteChecksumCanStillBeReassembled() throws Exception {
        byte[] bad = DspFrameCodec.encode(new byte[]{0, 1, 2, 0x20, 2});
        bad[bad.length - 1] ^= 1;
        byte[] good = DspFrameCodec.encode(new byte[]{0, 1, 2, 0x20, 3});
        byte[] packed = Arrays.copyOf(bad, bad.length + 5);
        System.arraycopy(good, 0, packed, bad.length, 5);
        Path file = trace(identity("4x4MINIPRO V010") + usbEvent(false, packed)
                + usbEvent(false, Arrays.copyOfRange(good, 5, good.length)));
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertTrue(report.contains("checksum-invalid: 1"), report);
        assertTrue(report.contains("recognized DSP frames: 2"), report);
        assertTrue(report.contains("PC_TO_DSP 0x20"), report);
        assertFalse(report.lines().anyMatch(line -> line.startsWith("  Mini ") || isLibraryRecallLine(line)), report);
    }

    @Test
    void multipleFramesRecoveredFromACarriedPrefixLeaveMiniContextUnverified() throws Exception {
        byte[] ack = DspFrameCodec.encode(new byte[]{1, 0, 1, 1});
        byte[] identity = identityFrame("4x4MINI V010");
        byte[] malformed = new byte[64];
        malformed[0] = 0x10;
        malformed[1] = 0x02;
        malformed[4] = 56;
        System.arraycopy(ack, 0, malformed, 5, ack.length);
        System.arraycopy(identity, 0, malformed, 5 + ack.length, identity.length);
        int split = 5 + ack.length + identity.length;

        Path file = trace(usbEvent(true, Arrays.copyOfRange(malformed, 0, split))
                + usbEvent(true, Arrays.copyOfRange(malformed, split, malformed.length))
                + transfer(false, "00 01 02 20 01")
                + identity("4x4MINI V010") + transfer(false, "00 01 02 20 02"));
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertTrue(report.contains("recognized DSP frames: 5"), report);
        assertEquals(List.of("  Mini preset recall request: U02"),
                report.lines().filter(line -> line.startsWith("  Mini ")).toList(), report);
        assertFalse(report.lines().anyMatch(UsbAnalysisTest::isLibraryRecallLine), report);
    }

    @Test
    void unverifiedUsbContinuityLeavesMiniPresetFramesRaw() throws Exception {
        String completeFrames = identity("4x4MINIPRO V010") + transfer(false, "00 01 02 20 1E")
                + transfer(true, "01 00 02 14 1E");
        Path complete = trace(completeFrames);
        Path sidecar = complete.resolveSibling(complete.getFileName() + ".json");
        Files.writeString(sidecar, "{\"complete\":false,\"dropped\":0}");
        assertRawMiniReplay(complete);
        Files.delete(sidecar);

        Path truncated = trace(completeFrames + "q 101 C Ii:5:006:1 0 64 = aa\n" + completeFrames);
        assertRawMiniReplay(truncated);
    }

    private static void assertRawMiniReplay(Path file) throws Exception {
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertTrue(report.contains("capture continuity is unverified"), report);
        assertTrue(report.contains("PC_TO_DSP 0x20"), report);
        assertTrue(report.contains("DSP_TO_PC 0x14"), report);
        assertFalse(report.lines().anyMatch(line -> line.startsWith("  Mini ") || isLibraryRecallLine(line)), report);
    }

    @Test
    void anUnverifiedIdentityCannotReenableGenericRecallOnAKnownMiniAddress() throws Exception {
        byte[] classic = identityFrame("DSP408 V0104");
        Path file = trace(identity("4x4MINI V010")
                + usbEvent(true, Arrays.copyOfRange(classic, 0, 7))
                + usbEvent(true, Arrays.copyOfRange(classic, 7, classic.length))
                + transfer(false, "00 01 02 20 01")
                + identity("DSP408 V0104")
                + transfer(false, "00 01 02 20 02"));
        String report = UsbAnalysis.decode(file, 5, 6, Path.of("DspLib-408.json"));
        assertTrue(report.contains("recognized DSP frames: 5"), report);
        assertEquals(1, report.lines().filter(UsbAnalysisTest::isLibraryRecallLine).count(), report);
        assertTrue(report.indexOf("[MATCH] 0x20") > report.lastIndexOf("PC_TO_DSP 0x20"), report);
    }

    private static boolean isLibraryRecallLine(String line) {
        return line.startsWith("[MATCH] 0x20") || line.startsWith("[UNKNOWN] 0x20");
    }

    private static String identity(String firmware) {
        return usbEvent(true, identityFrame(firmware));
    }

    private static byte[] identityFrame(String firmware) {
        byte[] name = firmware.getBytes(StandardCharsets.US_ASCII);
        byte[] reply = Arrays.copyOf(new byte[]{1, 0, (byte) (name.length + 1), 0x13}, name.length + 4);
        System.arraycopy(name, 0, reply, 4, name.length);
        return DspFrameCodec.encode(reply);
    }

    private static String transfer(boolean inbound, String payload) {
        return usbEvent(inbound, DspFrameCodec.encode(HexFormat.of().parseHex(payload.replace(" ", ""))));
    }

    private static String usbEvent(boolean inbound, byte[] frame) {
        String header = inbound ? "p 100 C Ii:5:006:1 0 " : "p 100 S Io:5:006:2 -115 ";
        return header + frame.length + " = " + words(HexFormat.of().formatHex(frame)) + "\n";
    }

    @Test void explicitFieldLibraryHasABoundedInputSize()throws Exception {
        Path file=trace("a 100 C Ii:5:006:1 0 22 = "+words(FRAME)+"\n"),library=directory.resolve("library.json");
        Files.writeString(library," ".repeat(4*1024*1024)+"{}");
        assertThrows(java.io.IOException.class,()->UsbAnalysis.decode(file,5,6,library));
    }
    @Test void reportLimitCountsUtf8BytesWhenAFieldLibraryUsesUnicodeNames()throws Exception {
        Path file=trace("a 100 S Io:5:006:2 -115 11 = 10020001 03350001 100337\n".repeat(2500));
        Path library=directory.resolve("unicode-library.json");
        Files.writeString(library,"{\"channels\":{\"index_map\":{\""+"汉".repeat(2000)+"\":0}}}");
        assertThrows(java.io.IOException.class,()->UsbAnalysis.decode(file,5,6,library));
    }
}
