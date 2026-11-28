package de.drremote.dsp408.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class Dsp408SnapshotGeometryCliTest {
    private static final String V0104 = "DSP408 V0104";

    @TempDir Path temp;
    private final ObjectMapper mapper = new ObjectMapper();
    private final DspRaiderCli cli = new DspRaiderCli((a, b, c, d, e) -> {
        throw new AssertionError("Opened a device session during offline analysis");
    });
    private Path request;

    @BeforeEach void writeChangeRequest() throws IOException {
        request = temp.resolve("changes.json");
        Files.writeString(request, """
                {"device_version":"DSP408 V0104","changes":[{"channel":"Out8","parameter":"delay","value":20}]}
                """);
    }

    @ParameterizedTest
    @ValueSource(strings = {"plan", "decode"})
    void acceptsCompleteGeometryAndSnapshotsMissingAWholeBlock(String command) throws IOException {
        ObjectNode snapshot = snapshot(V0104);
        String expected = command.equals("plan")
                ? "Out8 Delay [READY]: 0.000 ms -> 20.000 ms"
                : "block 0x1C: 48 data bytes";
        assertTrue(run(command, snapshot, 0).contains(expected));

        ((ArrayNode) snapshot.path("blocks")).remove(7);
        String partial = run(command, snapshot, 0);
        assertTrue(partial.contains(expected), partial);
        assertFalse(partial.contains("block 0x07:"), partial);
    }

    @Test void planningIsBlockedWhenTheRequiredFinalBlockIsAbsent() throws IOException {
        ObjectNode snapshot = snapshot(V0104);
        ((ArrayNode) snapshot.path("blocks")).remove(0x1C);
        String report = run("plan", snapshot, 0);
        assertTrue(report.contains("Out8 Delay [BLOCKED]"), report);
        String decoded = run("decode", snapshot, 0);
        assertFalse(decoded.contains("block 0x1C:"), decoded);
    }

    @ParameterizedTest
    @CsvSource({
            "plan, 0x1C, 12", "decode, 0x1C, 12",
            "plan, 0x1C, 50", "decode, 0x1C, 50",
            "plan, 0x0D, 49", "decode, 0x0D, 49",
            "plan, 0x1D, 48", "decode, 0x1D, 48",
            "apply, 0x1C, 12", "apply, 0x1D, 48"
    })
    void rejectsInvalidPresentBlocksEvenWithValidWireChecksums(String command, int index, int size)
            throws IOException {
        ObjectNode snapshot = snapshot(V0104);
        var blocks = (ArrayNode) snapshot.path("blocks");
        if (index == blocks.size()) {
            blocks.add(block(index, size));
        } else {
            blocks.set(index, block(index, size));
        }
        String failure = run(command, snapshot, 1);
        assertTrue(failure.contains("0x%02X".formatted(index)), failure);
    }

    @Test void unknownFirmwareCanStillBeInspectedAsRawBlocks() throws IOException {
        ObjectNode snapshot = snapshot("DSP408 V0105");
        var blocks = (ArrayNode) snapshot.path("blocks");
        blocks.set(0x1C, block(0x1C, 12));
        blocks.add(block(0x1D, 48));
        String report = run("decode", snapshot, 0);
        assertTrue(report.contains("block 0x1C: 12 data bytes"), report);
        assertTrue(report.contains("block 0x1D: 48 data bytes"), report);
    }

    private ObjectNode snapshot(String version) {
        ObjectNode snapshot = mapper.createObjectNode().put("ok", true);
        ObjectNode handshake = snapshot.putObject("handshake");
        handshake.set("init", frame(new byte[]{1, 0, 1, 0x10}));
        byte[] ascii = version.getBytes(StandardCharsets.US_ASCII);
        byte[] identity = new byte[4 + ascii.length];
        identity[0] = 1;
        identity[2] = (byte) (identity.length - 3);
        identity[3] = 0x13;
        System.arraycopy(ascii, 0, identity, 4, ascii.length);
        handshake.set("device", frame(identity));
        handshake.set("system", frame(new byte[]{1, 0, 1, 0x2C}));
        ArrayNode blocks = snapshot.putArray("blocks");
        for (int index = 0; index <= 0x1C; index++) {
            blocks.add(block(index, index == 0x1C ? 48 : 50));
        }
        return snapshot;
    }

    private ObjectNode block(int index, int size) {
        byte[] payload = new byte[5 + size];
        payload[0] = 1;
        payload[2] = (byte) (payload.length - 3);
        payload[3] = 0x24;
        payload[4] = (byte) index;
        return frame(payload).put("block", "0x%02X".formatted(index));
    }

    private ObjectNode frame(byte[] payload) {
        return mapper.createObjectNode().put("payload_hex", Hex.bytes(payload))
                .put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
    }

    private String run(String command, ObjectNode snapshot, int expectedCode) throws IOException {
        Path input = temp.resolve("snapshot.json");
        mapper.writeValue(input.toFile(), snapshot);
        var args = new ArrayList<>(List.of(command, "--in", input.toString()));
        if (!command.equals("decode")) args.addAll(List.of("--changes", request.toString()));
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        int code = cli.run(args.toArray(String[]::new), new PrintStream(output), new PrintStream(errors));
        assertEquals(expectedCode, code, () -> output.toString(StandardCharsets.UTF_8)
                + errors.toString(StandardCharsets.UTF_8));
        return (code == 0 ? output : errors).toString(StandardCharsets.UTF_8);
    }
}
