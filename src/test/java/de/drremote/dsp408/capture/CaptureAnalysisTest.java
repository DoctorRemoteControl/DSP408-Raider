package de.drremote.dsp408.capture;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class CaptureAnalysisTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode capture() throws Exception {
        var root = mapper.createObjectNode().put("ok",true).put("type","capture").put("frames_total",1);
        try (var input = getClass().getResourceAsStream("/fixtures/fir408-example-snapshot.json")) {
            ObjectNode device = (ObjectNode) mapper.readTree(input).at("/handshake/device").deepCopy();
            device.put("direction","DSP_TO_PC"); root.putArray("frames").add(device);
        }
        return root;
    }

    @Test void interpretsIdentityFrameInSavedCaptureWithoutNetwork() throws Exception {
        assertTrue(CaptureAnalysis.decode(capture(),null).contains("FIR408 V0113P"));
    }

    @Test void rejectsForgedCaptureChecksum() throws Exception {
        ObjectNode root = capture();
        ObjectNode frame = (ObjectNode) root.path("frames").get(0);
        byte[] raw = Hex.parse(frame.path("raw_hex").asText()); raw[raw.length-1] ^= 1;
        frame.put("raw_hex",Hex.bytes(raw));
        assertThrows(IOException.class,() -> CaptureAnalysis.decode(root,null));
    }

    @Test void decodesParameterWriteUsingExplicitFieldLibrary() throws Exception {
        ObjectNode root = capture(), frame = (ObjectNode) root.path("frames").get(0);
        byte[] payload = {0,1,3,0x35,0,1};
        frame.removeAll();
        frame.put("direction","PC_TO_DSP").put("payload_hex",Hex.bytes(payload))
                .put("raw_hex",Hex.bytes(DspFrameCodec.encode(payload))).put("cmd","0x35");
        String report = CaptureAnalysis.decode(root,Path.of("DspLib-408.json"));
        assertTrue(report.contains("[MATCH]"));
        assertTrue(report.toLowerCase().contains("mute"));
    }

    @Test void continuesAfterAWellFramedShortCompressorWrite() throws IOException {
        ObjectNode root = mapper.createObjectNode().put("ok", true);
        var frames = root.putArray("frames");
        for (String hex : new String[]{
                "00 01 0B 30 04 0F 00 E6 03 B7 0B 0C 00 DC",
                "00 01 0C 30 04 0F 00 E6 03 B7 0B 0C 00 DC 00"
        }) {
            byte[] payload = Hex.parse(hex);
            frames.addObject().put("direction", "PC_TO_DSP")
                    .put("payload_hex", Hex.bytes(payload))
                    .put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
        }

        String report = CaptureAnalysis.decode(root, Path.of("DspLib-408.json"));

        assertTrue(report.contains("[UNKNOWN] 0x30"), () -> report);
        assertTrue(report.contains("[MATCH] 0x30  Compressor Out1"), () -> report);
    }

    @Test void reportsV0104EditorRequestsAndContinuesAfterMalformedOnes() throws IOException {
        var root = mapper.createObjectNode().put("ok", true);
        var frames = root.putArray("frames");
        for (String hex : new String[]{
                "00 01 01 3D",
                "00 01 02 49 00",
                "00 01 03 49 00 01",
                "00 01 02 29 00",
                "00 01 02 21 00",
                "00 01 03 3B 0B 81"
        }) {
            byte[] payload = Hex.parse(hex);
            frames.addObject().put("direction", "PC_TO_DSP")
                    .put("payload_hex", Hex.bytes(payload))
                    .put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
        }

        String report = CaptureAnalysis.decode(root, Path.of("DspLib-408.json"));

        assertTrue(report.contains("[UNKNOWN] 0x3D"), () -> report);
        assertTrue(report.contains("[UNKNOWN] 0x49"), () -> report);
        assertTrue(report.contains("[MATCH] 0x49  Global GEQ bypass InA"), () -> report);
        assertTrue(report.contains("[MATCH] 0x29  Read preset directory name"), () -> report);
        assertTrue(report.contains("[UNKNOWN] 0x21"), () -> report);
        assertTrue(report.contains("linked = Out1 + Out8"), () -> report);
    }
}
