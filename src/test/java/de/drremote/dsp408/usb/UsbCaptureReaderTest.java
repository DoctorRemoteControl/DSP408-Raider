package de.drremote.dsp408.usb;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class UsbCaptureReaderTest {
    @TempDir Path temp;

    @Test void usbmonPreservesDirectionPhasesStatusAndReportPadding() throws Exception {
        UsbCapture c = text("tag 123456 S Io:5:006:2 -115:1 4 = 01020000\n"
                + "tag 123457 C Io:5:006:2 0:1 4 >\n"
                + "tag 123458 S Ii:5:006:1 -115:1 64 <\n"
                + "tag 123459 C Ii:5:006:1 0:1 4 = aabb0000\n"
                + "tag 123460 E Ii:5:006:1 -32:1 0\n"
                + "other 123461 S Bo:9:007:3 -115 1 = 42\n");
        assertEquals("usbmon-text", c.format());
        assertEquals(6, c.transfers().size());
        UsbTransfer out = c.transfers().get(0);
        assertEquals(123456, out.timestampMicros());
        assertEquals(5, out.bus()); assertEquals(6, out.device());
        assertEquals(2, out.endpoint()); assertEquals("SUBMIT", out.phase());
        assertEquals(-115, out.status()); assertFalse(out.truncated());
        assertArrayEquals(hex("01020000"), out.data());
        assertEquals("COMPLETE", c.transfers().get(1).phase());
        assertArrayEquals(new byte[0], c.transfers().get(1).data());
        assertFalse(c.transfers().get(1).truncated());
        assertFalse(c.transfers().get(2).truncated());
        assertEquals(0x81, c.transfers().get(3).endpoint());
        assertArrayEquals(hex("aabb0000"), c.transfers().get(3).data());
        assertEquals("ERROR", c.transfers().get(4).phase());
        assertEquals(-32, c.transfers().get(4).status());
        assertEquals(9, c.transfers().get(5).bus());
        assertTrue(c.warnings().isEmpty(), c.warnings().toString());
    }

    @Test void usbmonMarks32ByteTextSnapshotsOf64ByteReportsTruncated() throws Exception {
        UsbCapture c = text("tag 10 C Ii:5:6:1 0:1 64 = " + "00112233 ".repeat(8) + "\n");
        assertEquals(32, c.transfers().getFirst().data().length);
        assertTrue(c.transfers().getFirst().truncated());
        assertFalse(c.warnings().isEmpty());
    }

    @Test void usbmonMissingPayloadOnEligiblePhaseIsTruncated() throws Exception {
        UsbCapture c = text("a 10 C Ii:5:6:1 0:1 64 Z\n");
        assertTrue(c.transfers().getFirst().truncated());
        assertArrayEquals(new byte[0], c.transfers().getFirst().data());
    }

    @Test void textDoesNotGuessHexOrOldAddressesWithoutBus() throws Exception {
        assertThrows(IOException.class, () -> text("01020304 aabbccdd\n"));
        UsbCapture c = text("a 1 S Io:5:6:2 -115:1 1 = 01\n"
                + "b 2 S Io:6:2 -115:1 1 = ff\n"
                + "c 3 S Co:5:6:0 s 00 00 0000 0000 0000 0\n"
                + "d 4 C Zi:5:6:1 0:1:1:0 0 0\n");
        assertEquals(1, c.transfers().size());
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("bus")));
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("control")));
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("isochronous")));
    }

    @Test void malformedTextNeverInventsPartialHexBytes() throws Exception {
        UsbCapture c = text("a 1 C Ii:5:6:1 0:1 2 = 0102\n"
                + "b 2 C Ii:5:6:1 0:1 2 = 0gg1\n"
                + "c 3 C Ii:5:6:1 0:1 2 = 001\n"
                + "d 4 C Ii:5:6:1 0:1 1 = 0001\n");
        assertEquals(1, c.transfers().size());
        assertEquals(3, c.warnings().size());
    }

    @Test void classicPcapLinux189ReadsManualLittleEndianFixture() throws Exception {
        // Native little endian 48-byte Linux header, S/interrupt/OUT2/bus5/device6.
        byte[] packet = hex("01000000000000005301020605002d00"
                + "0200000000000000030000008dffffff0400000004000000"
                + "000000000000000001020000");
        UsbCapture c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 189, 2, 3, packet, packet.length));
        assertEquals("pcap", c.format());
        UsbTransfer t = c.transfers().getFirst();
        assertEquals(2_000_003, t.timestampMicros());
        assertEquals(5, t.bus()); assertEquals(6, t.device());
        assertEquals(2, t.endpoint()); assertEquals(-115, t.status());
        assertEquals("SUBMIT", t.phase());
        assertArrayEquals(hex("01020000"), t.data());
        assertFalse(t.truncated()); assertTrue(c.warnings().isEmpty());
    }

    @Test void classicPcapLinux220UsesFileEndianAnd64ByteHeader() throws Exception {
        byte[] packet = linux(ByteOrder.BIG_ENDIAN, 64, 'C', 1, 0x81, 0, 4, hex("10200000"));
        UsbCapture c = read(pcap(ByteOrder.BIG_ENDIAN, false, 220, 2, 3, packet, packet.length));
        assertEquals(5, c.transfers().getFirst().bus());
        assertEquals(0x81, c.transfers().getFirst().endpoint());
        assertArrayEquals(hex("10200000"), c.transfers().getFirst().data());
        assertTrue(c.warnings().isEmpty());
    }

    @Test void usbPcapIsAlwaysLittleEndianAndInfoDeterminesPhaseNotDirection() throws Exception {
        // 27-byte USBPcap header: LE fields even within big endian classic PCAP.
        byte[] packet = hex("1b0001000000000000000000000009000105000600810104000000aabb0000");
        UsbCapture c = read(pcap(ByteOrder.BIG_ENDIAN, true, 249, 2, 3456, packet, packet.length));
        UsbTransfer t = c.transfers().getFirst();
        assertEquals(2_000_003, t.timestampMicros());
        assertEquals(5, t.bus()); assertEquals(6, t.device());
        assertEquals(0x81, t.endpoint()); assertEquals("COMPLETE", t.phase());
        assertArrayEquals(hex("aabb0000"), t.data());
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("microsecond")));
        UsbCapture submit = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 249, 1, 0,
                usbPcap(0, 0x81, 0, 0, new byte[0]), 27));
        assertEquals("SUBMIT", submit.transfers().getFirst().phase());
        assertFalse(submit.transfers().getFirst().truncated());
    }

    @Test void transportErrorStatusIsRetainedWithoutChangingCompletionPhase() throws Exception {
        byte[] packet = usbPcap(1, 0x81, 0xc0000001, 3, hex("120000"));
        UsbTransfer t = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 249, 1, 0, packet, packet.length))
                .transfers().getFirst();
        assertEquals(0xc0000001, t.status()); assertEquals("COMPLETE", t.phase());
        assertArrayEquals(hex("120000"), t.data());
    }

    @Test void snapshotsAndMissingLinuxDataRetainRawBytesWithTruncation() throws Exception {
        byte[] packet = linux(ByteOrder.LITTLE_ENDIAN, 48, 'C', 1, 0x81, 0, 64, hex("aabb0000"));
        UsbCapture c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 189, 2, 3, packet, 112));
        assertTrue(c.transfers().getFirst().truncated());
        assertArrayEquals(hex("aabb0000"), c.transfers().getFirst().data());
        packet = linux(ByteOrder.LITTLE_ENDIAN, 48, 'C', 1, 0x81, 0, 64, new byte[0]);
        packet[15] = 'Z';
        c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 189, 2, 3, packet, packet.length));
        assertTrue(c.transfers().getFirst().truncated());
    }

    @Test void physicallyTruncatedClassicPacketRetainsAvailableEvidence() throws Exception {
        byte[] packet = linux(ByteOrder.LITTLE_ENDIAN, 48, 'C', 1, 0x81, 0, 4, hex("aabb0000"));
        byte[] file = pcap(ByteOrder.LITTLE_ENDIAN, false, 189, 2, 3, packet, packet.length);
        UsbCapture c = read(java.util.Arrays.copyOf(file, file.length - 2));
        assertArrayEquals(hex("aabb"), c.transfers().getFirst().data());
        assertTrue(c.transfers().getFirst().truncated());
        assertFalse(c.warnings().isEmpty());
    }

    @Test void hugeAdvertisedOriginalLengthDoesNotAllocateAndIsTruncated() throws Exception {
        byte[] packet = usbPcap(1, 0x81, 0, -1, hex("0001"));
        UsbCapture c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 249, 1, 0, packet, -1));
        assertArrayEquals(hex("0001"), c.transfers().getFirst().data());
        assertTrue(c.transfers().getFirst().truncated());
    }

    @Test void classicRejectsInvalidLengthsVersionsAndTimestampFractions() throws Exception {
        byte[] file = pcap(ByteOrder.LITTLE_ENDIAN, false, 249, 1, 0, usbPcap(1, 0x81, 0, 0, new byte[0]), 27);
        byte[] invalid = file.clone(); ByteBuffer.wrap(invalid).order(ByteOrder.LITTLE_ENDIAN).putInt(32, 1_048_577);
        assertThrows(IOException.class, () -> read(invalid));
        byte[] smallerOriginal = file.clone(); ByteBuffer.wrap(smallerOriginal).order(ByteOrder.LITTLE_ENDIAN).putInt(36, 1);
        assertThrows(IOException.class, () -> read(smallerOriginal));
        byte[] wrongVersion = file.clone(); wrongVersion[4] = 3;
        assertThrows(IOException.class, () -> read(wrongVersion));
        byte[] fraction = file.clone(); ByteBuffer.wrap(fraction).order(ByteOrder.LITTLE_ENDIAN).putInt(28, 1_000_000);
        assertThrows(IOException.class, () -> read(fraction));
        assertThrows(IOException.class, () -> read(java.util.Arrays.copyOf(file, 12)));
    }

    @Test void pcapngUsesPerInterfaceLinkTypeAndTimestampOptions() throws Exception {
        ByteOrder o = ByteOrder.LITTLE_ENDIAN;
        byte[] linux = linux(o, 64, 'C', 1, 0x81, 0, 4, hex("10000000"));
        byte[] usb = usbPcap(1, 0x81, 0, 2, hex("2000"));
        byte[] file = concat(section(o), idb(o, 220, 0, new byte[0]),
                idb(o, 249, 0, concat(option(o, 9, hex("09")), option(o, 14, longBytes(o, -1)), option(o, 0, new byte[0]))),
                epb(o, 0, 2_000_003, linux, linux.length), epb(o, 1, 2_123_456_789L, usb, usb.length));
        UsbCapture c = read(file);
        assertEquals("pcapng", c.format()); assertEquals(2, c.transfers().size());
        assertEquals(2_000_003, c.transfers().get(0).timestampMicros());
        assertEquals(1_123_456, c.transfers().get(1).timestampMicros());
        assertArrayEquals(hex("2000"), c.transfers().get(1).data());
        assertFalse(c.transfers().get(1).truncated());
    }

    @Test void pcapngHandlesBigEndianBinaryResolutionAndSectionInterfaceReset() throws Exception {
        ByteOrder big = ByteOrder.BIG_ENDIAN, little = ByteOrder.LITTLE_ENDIAN;
        byte[] packet = usbPcap(0, 2, 0, 1, hex("ff"));
        UsbCapture c = read(concat(section(big), idb(big, 249, 100, option(big, 9, hex("8a"))),
                epb(big, 0, 1536, packet, packet.length), section(little), idb(little, 249, 100, new byte[0]),
                epb(little, 0, 17, packet, packet.length)));
        assertEquals(1_500_000, c.transfers().get(0).timestampMicros());
        assertEquals(17, c.transfers().get(1).timestampMicros());
        assertArrayEquals(hex("ff"), c.transfers().get(0).data());
    }

    @Test void pcapngChecksBlockLengthsOptionsAndInterfaceReferences() throws Exception {
        ByteOrder o = ByteOrder.LITTLE_ENDIAN;
        byte[] packet = usbPcap(1, 0x81, 0, 0, new byte[0]);
        byte[] file = concat(section(o), idb(o, 249, 100, new byte[0]), epb(o, 0, 1, packet, packet.length));
        byte[] mismatch = file.clone(); mismatch[mismatch.length - 4] ^= 4;
        assertThrows(IOException.class, () -> read(mismatch));
        byte[] huge = file.clone(); ByteBuffer.wrap(huge).order(o).putInt(4, 0xfffffffc);
        assertThrows(IOException.class, () -> read(huge));
        assertThrows(IOException.class, () -> read(concat(section(o), epb(o, 0, 1, packet, packet.length))));
        assertThrows(IOException.class, () -> read(concat(section(o), idb(o, 249, 100, hex("0900ffff")))));
        assertThrows(IOException.class, () -> read(java.util.Arrays.copyOf(file, file.length - 3)));
    }

    @Test void pcapngNeverIncludesAlignmentPaddingInUsbPayload() throws Exception {
        ByteOrder o = ByteOrder.BIG_ENDIAN;
        byte[] packet = usbPcap(0, 2, 0, 2, hex("abcd"));
        UsbCapture c = read(concat(section(o), idb(o, 249, 0, new byte[0]), epb(o, 0, 4, packet, packet.length)));
        assertArrayEquals(hex("abcd"), c.transfers().getFirst().data());
        assertFalse(c.transfers().getFirst().truncated());
    }

    @Test void pcapngUnsignedTimestampAndOverflowAreChecked() throws Exception {
        ByteOrder o = ByteOrder.LITTLE_ENDIAN;
        byte[] packet = usbPcap(0, 2, 0, 0, new byte[0]);
        UsbCapture c = read(concat(section(o), idb(o, 249, 100, option(o, 9, hex("09"))), epb(o, 0, Long.MIN_VALUE, packet, 27)));
        assertEquals(9_223_372_036_854_775L, c.transfers().getFirst().timestampMicros());
        assertThrows(IOException.class, () -> read(concat(section(o), idb(o, 249, 100, option(o, 9, hex("00"))),
                epb(o, 0, Long.MIN_VALUE, packet, 27))));
    }

    @Test void unsupportedLinksAndTransferKindsProduceWarningsRatherThanGuessedData() throws Exception {
        byte[] control = linux(ByteOrder.LITTLE_ENDIAN, 48, 'S', 2, 2, -115, 2, hex("aabb"));
        UsbCapture c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 189, 2, 3, control, control.length));
        assertTrue(c.transfers().isEmpty()); assertTrue(c.warnings().getFirst().contains("control"));
        c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 1, 2, 3, hex("010203"), 3));
        assertTrue(c.transfers().isEmpty()); assertTrue(c.warnings().getFirst().contains("link type"));
    }

    @Test void boundedWarningsAndRecordCountPreventUnboundedInputWork() throws Exception {
        UsbCapture c = text("a 1 S Io:5:6:2 -115:1 0\n" + "malformed\n".repeat(1000));
        assertTrue(c.warnings().size() <= 101);
        assertThrows(IOException.class, () -> text("a 1 S Io:5:6:2 -115:1 0\n".repeat(100_001)));
    }

    @Test void oversizedInputAndTextLinesAreRejectedBeforeLargeAllocations() throws Exception {
        Path huge = temp.resolve("huge.pcap");
        try (RandomAccessFile file = new RandomAccessFile(huge.toFile(), "rw")) { file.setLength(64L * 1024 * 1024 + 1); }
        assertThrows(IOException.class, () -> UsbCaptureReader.read(huge));
        assertThrows(IOException.class, () -> text("a 1 S Io:5:6:2 -115:1 0\n" + "x".repeat(8193)));
    }

    @Test void byteArrayInputUsesTheSameParserWithoutChangingSourceBytes() throws Exception {
        byte[] source = "a 7 S Io:5:6:2 -115:1 4 = 00010200\n".getBytes(StandardCharsets.US_ASCII);
        byte[] saved = source.clone();
        UsbCapture c = UsbCaptureReader.read(source);
        assertEquals(7, c.transfers().getFirst().timestampMicros());
        assertArrayEquals(hex("00010200"), c.transfers().getFirst().data());
        assertArrayEquals(saved, source);
        source[0] = 'b';
        assertArrayEquals(hex("00010200"), c.transfers().getFirst().data());
        assertThrows(IOException.class, () -> UsbCaptureReader.read(new byte[0]));
        assertThrows(IOException.class, () -> UsbCaptureReader.read(new byte[64 * 1024 * 1024 + 1]));
    }

    @Test void linuxPayloadExceedingUsbLengthIsRetainedAsIncompleteEvidence() throws Exception {
        byte[] packet = linux(ByteOrder.LITTLE_ENDIAN, 48, 'S', 1, 2, -115, 1, hex("0100"));
        UsbCapture c = read(pcap(ByteOrder.LITTLE_ENDIAN, false, 189, 2, 3, packet, packet.length));
        assertTrue(c.transfers().getFirst().truncated());
        assertArrayEquals(hex("0100"), c.transfers().getFirst().data());
        assertFalse(c.warnings().isEmpty());
    }

    @Test void invalidTextDataTagsAndStatusFieldsCannotAppearAsValidTransfers() throws Exception {
        UsbCapture c = text("a 1 S Io:5:6:2 -115:1 0\n"
                + "b 2 C Ii:5:6:1 0:invalid 0\n"
                + "c 3 C Ii:5:6:1 0:1 0 nonsense\n");
        assertEquals(1, c.transfers().size());
        assertEquals(2, c.warnings().size());
    }

    @Test void pcapngValidatesSimplePacketBlocksEvenWhenTimestampIsUnavailable() throws Exception {
        ByteOrder o = ByteOrder.LITTLE_ENDIAN;
        assertThrows(IOException.class, () -> read(concat(section(o), idb(o, 249, 100, new byte[0]), block(o, 3, new byte[0]))));
        byte[] packet = usbPcap(1, 0x81, 0, 1, hex("01"));
        byte[] body = ByteBuffer.allocate(4 + packet.length).order(o).putInt(packet.length).put(packet).array();
        UsbCapture c = read(concat(section(o), idb(o, 249, 0, new byte[0]), block(o, 3, body)));
        assertTrue(c.transfers().isEmpty());
        assertTrue(c.warnings().getFirst().contains("timestamp"));
    }

    @Test void linuxBinaryPreservesAllPhasesAndExpectedEmptyDirectionCounterparts() throws Exception {
        ByteOrder o = ByteOrder.LITTLE_ENDIAN;
        byte[] submit = linux(o, 48, 'S', 1, 0x81, -115, 64, new byte[0]); submit[15] = '<';
        byte[] complete = linux(o, 48, 'C', 1, 2, 0, 64, new byte[0]); complete[15] = '>';
        byte[] error = linux(o, 48, 'E', 1, 0x81, -32, 0, new byte[0]); error[15] = 'E';
        UsbCapture c = read(concat(section(o), idb(o, 189, 0, new byte[0]),
                epb(o, 0, 2_000_003, submit, 48), epb(o, 0, 2_000_003, complete, 48), epb(o, 0, 2_000_003, error, 48)));
        assertEquals("SUBMIT", c.transfers().get(0).phase()); assertFalse(c.transfers().get(0).truncated());
        assertEquals("COMPLETE", c.transfers().get(1).phase()); assertFalse(c.transfers().get(1).truncated());
        assertEquals("ERROR", c.transfers().get(2).phase()); assertEquals(-32, c.transfers().get(2).status());
        assertTrue(c.warnings().isEmpty());
    }

    @Test void littleEndianNanosecondPcapPreservesTimestampSeconds() throws Exception {
        byte[] packet = usbPcap(0, 2, 0, 2, hex("0000"));
        UsbCapture c = read(pcap(ByteOrder.LITTLE_ENDIAN, true, 249, -1, 123_456_000, packet, packet.length));
        assertEquals(4_294_967_295_123_456L, c.transfers().getFirst().timestampMicros());
        assertTrue(c.warnings().isEmpty());
    }

    @Test void obsoletePcapngPacketBlockUsesIts16BitInterfaceIdentifier() throws Exception {
        ByteOrder o = ByteOrder.BIG_ENDIAN;
        byte[] packet = usbPcap(0, 2, 0, 1, hex("ff"));
        ByteBuffer body = ByteBuffer.allocate(20 + packet.length).order(o);
        body.putShort((short) 1).putShort((short) 65535).putInt(0).putInt(123).putInt(packet.length).putInt(packet.length).put(packet);
        UsbCapture c = read(concat(section(o), idb(o, 1, 0, new byte[0]), idb(o, 249, 0, new byte[0]), block(o, 2, body.array())));
        assertEquals(123, c.transfers().getFirst().timestampMicros());
        assertArrayEquals(hex("ff"), c.transfers().getFirst().data());
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("unknown packet loss")));
        assertTrue(c.warnings().stream().anyMatch(w -> w.contains("Multiple PCAPNG interfaces")));
    }

    private UsbCapture text(String s) throws Exception { return read(s.getBytes(StandardCharsets.US_ASCII)); }
    private UsbCapture read(byte[] bytes) throws Exception {
        Path path = temp.resolve("fixture"); Files.write(path, bytes); return UsbCaptureReader.read(path);
    }
    private static byte[] hex(String value) { return HexFormat.of().parseHex(value); }
    private static byte[] linux(ByteOrder o, int header, char phase, int kind, int endpoint, int status, int urbLength, byte[] data) {
        ByteBuffer b = ByteBuffer.allocate(header + data.length).order(o);
        b.putLong(1).put((byte) phase).put((byte) kind).put((byte) endpoint).put((byte) 6).putShort((short) 5);
        b.put((byte) '-').put((byte) 0).putLong(2).putInt(3).putInt(status).putInt(urbLength).putInt(data.length);
        b.position(header); b.put(data); return b.array();
    }
    private static byte[] usbPcap(int info, int endpoint, int status, int dataLength, byte[] data) {
        ByteBuffer b = ByteBuffer.allocate(27 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) 27).putLong(1).putInt(status).putShort((short) 9).put((byte) info)
                .putShort((short) 5).putShort((short) 6).put((byte) endpoint).put((byte) 1).putInt(dataLength).put(data);
        return b.array();
    }
    private static byte[] pcap(ByteOrder o, boolean nano, int link, int sec, int fraction, byte[] data, int original) {
        ByteBuffer b = ByteBuffer.allocate(40 + data.length).order(o);
        b.putInt(nano ? 0xa1b23c4d : 0xa1b2c3d4).putShort((short) 2).putShort((short) 4)
                .putInt(0).putInt(0).putInt(1_048_576).putInt(link).putInt(sec).putInt(fraction)
                .putInt(data.length).putInt(original).put(data); return b.array();
    }
    private static byte[] section(ByteOrder o) {
        return block(o, 0x0a0d0d0a, ByteBuffer.allocate(16).order(o).putInt(0x1a2b3c4d)
                .putShort((short) 1).putShort((short) 0).putLong(-1).array());
    }
    private static byte[] idb(ByteOrder o, int link, int snaplen, byte[] options) {
        return block(o, 1, concat(ByteBuffer.allocate(8).order(o).putShort((short) link).putShort((short) 0).putInt(snaplen).array(), options));
    }
    private static byte[] epb(ByteOrder o, int iface, long timestamp, byte[] packet, int original) {
        ByteBuffer b = ByteBuffer.allocate(20 + ((packet.length + 3) & ~3)).order(o);
        b.putInt(iface).putInt((int) (timestamp >>> 32)).putInt((int) timestamp).putInt(packet.length).putInt(original).put(packet);
        return block(o, 6, b.array());
    }
    private static byte[] option(ByteOrder o, int code, byte[] bytes) {
        ByteBuffer b = ByteBuffer.allocate(4 + ((bytes.length + 3) & ~3)).order(o);
        b.putShort((short) code).putShort((short) bytes.length).put(bytes); return b.array();
    }
    private static byte[] longBytes(ByteOrder o, long v) { return ByteBuffer.allocate(8).order(o).putLong(v).array(); }
    private static byte[] block(ByteOrder o, int type, byte[] body) {
        return ByteBuffer.allocate(body.length + 12).order(o).putInt(type).putInt(body.length + 12).put(body).putInt(body.length + 12).array();
    }
    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); for (byte[] part : parts) b.writeBytes(part); return b.toByteArray();
    }
}
