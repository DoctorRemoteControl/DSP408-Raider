package de.drremote.dsp408.usb;

import de.drremote.dsp408.model.GuiCaptureResult;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.model.ProxyStatus;
import de.drremote.dsp408.protocol.DspPayloads;
import de.drremote.dsp408.session.DspSession;
import de.drremote.dsp408.usb.hid.DspUsbTransport;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/** Direct USB session for Raider's snapshot workflow and verified Out8 gain application. */
public final class UsbDspSession implements DspSession {
    private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(2);
    private static final int ACK_COMMAND = 0x01;
    private final Optional<String> selector;
    private final DspUsbTransport.Opener opener;
    private DspUsbTransport transport;
    private ProxyResponse initReply;

    public UsbDspSession(Optional<String> selector) {
        this(selector, DspUsbTransport::open);
    }

    UsbDspSession(Optional<String> selector, DspUsbTransport.Opener opener) {
        this.selector = Objects.requireNonNull(selector);
        this.opener = Objects.requireNonNull(opener);
    }

    @Override
    public void connect() throws IOException {
        if (transport == null) transport = opener.open(selector);
    }

    @Override
    public ProxyStatus status() {
        return new ProxyStatus(transport != null, initReply != null, "USB HID");
    }

    @Override
    public void ensureSession() throws IOException {
        connect();
        handshakeInit();
    }

    @Override
    public ProxyResponse handshakeInit() throws IOException {
        if (initReply == null) initReply = exchange(request(0x10), 0x10, null, false);
        return initReply;
    }

    @Override
    public ProxyResponse deviceInfo() throws IOException {
        handshakeInit();
        return exchange(request(0x13), 0x13, null, false);
    }

    @Override
    public ProxyResponse systemInfo() throws IOException {
        handshakeInit();
        return exchange(request(0x2C), 0x2C, null, false);
    }

    @Override
    public ProxyResponse readBlock(int blockIndex) throws IOException {
        if (blockIndex < 0 || blockIndex > 0x1F) {
            throw new IllegalArgumentException("DSP configuration block must be in 0x00..0x1F");
        }
        handshakeInit();
        return exchange(new byte[]{0x00, 0x01, 0x02, 0x27, (byte) blockIndex}, 0x24, blockIndex, false);
    }

    private ProxyResponse exchange(byte[] payload, int command, Integer blockIndex, boolean out8Gain) throws IOException {
        connect();
        try {
            if (out8Gain) {
                transport.writeOut8Gain(payload);
            } else {
                transport.writePayload(payload);
            }
            long deadline = System.nanoTime() + RESPONSE_TIMEOUT.toNanos();
            long remaining;
            while ((remaining = deadline - System.nanoTime()) > 0) {
                var decoded = transport.readFrame(Duration.ofNanos(remaining));
                if (decoded.isEmpty()) break;
                var frame = decoded.orElseThrow();
                byte[] reply = frame.payload();
                if (!Objects.equals(command, DspPayloads.command(reply))) continue;
                if (reply[0] != payload[1] || reply[1] != payload[0]) continue;
                if (blockIndex != null && !blockIndex.equals(DspPayloads.readBlockIndex(reply))) continue;
                return new ProxyResponse(frame.raw(), reply, frame.checksumValid());
            }
            throw new SocketTimeoutException(String.format("No DSP USB reply to 0x%02X", payload[3]));
        } catch (IOException error) {
            close();
            throw error;
        }
    }

    private static byte[] request(int command) {
        return new byte[]{0x00, 0x01, 0x01, (byte) command};
    }

    @Override public void handshake() throws IOException { handshakeInit(); deviceInfo(); systemInfo(); }
    @Override public void attachSession() throws IOException { ensureSession(); }
    @Override public void attachSession(long timeoutMs, long pollMs) throws IOException { ensureSession(); }
    @Override public void resetSession() { close(); }
    @Override public void clearFrames() { }

    @Override
    public void beginCapture() {
        throw new UnsupportedOperationException("Use USB capture decoding for HID reports");
    }

    @Override
    public GuiCaptureResult finishCapture(long quietMs, long maxWaitMs) throws IOException {
        throw new IOException("GUI capture requires the proxy session");
    }

    @Override
    public GuiCaptureResult captureUntilAction(long actionWindowMs, long quietMs, long maxWaitMs,
                                               Integer... ignoredCommands) throws IOException {
        throw new IOException("GUI capture requires the proxy session");
    }

    @Override
    public ProxyResponse login(String pin) throws IOException {
        throw new IOException("USB authentication awaits hardware verification");
    }

    @Override
    public ProxyResponse sendPayload(byte[] payload, Integer expectedCommand, boolean strictResponse,
                                     String label) throws IOException {
        if (!strictResponse || !Objects.equals(expectedCommand, ACK_COMMAND)) {
            throw new IOException("USB Out8 gain requires a strict DSP ACK");
        }
        return exchange(payload, ACK_COMMAND, null, true);
    }

    @Override
    public void close() {
        initReply = null;
        if (transport != null) {
            transport.close();
            transport = null;
        }
    }
}
