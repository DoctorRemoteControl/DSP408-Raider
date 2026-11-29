package de.drremote.dsp408.snapshot;

import java.util.TreeMap;

import de.drremote.dsp408.model.DeviceIdentity;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class MatrixLinkReadbackTest {
    @Test
    void reportsEightInputsAndEightOutputsFromTheOriginalEditorMapping() throws Exception {
        byte[] config = new byte[1276];
        for (int index = 0; index < 8; index++) {
            config[76 + 62 * index] = (byte) (1 << index);
            config[680 + 76 * index] = (byte) (1 << index);
        }
        config[76] |= (byte) 0x80;
        config[510] = 0;
        var blocks = new TreeMap<Integer, ProxyResponse>();
        for (int index = 0; index < 26; index++) {
            int size = Math.min(50, config.length - index * 50);
            byte[] payload = new byte[size + 5];
            payload[0] = 1;
            payload[2] = (byte) (size + 2);
            payload[3] = 0x24;
            payload[4] = (byte) index;
            System.arraycopy(config, index * 50, payload, 5, size);
            blocks.put(index, new ProxyResponse(DspFrameCodec.encode(payload), payload, true));
        }
        var matrix = new DeviceIdentity("UNKNOWN", "8x8Matrix V010", -1);
        String report = SnapshotAnalysis.decode(new Snapshot(matrix, blocks));
        assertTrue(report.contains("| InH | InA | InA | 0x0000 | 0x0A+0x0A/2 |"), report);
        assertTrue(report.contains("| Out8 | none | Out8 | 0x0080 | 0x18+0x0C/2 |"), report);

        blocks.remove(10);
        report = SnapshotAnalysis.decode(new Snapshot(matrix, blocks));
        assertTrue(report.contains("| InA | unknown | -- | 0x0081 | 0x01+0x1A/2 |"), report);
        assertTrue(report.contains("| Out8 | none | Out8 | 0x0080 | 0x18+0x0C/2 |"), report);
    }
}
