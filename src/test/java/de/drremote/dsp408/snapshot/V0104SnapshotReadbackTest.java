package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.model.DeviceIdentity;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class V0104SnapshotReadbackTest {
    @Test void reportsLinkOwnerAndPreservesTheStoredWordAtTheBlockBoundary() throws IOException {
        String report = SnapshotAnalysis.decode(reference());

        assertTrue(report.contains("| InA | InB | InA | 0x0003 | 0x03+0x04/2 |"), report);
        assertTrue(report.contains("| InB | InA | InA | 0x0000 | 0x05+0x2C/2 |"), report);
        assertTrue(report.contains("| Out6 | Out8 | Out6 | 0x80A0 | 0x17+0x30/2 |"), report);
        assertTrue(report.contains("| Out8 | Out6 | Out6 | 0x0000 | 0x1C+0x06/2 |"), report);
        assertTrue(report.contains("| InC | unknown | -- | 0x0000 | 0x08+0x22/2 |"), report);
    }

    @Test void readsTheThreeGlobalWordsAndDelayUnitFromTheFinalBlock() throws IOException {
        String report = SnapshotAnalysis.decode(reference());

        assertTrue(report.contains("| Delay display unit | ft | 0x0002 | 0x1C+0x28/2 |"), report);
        assertTrue(report.contains("| Input PEQ global bypass | InB + InD | 0x000A | 0x1C+0x2A/2 |"), report);
        assertTrue(report.contains("| Output PEQ global bypass | Out1 + Out8 | 0x0081 | 0x1C+0x2C/2 |"), report);
        assertTrue(report.contains("| Input GEQ global bypass | InC | 0x0004 | 0x1C+0x2E/2 |"), report);
        assertTrue(report.contains("block 0x1C: 48 data bytes"), report);
    }

    @Test void reportsTheStoredSineFrequencyEvenWhenTheAnalogInputIsSelected() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        setWord(blocks, 0x1C, 36, 0);
        setWord(blocks, 0x1C, 38, 17);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));

        assertTrue(report.contains("| Test tone source | ANALOG INPUT | 0x0000 | 0x1C+0x24/2 |"), report);
        assertTrue(report.contains("| Stored test tone sine frequency | 1KHz | 0x0011 | 0x1C+0x26/2 |"), report);
    }

    @Test void preservesTheHighBytesOfInvalidTestToneWords() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        setWord(blocks, 0x1C, 36, 0x0103);
        setWord(blocks, 0x1C, 38, 0x011E);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));

        assertTrue(report.contains("| Test tone source | invalid | 0x0103 | 0x1C+0x24/2 |"), report);
        assertTrue(report.contains("| Stored test tone sine frequency | invalid | 0x011E | 0x1C+0x26/2 |"), report);
    }

    @Test void diffReportsOutputMuteAndKeepsTheUnmappedHighByteVisible() {
        var before = reference();
        var blocks = new TreeMap<>(before.blocks());
        setWord(blocks, 0x1C, 10, 0x0101);

        String diff = SnapshotAnalysis.diff(before, new Snapshot(before.identity(), blocks));

        assertTrue(diff.contains("Out1 Mute: OFF -> ON"), diff);
        assertTrue(diff.contains("unmapped block 0x1C offset 0x000B mask 0x01"), diff);
        assertFalse(diff.contains("unmapped block 0x1C offset 0x000A"), diff);
        assertTrue(diff.contains("parameter_changes=1"), diff);
        assertTrue(diff.contains("unmapped_bytes=1"), diff);
    }

    @Test void missingBlocksAndUnresolvedLinkMasksDoNotInventValues() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        blocks.remove(0x03);
        blocks.remove(0x1C);
        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));

        assertTrue(report.contains("| InA | unknown | -- | -- | 0x03+0x04/2 |"), report);
        assertTrue(report.contains("| InB | unknown | -- | 0x0000 | 0x05+0x2C/2 |"), report);
        assertTrue(report.contains("| Delay display unit | unknown | -- | 0x1C+0x28/2 |"), report);
        assertTrue(report.contains("| Input GEQ global bypass | unknown | -- | 0x1C+0x2E/2 |"), report);
        assertTrue(report.contains("| Test tone source | unknown | -- | 0x1C+0x24/2 |"), report);
        assertTrue(report.contains("| Stored test tone sine frequency | unknown | -- | 0x1C+0x26/2 |"), report);
    }

    @Test void reportsFullRouteWordsAndAllStoredGainsAcrossBlocks() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        setWord(blocks, 0x0B, 34, 0x8005);
        setWord(blocks, 0x0B, 36, 280);
        setWord(blocks, 0x0B, 38, 81);
        setWord(blocks, 0x0B, 40, 80);
        setWord(blocks, 0x10, 0, 270);
        setWord(blocks, 0x11, 48, 281);
        setWord(blocks, 0x12, 0, 60);
        setWord(blocks, 0x1A, 12, 0x000A);
        setWord(blocks, 0x1A, 20, 0xFFFF);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));

        assertTrue(report.contains("## Matrix routing and gain"), report);
        assertTrue(report.contains("| Out1 | InA + InC | 0x8005 | 0x0B+0x22/2 | "
                + "0.0 dB (raw 280) | -19.9 dB (raw 81) | -20.0 dB (raw 80) | -60.0 dB (raw 0) |"), report);
        assertTrue(report.contains("| Out3 | none | 0x0000 | 0x0F+0x2A/2 | "
                + "-60.0 dB (raw 0) | -60.0 dB (raw 0) | -60.0 dB (raw 0) | -1.0 dB (raw 270) |"), report);
        assertTrue(report.contains("| Out4 | none | 0x0000 | 0x11+0x2E/2 | "
                + "invalid (raw 281) | -30.0 dB (raw 60) | -60.0 dB (raw 0) | -60.0 dB (raw 0) |"), report);
        assertTrue(report.contains("| Out8 | InB + InD | 0x000A | 0x1A+0x0C/2 | "
                + "-60.0 dB (raw 0) | -60.0 dB (raw 0) | -60.0 dB (raw 0) | invalid (raw 65535) |"), report);
    }

    @Test void missingMatrixWordsDoNotHideAvailableGainsOrInventZeroes() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        blocks.remove(0x10);
        blocks.remove(0x11);
        setWord(blocks, 0x12, 0, 270);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));

        assertTrue(report.contains("| Out3 | none | 0x0000 | 0x0F+0x2A/2 | "
                + "-60.0 dB (raw 0) | -60.0 dB (raw 0) | -60.0 dB (raw 0) | unknown |"), report);
        assertTrue(report.contains("| Out4 | unknown | -- | 0x11+0x2E/2 | "
                + "unknown | -1.0 dB (raw 270) | -60.0 dB (raw 0) | -60.0 dB (raw 0) |"), report);
    }

    @Test void matrixUsesExplicitCatalogLocationsAndAllowsMissingEntries(@TempDir Path temp) throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        setWord(blocks, 0x0B, 32, 0x0008);
        setWord(blocks, 0x0B, 46, 270);

        var mapper = new ObjectMapper();
        var catalog = mapper.readTree(Path.of("DspLib-408.json").toFile());
        var routes = (ObjectNode) catalog.at("/parameters/matrix_routing/read/predicted_full_read_map/outputs");
        var gains = (ObjectNode) catalog.at("/parameters/matrix_crosspoint_gain/read/predicted_full_read_map/Out1");
        ((ObjectNode) routes.path("Out1")).put("offset_dec", 37);
        routes.remove("Out2");
        ((ObjectNode) gains.path("InA")).put("offset_dec", 51);
        gains.remove("InB");
        Path custom = temp.resolve("ordinary.json");
        mapper.writeValue(custom.toFile(), catalog);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks), custom);

        assertTrue(report.contains("| Out1 | InD | 0x0008 | 0x0B+0x20/2 | "
                + "-1.0 dB (raw 270) | unknown | -60.0 dB (raw 0) | -60.0 dB (raw 0) |"), report);
        assertTrue(report.contains("| Out2 | unknown | -- | unknown |"), report);
    }

    // Coordinates from the editor's input and output record layout, excluding the response header.
    private static final int[][] CROSSOVER_LOCATIONS = {{2, 42, 2, 44}, {5, 32, 5, 34}, {8, 22, 8, 24}, {11, 12, 11, 14},
            {11, 44, 11, 46}, {13, 48, 14, 0}, {16, 2, 16, 4}, {18, 6, 18, 8},
            {20, 10, 20, 12}, {22, 14, 22, 16}, {24, 18, 24, 20}, {26, 22, 26, 24}};

    @Test void decodesBothBypassedFiltersOnAllChannels() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        for (int[] location : CROSSOVER_LOCATIONS) {
            setWord(blocks, location[0], location[1], 0);
            setWord(blocks, location[2], location[3], 300);
            setWord(blocks, location[2], location[3] + 2, 0);
        }

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));
        assertEquals(12, report.lines().filter(row -> row.contains("| High-pass | 19.7 Hz | bypass | -- | 0x0000 | 0x00 |")).count());
        assertEquals(12, report.lines().filter(row -> row.contains("| Low-pass | 20.16 kHz | bypass | -- | 0x012C | 0x00 |")).count());
    }

    @Test void reportsActiveSlopesAndFrequenciesAtAllTwentyFourFilterPositions() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        String[] channels = {"InA", "InB", "InC", "InD", "Out1", "Out2", "Out3", "Out4", "Out5", "Out6", "Out7", "Out8"};
        String[] slopes = {"BW -6", "BS -6", "BW -12", "BS -12", "LR -12", "BW -18", "BS -18", "BW -24",
                "BS -24", "LR -24", "BW -30", "BS -30", "BW -36", "BS -36", "LR -36", "BW -42",
                "BS -42", "BW -48", "BS -48", "LR -48"};
        for (int channel = 0; channel < CROSSOVER_LOCATIONS.length; channel++) {
            int[] position = CROSSOVER_LOCATIONS[channel];
            setWord(blocks, position[0], position[1], 170);
            setWord(blocks, position[2], position[3], 200);
            setWord(blocks, position[2], position[3] + 2, (20 - channel) << 8 | (channel + 1));
        }

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));
        for (int channel = 0; channel < channels.length; channel++) {
            assertTrue(report.contains("| %s | High-pass | 1.00 kHz | active | %s | 0x00AA | 0x%02X |"
                    .formatted(channels[channel], slopes[channel], channel + 1)), report);
            assertTrue(report.contains("| %s | Low-pass | 2.00 kHz | active | %s | 0x00C8 | 0x%02X |"
                    .formatted(channels[channel], slopes[19 - channel], 20 - channel)), report);
        }
    }

    @Test void missingAndOutOfRangeCrossoverFieldsKeepTheOtherFieldVisible() throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        setWord(blocks, 0x0D, 48, 170);
        setWord(blocks, 0x0E, 0, 300);
        setWord(blocks, 0x0E, 2, 0x1413);
        setWord(blocks, 0x1A, 24, 301);
        setWord(blocks, 0x1A, 26, 0x1500);
        blocks.remove(0x0D);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks));

        assertTrue(report.contains("| Out2 | High-pass | unknown | active | BS -48 | -- | 0x13 | "
                + "0x0D+0x30/2 | 0x0E+0x02/1 |"), report);
        assertTrue(report.contains("| Out2 | Low-pass | 20.16 kHz | active | LR -48 | 0x012C | 0x14 |"), report);
        assertTrue(report.contains("| Out8 | High-pass | 19.7 Hz | bypass | -- | 0x0000 | 0x00 |"), report);
        assertTrue(report.contains("| Out8 | Low-pass | invalid | invalid | -- | 0x012D | 0x15 |"), report);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void crossoverUsesExplicitCatalogLocationsAndSharedFrequencyScale(boolean legacy, @TempDir Path temp) throws IOException {
        var snapshot = reference();
        var blocks = new TreeMap<>(snapshot.blocks());
        setWord(blocks, 2, 38, 170);
        var mapper = new ObjectMapper();
        var catalog = mapper.readTree(Path.of("DspLib-408.json").toFile());
        var read = (ObjectNode) catalog.at("/parameters/crossover/read");
        if (legacy) read.remove("full_input_read_map");
        var ina = (ObjectNode) read.at(legacy ? "/input_observations/InA" : "/full_input_read_map/inputs/InA");
        ((ObjectNode) ina.path("high_pass_frequency")).put("offset_dec", 43);
        ina.remove(legacy ? "high_pass_slope_or_mode" : "high_pass_mode");
        ((ObjectNode) catalog.at("/value_models/peq_frequency")).put("reference_hz", 1250);
        Path custom = temp.resolve("ordinary.json");
        mapper.writeValue(custom.toFile(), catalog);

        String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), blocks), custom);

        assertTrue(report.contains("| InA | High-pass | 1.25 kHz | unknown | -- | 0x00AA | -- | "
                + "0x02+0x26/2 | unknown |"), report);
    }

    @Test void otherOrdinaryFirmwareDoesNotInheritV0104Readback() throws IOException {
        var snapshot = new Snapshot(new DeviceIdentity("DSP408", "DSP408 V0103", 0x1C), reference().blocks());

        String report = SnapshotAnalysis.decode(snapshot);

        assertFalse(report.contains("## Channel links"), report);
        assertFalse(report.contains("Input PEQ global bypass"), report);
        assertFalse(report.contains("## Matrix routing and gain"), report);
        assertFalse(report.contains("## Crossover"), report);
        assertTrue(report.contains("Raw block overview"), report);
    }

    @Test void explicitCatalogMustMatchTheFirmwareAndStayInsideTheFinalBlock(@TempDir Path temp) throws IOException {
        assertThrows(IOException.class, () -> SnapshotAnalysis.decode(reference(), Path.of("DspLib-408-fir.json")));

        var mapper = new ObjectMapper();
        var catalog = mapper.readTree(Path.of("DspLib-408.json").toFile());
        var geq = (ObjectNode) catalog.at("/parameters/geq_input/read/bypass");
        geq.put("offset_dec", 53);
        Path custom = temp.resolve("ordinary.json");
        mapper.writeValue(custom.toFile(), catalog);

        var failure = assertThrows(IOException.class, () -> SnapshotAnalysis.decode(reference(), custom));
        assertTrue(failure.getMessage().contains("block 1C payload offset 53"), failure::getMessage);
    }

    private static Snapshot reference() {
        var blocks = new TreeMap<Integer, ProxyResponse>();
        for (int index = 0; index <= 0x1C; index++) {
            int dataLength = index == 0x1C ? 48 : 50;
            byte[] payload = new byte[dataLength + 5];
            payload[0] = 1;
            payload[2] = (byte) (dataLength + 2);
            payload[3] = 0x24;
            payload[4] = (byte) index;
            blocks.put(index, response(payload));
        }
        setWord(blocks, 0x03, 4, 0x0003);
        setWord(blocks, 0x17, 48, 0x80A0);
        setWord(blocks, 0x1C, 12, 0x00FF); // Independently bypass all eight InA bands.
        setWord(blocks, 0x1C, 40, 0x0002);
        setWord(blocks, 0x1C, 42, 0x000A);
        setWord(blocks, 0x1C, 44, 0x0081);
        setWord(blocks, 0x1C, 46, 0x0004);
        return new Snapshot(new DeviceIdentity("DSP408", "DSP408 V0104", 0x1C), blocks);
    }

    private static void setWord(TreeMap<Integer, ProxyResponse> blocks, int block, int offset, int word) {
        byte[] payload = blocks.get(block).payload();
        payload[5 + offset] = (byte) word;
        payload[6 + offset] = (byte) (word >>> 8);
        blocks.put(block, response(payload));
    }

    private static ProxyResponse response(byte[] payload) {
        return new ProxyResponse(DspFrameCodec.encode(payload), payload, true);
    }
}
