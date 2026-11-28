package de.drremote.dsp408.usb;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic PCAPNG envelopes around saved Ethernet bytes, never USB protocol evidence. */
class UsbAnalysisContinuityTest {
    @TempDir Path directory;
    private static final byte[] FRAME = HexFormat.of().parseHex("100201000e1346495234303820563031313350100359");
    private static ByteBuffer buffer(int size) { return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN); }
    private static byte[] block(int type, byte[] body) {
        return buffer(body.length + 12).putInt(type).putInt(body.length + 12).put(body).putInt(body.length + 12).array();
    }
    private static byte[] section() {
        return block(0x0a0d0d0a, buffer(16).putInt(0x1a2b3c4d).putShort((short)1).putShort((short)0).putLong(-1).array());
    }
    private static byte[] iface() { return block(1, buffer(8).putShort((short)189).putShort((short)0).putInt(1048576).array()); }
    private static byte[] drop(int code, long count) {
        return buffer(16).putShort((short)code).putShort((short)8).putLong(count).putInt(0).array();
    }
    private static byte[] packet(int type, int iface, int dropped, boolean first, byte[] options) {
        byte[] data = buffer(59).putLong(1).put((byte)'C').put((byte)1).put((byte)0x81).put((byte)6)
                .putShort((short)5).put((byte)'-').put((byte)0).putLong(1).putInt(0).putInt(0)
                .putInt(11).putInt(11).putLong(0).put(FRAME, first ? 0 : 11, 11).array();
        ByteBuffer body = buffer(80 + options.length);
        if (type == 2) body.putShort((short)iface).putShort((short)dropped); else body.putInt(iface);
        body.putInt(0).putInt(1000000).putInt(data.length).putInt(data.length).put(data).put((byte)0).put(options);
        return block(type, body.array());
    }
    private Path capture(byte[]... blocks) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (byte[] block : blocks) bytes.write(block);
        Path file = directory.resolve("trace.pcapng"); Files.write(file, bytes.toByteArray()); return file;
    }
    private void discontinuous(byte[]... blocks) throws Exception {
        String report = UsbAnalysis.decode(capture(blocks), 5, 6, null);
        assertTrue(report.contains("recognized DSP frames: 0"), report);
        assertTrue(report.contains("cross-transfer reassembly disabled"), report);
    }
    @Test void aSingleInterfaceWithoutLossStillReassembles() throws Exception {
        String report = UsbAnalysis.decode(capture(section(), iface(), packet(6,0,0,true,new byte[0]), packet(6,0,0,false,new byte[0])),5,6,null);
        assertTrue(report.contains("recognized DSP frames: 1"), report);
    }
    @Test void enhancedPacketDropCountBreaksContinuity() throws Exception {
        discontinuous(section(),iface(),packet(6,0,0,true,new byte[0]),packet(6,0,0,false,drop(4,1)));
    }
    @Test void legacyPacketLossBreaksContinuity() throws Exception {
        discontinuous(section(),iface(),packet(2,0,0,true,new byte[0]),packet(2,0,1,false,new byte[0]));
    }
    @Test void legacyUnknownDropCountBreaksContinuity() throws Exception {
        discontinuous(section(),iface(),packet(2,0,0,true,new byte[0]),packet(2,0,65535,false,new byte[0]));
    }
    @Test void interfaceAndOperatingSystemDropStatisticsBreakContinuity() throws Exception {
        for (int code : new int[]{5,7}) {
            byte[] statistics = block(5, buffer(28).putInt(0).putInt(0).putInt(1000000).put(drop(code,1)).array());
            discontinuous(section(),iface(),packet(6,0,0,true,new byte[0]),packet(6,0,0,false,new byte[0]),statistics);
        }
    }
    @Test void separateSectionsCannotShareAReassemblyStream() throws Exception {
        discontinuous(section(),iface(),packet(6,0,0,true,new byte[0]),section(),iface(),packet(6,0,0,false,new byte[0]));
    }
    @Test void separateInterfacesCannotShareAReassemblyStream() throws Exception {
        discontinuous(section(),iface(),iface(),packet(6,0,0,true,new byte[0]),packet(6,1,0,false,new byte[0]));
    }
    @Test void malformedLossOptionsAreRejected() throws Exception {
        byte[] malformed = buffer(12).putShort((short)4).putShort((short)4).putInt(1).putInt(0).array();
        assertThrows(IOException.class, () -> UsbCaptureReader.read(capture(section(),iface(),packet(6,0,0,true,malformed))));
    }
}
