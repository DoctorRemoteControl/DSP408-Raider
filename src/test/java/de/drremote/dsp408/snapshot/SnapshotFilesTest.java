package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class SnapshotFilesTest {
    @TempDir Path temp;
    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode reference() throws IOException {
        try (var input = getClass().getResourceAsStream("/fixtures/fir408-example-snapshot.json")) {
            return (ObjectNode) mapper.readTree(input);
        }
    }

    private Path save(String name, ObjectNode data) throws IOException {
        Path path = temp.resolve(name);
        mapper.writeValue(path.toFile(), data);
        return path;
    }

    @Test void validatesAndDecodesSyntheticReference() throws Exception {
        var snapshot = SnapshotFiles.read(save("reference.json", reference()));
        assertEquals("FIR408 V0113P", snapshot.identity().version());
        assertEquals(32, snapshot.blocks().size());
        assertEquals(1556, snapshot.data().length);
        String report = SnapshotAnalysis.decode(snapshot);
        assertTrue(report.contains("Output1"));
        assertTrue(report.contains("| Out8 |"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"FIR408 V0113P", "FIR408 V0115P"})
    void decodesFirLinkOwnersAndFollowersAtTheirOwnReadPositions(String firmware) throws Exception {
        String report = SnapshotAnalysis.decode(SnapshotFiles.read(linkedFirSnapshot(firmware)));

        assertTrue(report.contains("| InA | InC | InA | 0x0005 | 0x03+0x02/2 |"), report);
        assertTrue(report.contains("| InC | InA | InA | 0x0000 | 0x08+0x1C/2 |"), report);
        assertTrue(report.contains("| InD | none | InD | 0x0008 | 0x0B+0x10/2 |"), report);
        assertTrue(report.contains("| Out4 | Out7 + Out8 | Out4 | 0x00C8 | 0x13+0x30/2 |"), report);
        assertTrue(report.contains("| Out8 | Out4 + Out7 | Out4 | 0x0000 | 0x1C+0x1E/2 |"), report);
    }

    @Test void invalidFirLinkWordsAreRetainedAndOnlyTheirOwnBankIsUnknown() throws Exception {
        ObjectNode data = linkedFirSnapshot("FIR408 V0115P");
        setLinkWord(data, 998, 0x80C8);
        String report = SnapshotAnalysis.decode(SnapshotFiles.read(data));
        assertTrue(report.contains("| Out4 | unknown | -- | 0x80C8 | 0x13+0x30/2 |"), report);
        assertTrue(report.contains("| Out1 | unknown | -- | 0x0001 | 0x0D+0x18/2 |"), report);
        assertTrue(report.contains("| InC | InA | InA | 0x0000 | 0x08+0x1C/2 |"), report);

        setLinkWord(data, 998, 0x00C8);
        setLinkWord(data, 428, 0x0004); // InA already owns this bit.
        report = SnapshotAnalysis.decode(SnapshotFiles.read(data));
        assertTrue(report.contains("| InC | unknown | -- | 0x0004 | 0x08+0x1C/2 |"), report);
        assertTrue(report.contains("| Out8 | Out4 + Out7 | Out4 | 0x0000 | 0x1C+0x1E/2 |"), report);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FIR408 V0113P", "FIR408 V0115P"})
    void incompleteFirLinkBankKeepsKnownWordsAndOtherBank(String firmware) throws Exception {
        ObjectNode data = linkedFirSnapshot(firmware);
        ((ArrayNode) data.path("blocks")).remove(0x03);
        ((ObjectNode) data.path("summary")).put("blocks_total", 31);

        String report = SnapshotAnalysis.decode(SnapshotFiles.read(data));

        assertTrue(report.contains("| InA | unknown | -- | -- | 0x03+0x02/2 |"), report);
        assertTrue(report.contains("| InB | unknown | -- | 0x0002 | 0x05+0x28/2 |"), report);
        assertTrue(report.contains("| Out8 | Out4 + Out7 | Out4 | 0x0000 | 0x1C+0x1E/2 |"), report);
        assertTrue(report.contains("block 0x1F: 6 data bytes"), report);
    }

    @Test void unknownFirFirmwareDoesNotInheritTheLinkMapping() throws Exception {
        String report = SnapshotAnalysis.decode(SnapshotFiles.read(linkedFirSnapshot("FIR408 V0114P")));

        assertFalse(report.contains("## Channel links"), report);
        assertTrue(report.contains("block 0x1F: 6 data bytes"), report);
    }

    @Test void rejectsMalformedFirLinkBlockEvenWhenAnotherBlockIsMissing() throws Exception {
        ObjectNode data = linkedFirSnapshot("FIR408 V0115P");
        var blocks = (ArrayNode) data.path("blocks");
        var block = (ObjectNode) blocks.get(0x03);
        byte[] payload = Hex.parse(block.path("payload_hex").asText());
        payload = Arrays.copyOf(payload, payload.length - 1);
        payload[2]--;
        updateFrame(block, payload);
        block.put("len", payload.length);
        blocks.remove(0x0B);
        ((ObjectNode) data.path("summary")).put("blocks_total", 31);
        var snapshot = SnapshotFiles.read(data);

        var error = assertThrows(IOException.class, () -> SnapshotAnalysis.decode(snapshot));
        assertTrue(error.getMessage().contains("Unexpected configuration data length at block 0x03"));
    }

    @Test void rejectsCorruptWireBytesDespiteSuccessMetadata() throws Exception {
        ObjectNode data = reference();
        ObjectNode block = (ObjectNode) data.path("blocks").get(0);
        byte[] raw = Hex.parse(block.path("raw_hex").asText()); raw[raw.length - 1] ^= 1;
        block.put("raw_hex", Hex.bytes(raw)); block.put("checksum_ok", true);
        assertThrows(IOException.class, () -> SnapshotFiles.read(save("corrupt.json", data)));
    }

    @Test void rejectsPayloadThatDisagreesWithRawFrame() throws Exception {
        ObjectNode data = reference();
        ObjectNode block = (ObjectNode) data.path("blocks").get(0);
        byte[] payload = Hex.parse(block.path("payload_hex").asText()); payload[8] ^= 1;
        block.put("payload_hex", Hex.bytes(payload));
        assertThrows(IOException.class, () -> SnapshotFiles.read(save("payload.json", data)));
    }

    @Test void rejectsDuplicateBlockIndices() throws Exception {
        ObjectNode data = reference();
        ArrayNode blocks = (ArrayNode) data.path("blocks"); blocks.set(1, blocks.get(0).deepCopy());
        assertThrows(IOException.class, () -> SnapshotFiles.read(save("duplicate.json", data)));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 254, 255})
    void checksTheUnitEvenIfEveryStoredFrameHasTheSameAddress(int id) throws Exception {
        ObjectNode data = reference();
        for (var frames : java.util.List.of(data.path("handshake"), data.path("blocks"))) {
            for (var node : frames) {
                byte[] payload = Hex.parse(node.path("payload_hex").asText());
                payload[0] = (byte) id;
                updateFrame((ObjectNode) node, payload);
            }
        }
        if (id == 254) assertNotNull(SnapshotFiles.read(data));
        else assertThrows(IOException.class, () -> SnapshotFiles.read(data));
    }

    @Test void rejectsABlockAddressedFromADifferentUnit() throws Exception {
        ObjectNode data = reference();
        ObjectNode block = (ObjectNode) data.path("blocks").get(0);
        byte[] payload = Hex.parse(block.path("payload_hex").asText());
        payload[0]++;
        block.put("payload_hex", Hex.bytes(payload));
        block.put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
        var error = assertThrows(IOException.class, () -> SnapshotFiles.read(data));
        assertTrue(error.getMessage().contains("address"));
    }

    @Test void incompleteFirMemoryCannotBeDecodedAsCompleteState() throws Exception {
        ObjectNode data = reference();
        ((ArrayNode) data.path("blocks")).remove(7);
        ((ObjectNode) data.path("summary")).put("blocks_total", 31);
        var snapshot = SnapshotFiles.read(save("partial.json", data));
        String report = SnapshotAnalysis.decode(snapshot);
        assertTrue(report.contains("Incomplete configuration block set"), report);
        assertFalse(report.contains("# FIR408 DSPD Static Decode"), report);
        var full = SnapshotFiles.read(save("full.json", reference()));
        assertTrue(SnapshotAnalysis.diff(full, snapshot).contains("removed block 0x07"));
        assertTrue(SnapshotAnalysis.diff(snapshot, full).contains("added block 0x07"));
    }

    @Test void diffIncludesRemovedTrailingBytesRatherThanOnlyCommonPrefix() throws Exception {
        ObjectNode before = reference(), after = reference();
        ObjectNode block = (ObjectNode) after.path("blocks").get(31);
        byte[] payload = Hex.parse(block.path("payload_hex").asText());
        payload = Arrays.copyOf(payload, payload.length - 1); payload[2]--;
        block.put("payload_hex", Hex.bytes(payload));
        block.put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
        block.put("len", payload.length);
        String diff = SnapshotAnalysis.diff(SnapshotFiles.read(save("before.json", before)),
                SnapshotFiles.read(save("after.json", after)));
        assertTrue(diff.contains("0x1F"));
        assertTrue(diff.contains("6 -> 5"));
        assertTrue(diff.contains("removed=1"));
    }

    @Test void identicalSnapshotsHaveNoChanges() throws Exception {
        var data = SnapshotFiles.read(save("same.json", reference()));
        assertTrue(SnapshotAnalysis.diff(data, data).contains("changed=0 added=0 removed=0"));
    }

    private ObjectNode linkedFirSnapshot(String firmware) throws IOException {
        ObjectNode data = reference();
        var device = (ObjectNode) data.at("/handshake/device");
        byte[] payload = Hex.parse(device.path("payload_hex").asText());
        byte[] version = firmware.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(version, 0, payload, 4, version.length);
        updateFrame(device, payload);
        data.put("device_version", firmware);

        int[] offsets = {152, 290, 428, 566, 674, 782, 890, 998, 1106, 1214, 1322, 1430};
        int[] masks = {5, 2, 0, 8, 1, 2, 4, 0xC8, 16, 32, 0, 0};
        for (int channel = 0; channel < offsets.length; channel++) {
            setLinkWord(data, offsets[channel], masks[channel]);
        }
        return data;
    }

    private static void setLinkWord(ObjectNode data, int address, int mask) throws IOException {
        var block = (ObjectNode) data.path("blocks").get(address / 50);
        byte[] payload = Hex.parse(block.path("payload_hex").asText());
        int offset = 5 + address % 50;
        payload[offset] = (byte) mask;
        payload[offset + 1] = (byte) (mask >>> 8);
        updateFrame(block, payload);
    }

    private static void updateFrame(ObjectNode frame, byte[] payload) throws IOException {
        frame.put("payload_hex", Hex.bytes(payload));
        frame.put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
    }
}
