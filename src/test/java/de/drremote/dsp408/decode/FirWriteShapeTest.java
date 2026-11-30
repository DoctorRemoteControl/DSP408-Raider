package de.drremote.dsp408.decode;

import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class FirWriteShapeTest {
    private final WriteDecodeService fir = decoder("DspLib-408-fir.json");
    private final WriteDecodeService classic = decoder("DspLib-408.json");

    FirWriteShapeTest() throws IOException {}

    private static WriteDecodeService decoder(String name) throws IOException {
        return new WriteDecodeService(DspLibLookup.load(Path.of(name)));
    }

    private static WriteDecodeResult decode(WriteDecodeService decoder, byte[] payload) {
        return decoder.decode(new SniffedFrame("PC_TO_DSP", DspFrameCodec.encode(payload), payload,
                null, payload.length, true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"00070a4b0403031f003f000800", "0007034c0b01", "0007094e000001003f800000",
            "0007034f0101", "00070a5b046669722020202020"})
    void firCommandsRequireTheFirCatalogAndTheCompleteCapturedShape(String hex) {
        byte[] payload = HexFormat.of().parseHex(hex);
        assertTrue(decode(fir, payload).matched());
        assertFalse(decode(classic, payload).matched());
        for (int size : new int[]{4, payload.length - 1, payload.length + 1}) {
            byte[] malformed = Arrays.copyOf(payload, size);
            malformed[2] = (byte) (size - 3);
            assertFalse(decode(fir, malformed).matched());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {0x20, 0x21, 0x26, 0x33, 0x36, 0x3a, 0x3d, 0x3e, 0x41, 0x48})
    void aShortChecksumValidCaptureDoesNotInterruptTheReport(int command) {
        assertFalse(decode(fir, new byte[]{0, 5, 1, (byte) command}).matched());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0006053300", "0006034c0001", "0006034c0402", "00060a4b0400032d013f000800",
            "00060a4b0400032c013f001900", "00060a5b0c2020202020202020", "0006094e000101003f800000",
            "0006094e000000003f800000", "0006094e0c0001003f800000", "0006094e000000023f800000"})
    void impossibleFirFieldsAndTransferFragmentsRemainUnknown(String hex) {
        assertFalse(decode(fir, HexFormat.of().parseHex(hex)).matched());
    }

    @Test
    void identifiesFactoryAndUserPresetBoundsFromTheSelectedFirmware() {
        for (int command : new int[]{0x20, 0x21}) {
            byte[] slot = {0, 7, 2, (byte) command, 19};
            assertTrue(decode(fir, slot).matched());
            slot[4] = 20;
            assertFalse(decode(fir, slot).matched());
            assertTrue(decode(classic, slot).matched());
            slot[4] = 0;
            assertEquals(command == 0x20, decode(fir, slot).matched());
            assertEquals(command == 0x20, decode(classic, slot).matched());
        }
    }

    @Test
    void completeAndFinalCoefficientChunksMatchTheirOwnTotal() {
        byte[] chunk = new byte[56];
        chunk[1] = 42;
        chunk[2] = 53;
        chunk[3] = 0x4e;
        chunk[4] = 11;
        chunk[7] = 2; // 512 taps
        assertTrue(decode(fir, chunk).matched());
        byte[] last = Arrays.copyOf(chunk, 40);
        last[2] = 37;
        last[5] = 42;
        assertTrue(decode(fir, last).matched());
        last[5] = 41;
        assertFalse(decode(fir, last).matched());
    }
}
