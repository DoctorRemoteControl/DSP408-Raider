package de.drremote.dsp408.usb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.dump.DumpFailedException;
import de.drremote.dsp408.dump.ReadOnlySnapshotReader;
import de.drremote.dsp408.protocol.DecodedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.snapshot.Snapshot;
import de.drremote.dsp408.snapshot.SnapshotAnalysis;
import de.drremote.dsp408.snapshot.SnapshotFiles;
import de.drremote.dsp408.usb.hid.DspUsbTransport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class UsbDspSessionTest {
    private static final byte[] OUT8_GAIN = {0, 1, 4, 0x34, 0x0B, 0x13, 1};

    @Test
    void matchesTheCommandAndBlockIndexAndClosesTheTransport() throws Exception {
        var transport = new StubTransport();
        try (var session = new UsbDspSession(Optional.of("/dev/example-dsp"), selector -> {
            assertEquals(Optional.of("/dev/example-dsp"), selector);
            return transport;
        })) {
            session.ensureSession();
            assertEquals(0x10, session.handshakeInit().command());
            assertEquals(0x13, session.deviceInfo().command());
            var block = session.readBlock(4);
            assertEquals(4, block.readBlockIndex());
            assertEquals(1, block.payload()[0]);
            assertEquals(List.of(0x10, 0x13, 0x27), transport.sent);
        }
        assertTrue(transport.closed);
    }

    @Test
    void sendsOut8GainThroughTheExplicitWritePathAndReturnsTheDspAck() throws Exception {
        var transport = new StubTransport();
        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            session.deviceInfo();
            var ack = session.sendPayload(OUT8_GAIN, 1, true, "apply_Out8_GAIN");
            assertArrayEquals(new byte[]{1, 0, 1, 1}, ack.payload());
            assertEquals(List.of(0x10, 0x13), transport.sent);
            assertArrayEquals(OUT8_GAIN, transport.gainPayload);
        }
    }

    @Test
    void refusesWritesWithoutStrictAckMatchingBeforeOpeningTheTransport() {
        try (var session = new UsbDspSession(Optional.empty(), selector -> {
            throw new AssertionError("Unsupported write opened the USB transport");
        })) {
            assertThrows(IOException.class, () -> session.sendPayload(OUT8_GAIN, 1, false, "write"));
            assertThrows(IOException.class, () -> session.sendPayload(OUT8_GAIN, null, true, "write"));
            assertThrows(IOException.class, () -> session.sendPayload(OUT8_GAIN, 0x34, true, "write"));
        }
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010,4x4MINI", "4x4MINIPRO V010,4x4MINIPRO"})
    void dumpsEveryMiniConfigurationBlockAndKeepsTheRawBytes(String firmware, String profile) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var document = new ObjectMapper().readTree(dump.toJson());
            var snapshot = SnapshotFiles.read(document);

            assertEquals(profile, snapshot.identity().profile());
            assertEquals(firmware, snapshot.identity().version());
            assertEquals(IntStream.range(0, 10).boxed().toList(), transport.blocks);
            assertArrayEquals(transport.configuration, snapshot.data());
            assertTrue(SnapshotAnalysis.decode(snapshot).contains("block 0x09: 30 data bytes"));
            ((ObjectNode) document).put("device_profile", "UNKNOWN");
            assertArrayEquals(transport.configuration, SnapshotFiles.read(document).data());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void decodesSyntheticMiniControlsFromTheObservedWordLocations(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] inputGains = {0, 80, 81, 280};
        int[] outputGains = {400, 79, 81, 401};
        int[] outputPhases = {0x0100, 0, 0x8000, 0x0002};
        int[] outputDelays = {48, 1, 96, 32641};
        for (int channel = 0; channel < 4; channel++) {
            int input = 34 + 24 * channel;
            buffer.putShort(input, (short) inputGains[channel]);
            buffer.putShort(input + 2, (short) (channel % 2));
            int output = 178 + 74 * channel;
            buffer.putShort(output, (short) outputGains[channel]);
            buffer.putShort(output + 2, (short) outputPhases[channel]);
            buffer.putShort(output + 4, (short) outputDelays[channel]);
        }
        buffer.putShort(408, (short) 0x0086);
        buffer.putShort(410, (short) 0x0209);

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var snapshot = SnapshotFiles.read(new ObjectMapper().readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertTrue(report.contains("| InA | -60.0 dB | OFF | normal | — |"), report);
            assertTrue(report.contains("| InB | -20.0 dB | ON | inverted | — |"), report);
            assertTrue(report.contains("| InC | -19.9 dB | ON | normal | — |"), report);
            assertTrue(report.contains("| InD | 0.0 dB | OFF | inverted | — |"), report);
            assertTrue(report.contains("| Out1 | 12.0 dB | ON | inverted | 1.000 ms |"), report);
            assertTrue(report.contains("| Out2 | -20.5 dB | OFF | normal | 0.021 ms |"), report);
            assertTrue(report.contains("| Out3 | -19.9 dB | OFF | inverted | 2.000 ms |"), report);
            assertTrue(report.contains("| Out4 | unknown | ON | inverted | unknown |"), report);

            var partialBlocks = new TreeMap<>(snapshot.blocks());
            partialBlocks.remove(5);
            String partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), partialBlocks));
            assertTrue(partial.contains("| Out2 | unknown | OFF | unknown | unknown |"), partial);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void decodesMiniChannelNamesAndPhysicalRouting(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        String[] inputNames = {"Mix-left", " A\"\\B123", "A|<B>&**", "\0\0\0\0\0\0\0\0"};
        byte[][] outputNames = {
                "Front-L1".getBytes(StandardCharsets.US_ASCII),
                "Late    ".getBytes(StandardCharsets.US_ASCII),
                {'F', 'i', 'l', 'l', 0, 'L', 'e', 'f'},
                {'D', (byte) 0xe9, 0x1b, '\r', 'L', 'R', '0', '4'}
        };
        int[] routes = {0xA001, 0x100A, 0x2000, 0xF006};
        for (int channel = 0; channel < 4; channel++) {
            buffer.put(16 + 24 * channel, inputNames[channel].getBytes(StandardCharsets.US_ASCII));
            buffer.put(112 + 74 * channel, outputNames[channel]);
            buffer.putShort(120 + 74 * channel, (short) routes[channel]);
        }

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var snapshot = SnapshotFiles.read(new ObjectMapper().readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertTrue(report.contains("""
                    ## Channel names

                    | Channel | Name |
                    | --- | --- |
                    | InA | Mix-left |
                    | InB | &#32;A"&#92;B123 |
                    | InC | A&#124;&#60;B&#62;&#38;&#42;&#42; |
                    | InD |  |
                    | Out1 | Front-L1 |
                    | Out2 | Late&#32;&#32;&#32;&#32; |
                    | Out3 | Fill |
                    | Out4 | D???LR04 |
                    """), report);
            assertTrue(report.contains("""
                    ## Routing

                    | Output | InA | InB | InC | InD |
                    | --- | --- | --- | --- | --- |
                    | Out1 | ON | OFF | OFF | OFF |
                    | Out2 | OFF | ON | OFF | ON |
                    | Out3 | OFF | OFF | OFF | OFF |
                    | Out4 | OFF | ON | ON | OFF |
                    """), report);

            var partialBlocks = new TreeMap<>(snapshot.blocks());
            partialBlocks.remove(3);
            String partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), partialBlocks));
            assertTrue(partial.contains("| Out2 | unknown |\n"), partial);
            assertTrue(partial.contains("| Out2 | unknown | unknown | unknown | unknown |\n"), partial);
            assertTrue(partial.contains("| Out1 | Front-L1 |"), partial);
            assertTrue(partial.contains("| Out1 | ON | OFF | OFF | OFF |"), partial);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void decodesMiniOutputCrossoverAndDistinguishesMissingFields(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] highPassFrequencies = {0, 170, 300, 301};
        int[] lowPassFrequencies = {300, 100, 210, 65535};
        int[] highPassModes = {0, 3, 11, 8};
        int[] lowPassModes = {1, 5, 10, 255};
        for (int output = 0; output < 4; output++) {
            int address = 122 + 74 * output;
            buffer.putShort(address, (short) highPassFrequencies[output]);
            buffer.putShort(address + 2, (short) lowPassFrequencies[output]);
            buffer.put(address + 4, (byte) highPassModes[output]);
            buffer.put(address + 5, (byte) lowPassModes[output]);
        }

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var snapshot = SnapshotFiles.read(new ObjectMapper().readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertTrue(report.contains("""
                    ## Crossover

                    | Channel | Filter | Frequency | State | Slope | Raw frequency | Raw mode |
                    | --- | --- | --- | --- | --- | --- | --- |
                    | Out1 | High-pass | 19.7 Hz | bypass | -- | 0x0000 | 0x00 |
                    | Out1 | Low-pass | 20.16 kHz | active | BW -6 | 0x012C | 0x01 |
                    | Out2 | High-pass | 1.00 kHz | active | BW -12 | 0x00AA | 0x03 |
                    | Out2 | Low-pass | 198.4 Hz | active | LR -12 | 0x0064 | 0x05 |
                    | Out3 | High-pass | 20.16 kHz | unknown | -- | 0x012C | 0x0B |
                    | Out3 | Low-pass | 2.52 kHz | active | LR -24 | 0x00D2 | 0x0A |
                    | Out4 | High-pass | unknown | active | BW -24 | 0x012D | 0x08 |
                    | Out4 | Low-pass | unknown | unknown | -- | 0xFFFF | 0xFF |
                    """), report);
            assertFalse(report.contains("| InA | High-pass |"), report);

            var withoutFrequencies = new TreeMap<>(snapshot.blocks());
            withoutFrequencies.remove(3);
            String partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), withoutFrequencies));
            assertTrue(partial.contains("| Out2 | High-pass | unknown | active | BW -12 | -- | 0x03 |"), partial);
            assertTrue(partial.contains("| Out2 | Low-pass | unknown | active | LR -12 | -- | 0x05 |"), partial);

            var withoutModes = new TreeMap<>(snapshot.blocks());
            withoutModes.remove(4);
            partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), withoutModes));
            assertTrue(partial.contains("| Out2 | High-pass | 1.00 kHz | unknown | -- | 0x00AA | -- |"), partial);
            assertTrue(partial.contains("| Out2 | Low-pass | 198.4 Hz | unknown | -- | 0x0064 | -- |"), partial);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void decodesSevenMiniOutputPeqBandsWithIndependentBypassStates(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] bandMasks = {0xFF08, 0x0082, 0x8000, 0x0041};
        for (int output = 0; output < 4; output++) {
            buffer.putShort(412 + 2 * output, (short) bandMasks[output]);
            for (int band = 0; band < 7; band++) {
                int ordinal = output * 7 + band;
                int address = 128 + 74 * output + 6 * band;
                buffer.putShort(address, (short) (100 + ordinal));
                buffer.putShort(address + 2, (short) (170 + ordinal));
                buffer.put(address + 4, (byte) ordinal);
                buffer.put(address + 5, (byte) (ordinal % 3));
            }
        }
        buffer.putShort(428, (short) 0xC00A);

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var snapshot = SnapshotFiles.read(new ObjectMapper().readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertTrue(report.contains("""
                    ## Parametric EQ

                    | Channel | Band | Gain | Frequency | Q | Type | Band state | Raw gain | Raw frequency | Raw Q | Raw type | Band mask |
                    """), report);
            long rows = report.lines().filter(line -> line.matches("\\| Out[1-4] \\| PEQ[1-7] \\| .*")).count();
            assertEquals(28, rows, report);
            assertFalse(report.contains("| Out1 | PEQ8 |"), report);
            assertFalse(report.contains("| InA | PEQ1 |"), report);
            assertTrue(report.contains("| bypass | 0x0067 | 0x00AD | 0x03 | 0x00 | 0xFF08 |"), report);
            assertTrue(report.contains("| active | 0x006B | 0x00B1 | 0x07 | 0x01 | 0x0082 |"), report);
            assertTrue(report.contains("| bypass | 0x007F | 0x00C5 | 0x1B | 0x00 | 0x0041 |"), report);
            assertTrue(report.contains("""
                    ## Global PEQ bypass

                    | Channel | State | Bank mask |
                    | --- | --- | --- |
                    | Out1 | active | 0xC00A |
                    | Out2 | bypass | 0xC00A |
                    | Out3 | active | 0xC00A |
                    | Out4 | bypass | 0xC00A |
                    """), report);

            var missingBandTail = new TreeMap<>(snapshot.blocks());
            missingBandTail.remove(3);
            String partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), missingBandTail));
            assertTrue(partial.contains("| unknown | unknown | bypass | 0x0067 | 0x00AD | -- | -- | 0xFF08 |"), partial);

            var missingMasks = new TreeMap<>(snapshot.blocks());
            missingMasks.remove(8);
            partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), missingMasks));
            assertTrue(partial.contains("| unknown | 0x0067 | 0x00AD | 0x03 | 0x00 | -- |"), partial);
            assertTrue(partial.contains("| Out4 | unknown | -- |"), partial);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void usesTheMiniEditorPeqScalesAndKeepsUnknownRawValues(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] gains = {0, 240, 241, 120, 65535, 239, 1, 100, 200, 180};
        int[] frequencies = {0, 300, 301, 170, 65535, 100, 290, 0, 170, 300};
        int[] qSelectors = {0, 16, 20, 21, 35, 61, 62, 100, 101, 255};
        int[] types = {0, 1, 2, 3, 4, 5, 6, 7, 255, 0};
        for (int ordinal = 0; ordinal < qSelectors.length; ordinal++) {
            int address = 128 + 74 * (ordinal / 7) + 6 * (ordinal % 7);
            buffer.putShort(address, (short) gains[ordinal]);
            buffer.putShort(address + 2, (short) frequencies[ordinal]);
            buffer.put(address + 4, (byte) qSelectors[ordinal]);
            buffer.put(address + 5, (byte) types[ordinal]);
        }

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var snapshot = SnapshotFiles.read(new ObjectMapper().readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertTrue(report.contains("| Out1 | PEQ1 | -12.0 dB | 19.7 Hz | 0.40 | peak |"), report);
            assertTrue(report.contains("| Out1 | PEQ2 | 12.0 dB | 20.16 kHz | 1.00 | low-shelf |"), report);
            assertTrue(report.contains("| Out1 | PEQ3 | unknown | unknown | 1.26 | high-shelf |"), report);
            assertTrue(report.contains("| Out1 | PEQ4 | 0.0 dB | 1.00 kHz | 1.30 | lp12 |"), report);
            assertTrue(report.contains("| Out1 | PEQ5 | unknown | unknown | 3.00 | hp12 |"), report);
            assertTrue(report.contains("| Out1 | PEQ6 | 11.9 dB | 198.4 Hz | 13.50 | allpass1 |"), report);
            assertTrue(report.contains("| Out1 | PEQ7 | -11.9 dB | 16.00 kHz | 14.00 | allpass2 |"), report);
            assertTrue(report.contains("| Out2 | PEQ1 | -2.0 dB | 19.7 Hz | 128.00 | unknown |"), report);
            assertTrue(report.contains("| Out2 | PEQ2 | 8.0 dB | 1.00 kHz | unknown | unknown |"), report);
            assertTrue(report.contains("| Out2 | PEQ3 | 6.0 dB | 20.16 kHz | unknown | peak |"), report);
            assertTrue(report.contains("| 0x00F1 | 0x012D | 0x14 | 0x02 |"), report);
            assertTrue(report.contains("| 0x00C8 | 0x00AA | 0x65 | 0xFF |"), report);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void decodesMiniGatesAndCompressorsAcrossConfigurationBlocks(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] gateAttacks = {0, 998, 999, 324};
        int[] gateReleases = {0, 2999, 3000, 657};
        int[] gateHolds = {0, 998, 999, 783};
        int[] gateThresholds = {0, 1, 180, 181};
        int[] compressorAttacks = {0, 124, 998, 65535};
        int[] compressorReleases = {0, 433, 2999, 3000};
        int[] compressorThresholds = {140, 0, 220, 221};
        int[] ratios = {0, 5, 15, 255};
        int[] knees = {0, 6, 12, 255};
        for (int channel = 0; channel < 4; channel++) {
            int gate = 26 + 24 * channel;
            buffer.putShort(gate, (short) gateAttacks[channel]);
            buffer.putShort(gate + 2, (short) gateReleases[channel]);
            buffer.putShort(gate + 4, (short) gateHolds[channel]);
            buffer.putShort(gate + 6, (short) gateThresholds[channel]);

            int compressor = 170 + 74 * channel;
            buffer.put(compressor, (byte) ratios[channel]);
            buffer.put(compressor + 1, (byte) knees[channel]);
            buffer.putShort(compressor + 2, (short) compressorAttacks[channel]);
            buffer.putShort(compressor + 4, (short) compressorReleases[channel]);
            buffer.putShort(compressor + 6, (short) compressorThresholds[channel]);
        }

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = new ReadOnlySnapshotReader().dump(session, null);
            var snapshot = SnapshotFiles.read(new ObjectMapper().readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertEquals(4, report.lines().filter(line -> line.contains(" | Gate | ")).count(), report);
            assertEquals(4, report.lines().filter(line -> line.contains(" | Compressor | ")).count(), report);
            assertFalse(report.contains(" | Limiter | "), report);
            assertTrue(report.contains("""
                    ## Dynamics

                    | Channel | Processor | Threshold | Attack | Release | Hold | Knee | Ratio | State |
                    | --- | --- | --- | --- | --- | --- | --- | --- | --- |
                    | InA | Gate | -90.0 dB (raw 0) | 1 ms (raw 0) | 1 ms (raw 0) | 1 ms (raw 0) | -- | -- | disabled |
                    | InB | Gate | -89.5 dB (raw 1) | 999 ms (raw 998) | 3000 ms (raw 2999) | 999 ms (raw 998) | -- | -- | active |
                    | InC | Gate | 0.0 dB (raw 180) | unknown (raw 999) | unknown (raw 3000) | unknown (raw 999) | -- | -- | active |
                    | InD | Gate | unknown (raw 181) | 325 ms (raw 324) | 658 ms (raw 657) | 784 ms (raw 783) | -- | -- | unknown |
                    | Out1 | Compressor | -20.0 dB (raw 140) | 1 ms (raw 0) | 1 ms (raw 0) | -- | 0 dB (raw 0) | 1:1.0 (raw 0) | disabled |
                    | Out2 | Compressor | -90.0 dB (raw 0) | 125 ms (raw 124) | 434 ms (raw 433) | -- | 6 dB (raw 6) | 1:2.0 (raw 5) | active |
                    | Out3 | Compressor | 20.0 dB (raw 220) | 999 ms (raw 998) | 3000 ms (raw 2999) | -- | 12 dB (raw 12) | Limit (raw 15) | active |
                    | Out4 | Compressor | unknown (raw 221) | unknown (raw 65535) | unknown (raw 3000) | -- | unknown (raw 255) | unknown (raw 255) | unknown |
                    """), report);

            var missingGateTail = new TreeMap<>(snapshot.blocks());
            missingGateTail.remove(2);
            String partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), missingGateTail));
            String inD = partial.lines().filter(line -> line.startsWith("| InD | Gate |")).findFirst().orElseThrow();
            assertTrue(inD.startsWith("| InD | Gate | unknown | "), partial);
            assertTrue(inD.endsWith(" (raw 324) | unknown | unknown | -- | -- | unknown |"), partial);

            var missingCompressorThreshold = new TreeMap<>(snapshot.blocks());
            missingCompressorThreshold.remove(5);
            partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), missingCompressorThreshold));
            String out2 = partial.lines().filter(line -> line.startsWith("| Out2 | Compressor |")).findFirst().orElseThrow();
            assertTrue(out2.startsWith("| Out2 | Compressor | unknown | "), partial);
            assertTrue(out2.contains(" (raw 124) | "), partial);
            assertTrue(out2.contains(" (raw 433) | "), partial);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void readsStoredMiniTestToneAcrossAllSourcesAndMissingBlocks(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] sources = {0, 1, 2, 3, 0x0103, 3};
        String[] sourceLabels = {"ANALOG INPUT", "PINK NOISE", "WHITE NOISE", "SINE", "unknown", "SINE"};
        int[] selectors = {17, 30, 0, 2, 17, 0x011E};
        String[] frequencies = {"1KHz", "20KHz", "20Hz", "31.5Hz", "1KHz", "unknown"};
        var reader = new ReadOnlySnapshotReader();
        var mapper = new ObjectMapper();

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            for (int variant = 0; variant < sources.length; variant++) {
                buffer.putShort(420, (short) sources[variant]);
                buffer.putShort(422, (short) selectors[variant]);
                var dump = reader.dump(session, null);
                String report = SnapshotAnalysis.decode(SnapshotFiles.read(mapper.readTree(dump.toJson())));
                assertTrue(report.contains("""
                        ## Test tone

                        | Setting | Value | Raw word | Read position |
                        | --- | --- | --- | --- |
                        | Test tone source | %s | 0x%04X | 0x08+0x14/2 |
                        | Stored test tone sine frequency | %s | 0x%04X | 0x08+0x16/2 |
                        """.formatted(sourceLabels[variant], sources[variant], frequencies[variant], selectors[variant])), report);
            }

            var partialDump = reader.dump(session, 7);
            String partial = SnapshotAnalysis.decode(SnapshotFiles.read(mapper.readTree(partialDump.toJson())));
            assertTrue(partial.contains("| Test tone source | unknown | -- | 0x08+0x14/2 |"), partial);
            assertTrue(partial.contains("| Stored test tone sine frequency | unknown | -- | 0x08+0x16/2 |"), partial);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void readsTheMiniActiveConfigurationNameFromTheSnapshot(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var reader = new ReadOnlySnapshotReader();
        var mapper = new ObjectMapper();
        byte[][] names = {
                "Default Preset".getBytes(StandardCharsets.US_ASCII),
                {' ', 'M', 'a', 'i', 'n', ' ', '|', '<', '&', (byte) 0xE9, '\n', ' ', 0, 'Z'},
                new byte[14]
        };
        String[] expected = {"Default Preset", "&#32;Main &#124;&#60;&#38;??", ""};

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            for (int index = 0; index < names.length; index++) {
                System.arraycopy(names[index], 0, transport.configuration, 2, 14);
                var dump = reader.dump(session, null);
                String report = SnapshotAnalysis.decode(SnapshotFiles.read(mapper.readTree(dump.toJson())));
                assertTrue(report.contains("""
                        ## Preset

                        | Setting | Value | Read position |
                        | --- | --- | --- |
                        | Active configuration name | %s | 0x00+0x02/14 |
                        """.formatted(expected[index])), report);
            }

            System.arraycopy(names[0], 0, transport.configuration, 2, 14);
            var dump = reader.dump(session, null);
            var snapshot = SnapshotFiles.read(mapper.readTree(dump.toJson()));
            var partialBlocks = new TreeMap<>(snapshot.blocks());
            partialBlocks.remove(0);
            String report = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), partialBlocks));
            assertTrue(report.contains("| Active configuration name | unknown | 0x00+0x02/14 |"), report);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void decodesCompleteMiniLinkGroupsAndKeepsUnresolvedBanksIndependent(String firmware) throws Exception {
        var transport = new MiniTransport(firmware, 30, 1);
        var buffer = ByteBuffer.wrap(transport.configuration).order(ByteOrder.LITTLE_ENDIAN);
        int[] inputMasks = {5, 2, 0, 8};
        int[] outputMasks = {15, 0, 0, 0};
        for (int index = 0; index < 4; index++) {
            buffer.putShort(38 + 24 * index, (short) inputMasks[index]);
            buffer.putShort(184 + 74 * index, (short) outputMasks[index]);
        }
        var reader = new ReadOnlySnapshotReader();
        var mapper = new ObjectMapper();
        String inputs = "| Inputs | InA=0x0005, InB=0x0002, InC=0x0000, InD=0x0008 | InA+InC, InB, InD |";
        String outputs = "| Outputs | Out1=0x000F, Out2=0x0000, Out3=0x0000, Out4=0x0000 | Out1+Out2+Out3+Out4 |";

        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var dump = reader.dump(session, null);
            var snapshot = SnapshotFiles.read(mapper.readTree(dump.toJson()));
            String report = SnapshotAnalysis.decode(snapshot);
            assertTrue(report.contains("""
                    ## Channel link groups

                    | Bank | Raw masks | Groups |
                    | --- | --- | --- |
                    """), report);
            assertTrue(report.contains(inputs), report);
            assertTrue(report.contains(outputs), report);

            var missingInputs = new TreeMap<>(snapshot.blocks());
            missingInputs.remove(1);
            String partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), missingInputs));
            assertTrue(partial.contains("| Inputs | InA=0x0005, InB=--, InC=--, InD=0x0008 | unknown (missing masks) |"), partial);
            assertTrue(partial.contains(outputs), partial);

            var missingOutputs = new TreeMap<>(snapshot.blocks());
            missingOutputs.remove(8);
            partial = SnapshotAnalysis.decode(new Snapshot(snapshot.identity(), missingOutputs));
            assertTrue(partial.contains(inputs), partial);
            assertTrue(partial.contains("| Outputs | Out1=0x000F, Out2=0x0000, Out3=0x0000, Out4=-- | unknown (missing masks) |"), partial);

            int[][] invalidInputs = {
                    {0x8005, 2, 0, 8}, // Out-of-range bit.
                    {5, 2, 4, 8}, // Follower also has an owner mask.
                    {5, 6, 0, 8}, // The second owner claims the first group's follower.
                    {2, 3, 4, 8}, // First owner omits itself.
                    {5, 2, 0, 0} // No owner includes InD.
            };
            for (int[] masks : invalidInputs) {
                for (int index = 0; index < 4; index++) {
                    buffer.putShort(38 + 24 * index, (short) masks[index]);
                }
                dump = reader.dump(session, null);
                report = SnapshotAnalysis.decode(SnapshotFiles.read(mapper.readTree(dump.toJson())));
                assertTrue(report.contains(("| Inputs | InA=0x%04X, InB=0x%04X, InC=0x%04X, InD=0x%04X"
                        + " | unknown (invalid masks) |").formatted(masks[0], masks[1], masks[2], masks[3])), report);
                assertTrue(report.contains(outputs), report);
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V011", "4x4MINIPRO V0100"})
    void requiresAnExactMiniFirmwareBeforeInferringTheDumpRange(String firmware) {
        var transport = new MiniTransport(firmware, 30, 1);
        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var failure = assertThrows(DumpFailedException.class,
                    () -> new ReadOnlySnapshotReader().dump(session, null));
            assertTrue(failure.getCause().getMessage().contains("Unknown device profile"), failure.toString());
            assertTrue(transport.blocks.isEmpty());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void rejectsAnOversizedMiniRangeBeforeReadingAnyBlocks(String firmware) {
        var transport = new MiniTransport(firmware, 30, 1);
        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var failure = assertThrows(DumpFailedException.class,
                    () -> new ReadOnlySnapshotReader().dump(session, 10));
            assertTrue(failure.getCause().getMessage().contains("End block exceeds"), failure.toString());
            assertTrue(transport.blocks.isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({"4x4MINI V010,29", "4x4MINI V010,50", "4x4MINIPRO V010,29", "4x4MINIPRO V010,50"})
    void rejectsMalformedMiniLastBlocks(String firmware, int finalBytes) {
        var transport = new MiniTransport(firmware, finalBytes, 1);
        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var failure = assertThrows(DumpFailedException.class,
                    () -> new ReadOnlySnapshotReader().dump(session, null));
            assertTrue(failure.getCause().getMessage().contains("data length at block 0x09"), failure.toString());
            assertEquals(IntStream.range(0, 10).boxed().toList(), transport.blocks);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"4x4MINI V010", "4x4MINIPRO V010"})
    void rejectsAMiniBlockFromAnotherDeviceAddress(String firmware) {
        var transport = new MiniTransport(firmware, 30, 2);
        try (var session = new UsbDspSession(Optional.empty(), selector -> transport)) {
            var failure = assertThrows(DumpFailedException.class,
                    () -> new ReadOnlySnapshotReader().dump(session, null));
            assertTrue(failure.getCause().getMessage().contains("No DSP USB reply to 0x27"), failure.toString());
            assertEquals(IntStream.range(0, 10).boxed().toList(), transport.blocks);
        }
    }

    private static final class MiniTransport implements DspUsbTransport {
        final byte[] configuration = new byte[480];
        final List<Integer> blocks = new ArrayList<>();
        private final String firmware;
        private final int finalBytes;
        private final int finalSource;
        private DecodedFrame response;

        MiniTransport(String firmware, int finalBytes, int finalSource) {
            this.firmware = firmware;
            this.finalBytes = finalBytes;
            this.finalSource = finalSource;
            for (int index = 0; index < configuration.length; index++) {
                configuration[index] = (byte) (19 + 13 * index);
            }
        }

        @Override
        public byte[] writePayload(byte[] request) {
            byte[] payload = switch (request[3]) {
                case 0x10 -> new byte[]{1, 0, 2, 0x10, 0x13};
                case 0x13 -> {
                    byte[] ascii = firmware.getBytes(StandardCharsets.US_ASCII);
                    byte[] identity = new byte[4 + ascii.length];
                    identity[0] = 1;
                    identity[2] = (byte) (ascii.length + 1);
                    identity[3] = 0x13;
                    System.arraycopy(ascii, 0, identity, 4, ascii.length);
                    yield identity;
                }
                case 0x2c -> new byte[]{1, 0, 5, 0x2c, 0, 0, 0, 0};
                case 0x27 -> block(request[4] & 0xff);
                default -> throw new AssertionError("Unexpected command " + request[3]);
            };
            response = DspFrameCodec.decode(DspFrameCodec.encode(payload));
            return DspFrameCodec.encode(request);
        }

        private byte[] block(int index) {
            blocks.add(index);
            int size = index == 9 ? finalBytes : 50;
            byte[] block = new byte[5 + size];
            block[0] = (byte) (index == 9 ? finalSource : 1);
            block[2] = (byte) (size + 2);
            block[3] = 0x24;
            block[4] = (byte) index;
            int start = index * 50;
            if (start < configuration.length) {
                System.arraycopy(configuration, start, block, 5, Math.min(size, configuration.length - start));
            }
            return block;
        }

        @Override
        public Optional<DecodedFrame> readFrame(Duration timeout) {
            var pending = response;
            response = null;
            return Optional.ofNullable(pending);
        }

        @Override
        public void close() { }
    }

    private static final class StubTransport implements DspUsbTransport {
        final List<Integer> sent = new ArrayList<>();
        final ArrayDeque<DecodedFrame> receive = new ArrayDeque<>();
        byte[] gainPayload;
        boolean closed;

        @Override
        public byte[] writePayload(byte[] payload) {
            int command = payload[3] & 0xff;
            sent.add(command);
            receive.add(reply((byte) 0x40, (byte) 0));
            if (command == 0x27) {
                receive.add(reply((byte) 0x24, (byte) (payload[4] + 1)));
                receive.add(DspFrameCodec.decode(DspFrameCodec.encode(new byte[]{2, 0, 2, 0x24, payload[4]})));
                receive.add(reply((byte) 0x24, payload[4]));
            } else {
                receive.add(reply(payload[3], (byte) 0));
            }
            return DspFrameCodec.encode(payload);
        }

        @Override
        public byte[] writeOut8Gain(byte[] payload) {
            gainPayload = payload.clone();
            receive.add(reply((byte) 0x40, (byte) 0));
            receive.add(DspFrameCodec.decode(DspFrameCodec.encode(new byte[]{1, 0, 1, 1})));
            return DspFrameCodec.encode(payload);
        }

        @Override
        public Optional<DecodedFrame> readFrame(Duration timeout) {
            return Optional.ofNullable(receive.poll());
        }

        @Override public void close() { closed = true; }

        private static DecodedFrame reply(byte command, byte value) {
            return DspFrameCodec.decode(DspFrameCodec.encode(new byte[]{1, 0, 2, command, value}));
        }
    }
}
