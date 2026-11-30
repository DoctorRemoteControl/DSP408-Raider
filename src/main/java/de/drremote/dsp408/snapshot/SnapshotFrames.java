package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.model.DspUnitAddress;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.model.DeviceIdentity;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.DspPayloads;

import java.io.IOException;
import java.util.Arrays;
import java.util.Objects;

/** Validate the actual wire data instead of trusting transport/JSON success flags. */
public final class SnapshotFrames {
    private SnapshotFrames() { }

    public static void validateConfigurationGeometry(Snapshot snapshot) throws IOException {
        DeviceIdentity identity = snapshot.identity();
        boolean fixedRange = hasDsp408V0104Geometry(identity) || hasFir408Geometry(identity)
                || identity.fixedFinalBlockSize() > 0;
        for (var block : snapshot.blocks().entrySet()) {
            int index = block.getKey();
            if (fixedRange && (index < 0 || index > identity.lastBlock())) {
                throw new IOException("Unexpected configuration block 0x%02X for %s".formatted(index, identity.version()));
            }
            configurationSize(identity, index, block.getValue());
        }
    }

    static boolean hasDsp408V0104Geometry(DeviceIdentity identity) {
        return "DSP408 V0104".equalsIgnoreCase(identity.version()) || isDsp408V0104p(identity);
    }

    static boolean isDsp408V0104p(DeviceIdentity identity) {
        return "DSP408".equals(identity.profile()) && "DSP408 V0104P".equals(identity.version());
    }

    static boolean hasFir408Geometry(DeviceIdentity identity) {
        return "FIR408".equals(identity.profile()) && ("FIR408 V0113P".equalsIgnoreCase(identity.version())
                || "FIR408 V0115P".equalsIgnoreCase(identity.version()));
    }

    public static void configurationSize(DeviceIdentity identity, int index, ProxyResponse response) throws IOException {
        if (identity.lastBlock() < 0 || index > identity.lastBlock()) return;
        int size = response.payloadLen() - 5;
        int expected = 50;
        if (index == identity.lastBlock()) {
            if (hasDsp408V0104Geometry(identity)) {
                expected = 48;
            } else {
                expected = identity.profile().equals("FIR408") ? 6 : identity.fixedFinalBlockSize();
            }
        }
        if ((expected >= 0 && size != expected) || (expected < 0 && (size < 1 || size > 50)))
            throw new IOException("Unexpected configuration data length at block 0x%02X: %d bytes".formatted(index,size));
    }

    public static ProxyResponse checked(ProxyResponse response, Integer command, Integer block) throws IOException {
        if (response == null) throw new IOException("Missing DSP response");
        try {
            var decoded = DspFrameCodec.decode(response.raw());
            byte[] payload = decoded.payload();
            if (!decoded.checksumValid() || !response.checksumOk()) throw new IOException("Invalid DSP checksum");
            if (!Arrays.equals(payload, response.payload())) throw new IOException("Payload differs from wire frame");
            if (payload.length < 4 || payload.length != 3 + (payload[2] & 0xff))
                throw new IOException("Invalid DSP payload length");
            if (command != null && DspUnitAddress.from(payload, true) < 0)
                throw new IOException("Invalid individual DSP reply address");
            if (command != null && !Objects.equals(command, DspPayloads.command(payload)))
                throw new IOException("Unexpected DSP response command");
            if (block != null && !Objects.equals(block, DspPayloads.readBlockIndex(payload)))
                throw new IOException("Unexpected read block index");
            return new ProxyResponse(decoded.raw(), payload, true);
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid DSP wire frame", e);
        }
    }
}
