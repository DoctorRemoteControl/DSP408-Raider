package de.drremote.dsp408.capture;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class V0104PresetCaptureTest {
    @Test
    void reportsValidEditorPresetRequestsAfterMalformedRequests() throws Exception {
        var root = new ObjectMapper().createObjectNode().put("ok", true);
        var frames = root.putArray("frames");
        for (String hex : new String[]{
                "00 01 01 20",
                "00 01 01 26",
                "00 01 03 20 01 00",
                "00 01 02 20 15",
                "00 01 10 26 75 73 65 72 31 20 20 20 20 20 20 20 20 20 00",
                "00 01 02 20 14",
                "00 01 0F 26 75 73 65 72 31 20 20 20 20 20 20 20 20 20"
        }) {
            byte[] payload = Hex.parse(hex);
            frames.addObject().put("direction", "PC_TO_DSP")
                    .put("payload_hex", Hex.bytes(payload))
                    .put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
        }

        String report = CaptureAnalysis.decode(root, Path.of("DspLib-408.json"));

        assertEquals(3, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x20")).count(),
                () -> report);
        assertEquals(2, report.lines().filter(line -> line.startsWith("[UNKNOWN] 0x26")).count(),
                () -> report);
        assertTrue(report.contains("[MATCH] 0x20  Recall preset"), () -> report);
        assertTrue(report.contains("slot     = U20"), () -> report);
        assertTrue(report.contains("[MATCH] 0x26  Store preset name"), () -> report);
        assertTrue(report.contains("name = user1"), () -> report);
    }
}
