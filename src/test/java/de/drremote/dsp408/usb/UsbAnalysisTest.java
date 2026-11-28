package de.drremote.dsp408.usb;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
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
