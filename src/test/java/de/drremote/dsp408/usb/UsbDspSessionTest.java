package de.drremote.dsp408.usb;

import de.drremote.dsp408.protocol.DecodedFrame;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.usb.hid.DspUsbTransport;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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
