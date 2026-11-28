package de.drremote.dsp408.validate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Fir408TransferLibraryTest {
    private static final HexFormat SPACED_HEX = HexFormat.ofDelimiter(" ").withUpperCase();

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void descendingUploadsReadBackThePreviousPrefixAndCurrentTail(String library) throws IOException {
        JsonNode fir = new ObjectMapper().readTree(Path.of(library).toFile()).at("/parameters/fir_chunk_read");
        JsonNode center = fir.path("dspd_center_impulse_upload_and_sweep");
        JsonNode small = fir.path("dspd_small_ramp_upload_and_sweep");
        JsonNode trace = coefficientTrace();
        int[] centerUpload = uploadedWords(trace.at("/center/uploads"));
        int[] smallUpload = uploadedWords(trace.at("/small/uploads"));
        int[] centerReadback = readbackWords(trace.at("/center/readbacks"), 61);
        int[] smallReadback = readbackWords(trace.at("/small/readbacks"), 40);
        assertEquals(0xBAB38996, centerReadback[255]);
        assertEquals(0x3F800000, smallReadback[255]);
        assertEquals(0x398637BD, smallUpload[255]);
        int centerMatches = 0;
        for (int tap = 0; tap < 512; tap++) {
            assertTrue(centerReadback[tap] != -1, "available center word at tap " + tap);
            if (centerReadback[tap] == centerUpload[tap]) {
                centerMatches++;
            }
            assertEquals(tap < 504 ? centerUpload[tap] : smallUpload[tap], smallReadback[tap], "tap " + tap);
        }
        assertEquals(8, centerMatches);
        for (int tap = 512; tap < centerReadback.length; tap++) {
            assertEquals(-1, centerReadback[tap]);
        }
        for (int tap = 512; tap < smallReadback.length; tap++) {
            assertEquals(-1, smallReadback[tap]);
        }
        assertEquals(39, center.at("/low_sweep_0_to_60/result_counts/data").asInt());
        assertEquals(1, center.at("/low_sweep_0_to_60/result_counts/partial_data").asInt());
        JsonNode comparison = small.path("captured_wire_word_comparison");
        assertEquals(504, comparison.path("prefix_matches_previous_upload").asInt());
        assertEquals(8, comparison.path("matching_coefficients").asInt());
        int[] strongFirstReadback = readbackWords(trace.at("/strong/readbacks"), 16);
        assertArrayEquals(Arrays.copyOf(smallUpload, 16 * 13), strongFirstReadback);
        assertEquals(strongFirstReadback.length, comparison.path("following_strong_ramp_prefix_matches_this_upload").asInt());
        int[] strongUpload = uploadedWords(trace.at("/strong/uploads"));
        int strongMatches = 0;
        for (int tap = 0; tap < strongFirstReadback.length; tap++) {
            if (strongFirstReadback[tap] == strongUpload[tap]) {
                strongMatches++;
            }
        }
        assertEquals(0, strongMatches);
        assertEquals(strongMatches,
                comparison.path("following_strong_ramp_prefix_matches_current_upload").asInt(-1));
    }

    private static JsonNode coefficientTrace() throws IOException {
        try (var fixture = Fir408TransferLibraryTest.class.getResourceAsStream("/fixtures/fir408-coefficient-payloads.json")) {
            assertNotNull(fixture);
            return new ObjectMapper().readTree(fixture);
        }
    }

    private static int[] uploadedWords(JsonNode uploads) {
        int[] words = new int[512];
        int expectedChunk = 42;
        assertEquals(43, uploads.size());
        for (JsonNode row : uploads) {
            assertEquals("01 00 01 01", row.path("ack").asText());
            byte[] payload = SPACED_HEX.parseHex(row.path("payload").asText());
            assertEquals(0x4E, payload[3]);
            assertEquals(expectedChunk--, Byte.toUnsignedInt(payload[5]));
            assertEquals(512, Short.toUnsignedInt(ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getShort(6)));
            ByteBuffer coefficients = ByteBuffer.wrap(payload, 8, payload.length - 8).order(ByteOrder.BIG_ENDIAN);
            int tap = Byte.toUnsignedInt(payload[5]) * 12;
            assertEquals(Math.min(12, words.length - tap) * Integer.BYTES, coefficients.remaining());
            while (coefficients.hasRemaining()) {
                words[tap++] = coefficients.getInt();
            }
        }
        assertEquals(-1, expectedChunk);
        return words;
    }

    private static int[] readbackWords(JsonNode responses, int windows) {
        assertEquals(windows, responses.size());
        int[] words = new int[windows * 13];
        for (int window = 0; window < windows; window++) {
            byte[] payload = SPACED_HEX.parseHex(responses.get(window).asText());
            assertEquals("01 00 38 56 00 00 %02X".formatted(window), SPACED_HEX.formatHex(payload, 0, 7));
            assertEquals(59, payload.length);
            ByteBuffer coefficients = ByteBuffer.wrap(payload, 7, 52).order(ByteOrder.LITTLE_ENDIAN);
            for (int slot = 0; slot < 13; slot++) {
                words[window * 13 + slot] = coefficients.getInt();
            }
        }
        return words;
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void editorTransferStartsWithTheNameAndEndsInputUploadsWithActivation(String library) throws IOException {
        JsonNode sequence = new ObjectMapper().readTree(Path.of(library).toFile())
                .at("/parameters/external_fir_upload/write/editor_sequence");
        assertTrue(sequence.isObject());
        assertEquals("ascending", sequence.path("chunk_index_order").asText());

        try (var input = Fir408TransferLibraryTest.class.getResourceAsStream("/fixtures/fir408-transfer-headers.hex")) {
            assertNotNull(input);
            var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.US_ASCII));
            List<String> capture = reader.lines().filter(line -> !line.startsWith("#")).toList();
            List<byte[]> inputTransfer = transfer(capture, "InB");
            List<byte[]> outputTransfer = transfer(capture, "Out1");
            assertChunks(sequence, inputTransfer, 1);
            assertChunks(sequence, outputTransfer, 4);
            assertEquals(45, inputTransfer.size());
            assertEquals(44, outputTransfer.size());
            assertEquals(Integer.decode(sequence.at("/after_chunks_inputs/command").asText()),
                    inputTransfer.getLast()[3]);
            assertEquals(1, inputTransfer.getLast()[4]);
            assertEquals(sequence.at("/after_chunks_inputs/bypass").asInt(-1), inputTransfer.getLast()[5]);
            assertTrue(sequence.path("after_chunks_outputs").isNull());
        }
    }

    private static void assertChunks(JsonNode sequence, List<byte[]> packets, int channel) {
        assertEquals(Integer.decode(sequence.path("before_chunks").asText()), packets.getFirst()[3]);
        assertEquals(channel, packets.getFirst()[4]);
        int chunkCommand = Integer.decode(sequence.path("chunks").asText());
        for (int index = 0; index < 43; index++) {
            byte[] header = packets.get(1 + index);
            assertEquals(chunkCommand, header[3]);
            assertEquals(channel, header[4]);
            assertEquals(index, header[5]);
            assertEquals(index == 42 ? 0x25 : 0x35, header[2]);
            assertEquals(512, Byte.toUnsignedInt(header[6]) | (Byte.toUnsignedInt(header[7]) << 8));
        }
    }

    private static List<byte[]> transfer(List<String> capture, String channel) {
        String prefix = channel + " ";
        return capture.stream().filter(line -> line.startsWith(prefix))
                .map(line -> SPACED_HEX.parseHex(line.substring(prefix.length())))
                .toList();
    }
}
