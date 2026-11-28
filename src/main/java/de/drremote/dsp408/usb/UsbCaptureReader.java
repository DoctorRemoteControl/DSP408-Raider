package de.drremote.dsp408.usb;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads saved USB evidence without opening a USB transport or interpreting DSP payloads.
 *
 * <p>Layouts and byte order follow the kernel usbmon documentation, libpcap's
 * {@code pcap/usb.h}, the tcpdump USB link-type specifications, the USBPcap
 * capture format, and the IETF pcapng draft. Control and isochronous events
 * require separate representations and are explicitly skipped.
 *
 * @see <a href="https://www.kernel.org/doc/html/latest/usb/usbmon.html">usbmon</a>
 * @see <a href="https://www.tcpdump.org/linktypes/LINKTYPE_USB_LINUX.html">USB_LINUX</a>
 * @see <a href="https://www.tcpdump.org/linktypes/LINKTYPE_USB_LINUX_MMAPPED.html">USB_LINUX_MMAPPED</a>
 * @see <a href="https://desowin.org/usbpcap/captureformat.html">USBPcap</a>
 * @see <a href="https://www.ietf.org/archive/id/draft-ietf-opsawg-pcapng-05.html">pcapng draft</a>
 */
public final class UsbCaptureReader {
    private static final int MAX_INPUT = 64 * 1024 * 1024;
    private static final int MAX_RECORDS = 100_000;
    private static final int MAX_PACKET = 1024 * 1024;
    private static final int MAX_LINE = 8192;
    private static final int SHB = 0x0a0d0d0a;
    private static final BigInteger MILLION = BigInteger.valueOf(1_000_000);
    private static final Pattern ADDRESS = Pattern.compile("([ICBZ])([io]):([0-9]+):([0-9]+):([0-9]+)");
    private static final Pattern OLD_ADDRESS = Pattern.compile("[ICBZ][io]:[0-9]+:[0-9]+");

    private UsbCaptureReader() { }

    /** Maximum input 64 MiB, 100000 records, and 1 MiB of captured bytes per packet.
     * Malformed containers and exceeded limits fail with IOException. Individual
     * unsupported or malformed USB events produce bounded warnings instead.
     */
    public static UsbCapture read(Path input) throws IOException {
        if (!Files.isRegularFile(input)) throw new IOException("USB capture input must be a regular file");
        if (Files.size(input) > MAX_INPUT) throw new IOException("USB capture exceeds the 64 MiB input limit");
        byte[] bytes;
        try (InputStream in = Files.newInputStream(input)) {
            bytes = in.readNBytes(MAX_INPUT + 1);
        }
        return read(bytes);
    }

    /** Parses the exact bytes supplied by a caller that also hashes the capture.
     * The input is neither modified nor retained after this call.
     */
    public static UsbCapture read(byte[] input) throws IOException {
        if (input == null || input.length == 0) throw new IOException("USB capture is empty");
        if (input.length > MAX_INPUT) throw new IOException("USB capture exceeds the 64 MiB input limit");
        Parser parser = new Parser(input);
        if (input.length >= 4) {
            int magic = ByteBuffer.wrap(input).getInt();
            if (magic == SHB) return parser.pcapng();
            if (magic == 0xa1b2c3d4 || magic == 0xd4c3b2a1 || magic == 0xa1b23c4d || magic == 0x4d3cb2a1)
                return parser.pcap(magic);
        }
        return parser.text();
    }

    private static final class Parser {
        private final byte[] bytes;
        private final List<UsbTransfer> transfers = new ArrayList<>();
        private final Set<String> warnings = new LinkedHashSet<>();
        private boolean warningsSuppressed;
        private int records;

        Parser(byte[] bytes) { this.bytes = bytes; }

        private void warn(String warning) {
            if (warnings.contains(warning)) return;
            if (warnings.size() < 100) warnings.add(warning);
            else warningsSuppressed = true;
        }

        private UsbCapture result(String format) {
            List<String> resultWarnings = new ArrayList<>(warnings);
            if (warningsSuppressed) resultWarnings.add("Additional capture warnings were suppressed after 100 warnings");
            return new UsbCapture(format, transfers, resultWarnings);
        }

        private void record() throws IOException {
            if (++records > MAX_RECORDS) throw new IOException("USB capture exceeds the 100000 record limit");
        }

        UsbCapture text() throws IOException {
            String text;
            try {
                text = StandardCharsets.US_ASCII.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
            } catch (CharacterCodingException ex) {
                throw new IOException("Unrecognized USB capture format; expected usbmon text, PCAP or PCAPNG", ex);
            }
            boolean recognized = false;
            int start = 0, line = 0;
            while (start < text.length()) {
                int end = text.indexOf('\n', start);
                if (end < 0) end = text.length();
                if (end - start > MAX_LINE) throw new IOException("usbmon text line exceeds the 8192 byte limit");
                String value = text.substring(start, end).trim();
                start = end + 1; line++;
                if (value.isEmpty() || value.startsWith("#")) continue;
                record();
                String[] fields = value.split("\\s+");
                if (fields.length < 4 || fields[2].length() != 1 || "SCE".indexOf(fields[2].charAt(0)) < 0) {
                    warn("Malformed usbmon event at line " + line + "; skipped");
                    continue;
                }
                Matcher address = ADDRESS.matcher(fields[3]);
                if (!address.matches()) {
                    if (OLD_ADDRESS.matcher(fields[3]).matches()) {
                        recognized = true;
                        warn("usbmon 1t event has no bus identifier at line " + line + "; skipped");
                    } else warn("Malformed usbmon address at line " + line + "; skipped");
                    continue;
                }
                recognized = true;
                char kind = address.group(1).charAt(0);
                if (kind == 'C' || kind == 'Z') {
                    warn("Unsupported " + (kind == 'C' ? "control" : "isochronous") + " usbmon events were skipped");
                    continue;
                }
                try {
                    if (fields.length < 6) throw new IllegalArgumentException("missing status or length");
                    long stamp = Long.parseLong(fields[1]);
                    if (stamp < 0) throw new IllegalArgumentException("negative timestamp");
                    int bus = decimal(address.group(3), 65535);
                    int device = decimal(address.group(4), 127);
                    int endpoint = decimal(address.group(5), 15) | (address.group(2).equals("i") ? 0x80 : 0);
                    String phase = phase(fields[2].charAt(0));
                    String[] statusFields = fields[4].split(":", -1);
                    if (statusFields.length > 4) throw new IllegalArgumentException("invalid status fields");
                    int status = Integer.parseInt(statusFields[0]);
                    for (int i = 1; i < statusFields.length; i++) Integer.parseInt(statusFields[i]);
                    long expected = Long.parseLong(fields[5]);
                    if (expected < 0 || expected > 0xffffffffL) throw new IllegalArgumentException("invalid data length");
                    byte[] data = new byte[0];
                    boolean present = fields.length > 6 && fields[6].equals("=");
                    if (present) {
                        StringBuilder payload = new StringBuilder();
                        for (int i = 7; i < fields.length; i++) {
                            String word = fields[i];
                            if (word.length() < 2 || word.length() > 8 || (word.length() & 1) != 0)
                                throw new IllegalArgumentException("invalid data word");
                            payload.append(word);
                        }
                        data = HexFormat.of().parseHex(payload);
                        if (data.length > expected) throw new IllegalArgumentException("payload exceeds USB length");
                    } else {
                        if (fields.length > 7) throw new IllegalArgumentException("unexpected words without data tag");
                        if (fields.length == 7 && (fields[6].length() != 1 || "<>ZDLE".indexOf(fields[6].charAt(0)) < 0))
                            throw new IllegalArgumentException("invalid data tag");
                    }
                    boolean truncated = data.length < expected && (present || carriesPayload(endpoint, phase));
                    if (truncated) warn("usbmon text payload is truncated or unavailable; text snapshots may contain only 32 bytes");
                    transfers.add(new UsbTransfer(stamp, bus, device, endpoint, phase, status, truncated, data));
                } catch (IllegalArgumentException ex) {
                    warn("Malformed usbmon event at line " + line + ": " + ex.getMessage() + "; skipped");
                }
            }
            if (!recognized) throw new IOException("Unrecognized USB capture format; expected usbmon text, PCAP or PCAPNG");
            return result("usbmon-text");
        }

        UsbCapture pcap(int magic) throws IOException {
            ByteOrder order = magic == 0xd4c3b2a1 || magic == 0x4d3cb2a1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN;
            boolean nano = magic == 0xa1b23c4d || magic == 0x4d3cb2a1;
            ByteBuffer b = ByteBuffer.wrap(bytes).order(order);
            require(bytes.length >= 24, "Truncated PCAP file header");
            require(u16(b, 4) == 2 && u16(b, 6) == 4, "Unsupported PCAP version; expected 2.4");
            long snaplen = u32(b, 16);
            require(snaplen > 0, "PCAP snapshot length must be positive");
            long network = u32(b, 20);
            int link = (int) (network & 0xffff);
            require((network & 0x0bff0000L) == 0, "Invalid PCAP reserved link-type bits");
            if ((network & 0xf4000000L) != 0) warn("PCAP link-type additional FCS information is unsupported");
            for (int pos = 24; pos < bytes.length;) {
                record();
                require(bytes.length - pos >= 16, "Truncated PCAP packet header");
                long fraction = u32(b, pos + 4);
                require(fraction < (nano ? 1_000_000_000 : 1_000_000), "Invalid PCAP timestamp fraction");
                long stamp = u32(b, pos) * 1_000_000 + (nano ? fraction / 1000 : fraction);
                if (nano && fraction % 1000 != 0) warn("Sub-microsecond timestamp precision was discarded");
                long captured = u32(b, pos + 8), original = u32(b, pos + 12);
                packetLengths(captured, original, snaplen);
                pos += 16;
                int available = (int) Math.min(captured, bytes.length - pos);
                boolean partialFile = available < captured;
                if (partialFile) warn("Truncated PCAP packet data at end of file; available bytes retained");
                packet(link, b, pos, available, stamp, partialFile || captured < original);
                if (partialFile) break;
                pos += available;
            }
            return result("pcap");
        }

        UsbCapture pcapng() throws IOException {
            ByteBuffer b = ByteBuffer.wrap(bytes);
            List<Interface> interfaces = new ArrayList<>();
            ByteOrder order = null;
            long sectionEnd = -1;
            int blocks = 0, sections = 0;
            for (int pos = 0; pos < bytes.length;) {
                require(++blocks <= MAX_RECORDS, "PCAPNG exceeds the 100000 block limit");
                require(bytes.length - pos >= 12, "Truncated PCAPNG block header");
                boolean section = b.getInt(pos) == SHB;
                if (section) {
                    require(sectionEnd < 0 || sectionEnd == pos, "PCAPNG section length does not match next section");
                    int bom = ByteBuffer.wrap(bytes, pos + 8, 4).getInt();
                    order = switch (bom) {
                        case 0x1a2b3c4d -> ByteOrder.BIG_ENDIAN;
                        case 0x4d3c2b1a -> ByteOrder.LITTLE_ENDIAN;
                        default -> throw new IOException("Invalid PCAPNG byte-order magic");
                    };
                    b.order(order);
                }
                require(order != null, "PCAPNG must start with a Section Header Block");
                int type = b.getInt(pos);
                long length = u32(b, pos + 4);
                require(length >= 12 && (length & 3) == 0 && length <= bytes.length - pos,
                        "Invalid or truncated PCAPNG block length");
                int end = pos + (int) length;
                require(u32(b, end - 4) == length, "PCAPNG trailing block length mismatch");
                if (!section) require(sectionEnd < 0 || end <= sectionEnd, "PCAPNG block exceeds declared section length");
                if (section) {
                    require(length >= 28, "Truncated PCAPNG Section Header Block");
                    if (++sections > 1) warn("Multiple PCAPNG sections have separate capture provenance; cross-transfer reassembly disabled");
                    require(u16(b, pos + 12) == 1 && (u16(b, pos + 14) == 0 || u16(b, pos + 14) == 2),
                            "Unsupported PCAPNG section version");
                    long declared = b.getLong(pos + 16);
                    require(declared == -1 || (declared >= 0 && (declared & 3) == 0 && declared <= bytes.length - end),
                            "Invalid PCAPNG section length");
                    sectionEnd = declared < 0 ? -1 : end + declared;
                    interfaces.clear();
                    options(b, pos + 24, end - 4, null, type);
                } else if (type == 1) {
                    require(length >= 20, "Truncated PCAPNG Interface Description Block");
                    require(u16(b, pos + 10) == 0, "Invalid PCAPNG interface reserved field");
                    Interface iface = new Interface(u16(b, pos + 8), u32(b, pos + 12));
                    options(b, pos + 16, end - 4, iface, type);
                    interfaces.add(iface);
                    if (interfaces.size() > 1) warn("Multiple PCAPNG interfaces have separate capture provenance; cross-transfer reassembly disabled");
                } else if (type == 6 || type == 2) {
                    record();
                    require(length >= 32, "Truncated PCAPNG packet block");
                    long id = type == 6 ? u32(b, pos + 8) : u16(b, pos + 8);
                    require(id < interfaces.size(), "PCAPNG packet references an unknown interface");
                    if (type == 2) {
                        int dropped = u16(b, pos + 10);
                        if (dropped == 65535) warn("PCAPNG Packet Block reports unknown packet loss");
                        else if (dropped != 0) warn("PCAPNG Packet Block reports dropped packets: " + dropped);
                    }
                    Interface iface = interfaces.get((int) id);
                    long captured = u32(b, pos + 20), original = u32(b, pos + 24);
                    packetLengths(captured, original, iface.snaplen);
                    long padded = (captured + 3) & ~3L;
                    require(padded <= length - 32, "Truncated PCAPNG packet bytes or alignment padding");
                    long stamp = timestamp(b, pos + 12, iface);
                    packet(iface.link, b, pos + 28, (int) captured, stamp, captured < original);
                    options(b, pos + 28 + (int) padded, end - 4, null, type);
                } else if (type == 5) {
                    require(length >= 24, "Truncated PCAPNG Interface Statistics Block");
                    long id = u32(b, pos + 8);
                    require(id < interfaces.size(), "PCAPNG statistics reference an unknown interface");
                    timestamp(b, pos + 12, interfaces.get((int) id));
                    options(b, pos + 20, end - 4, null, type);
                } else if (type == 3) {
                    record();
                    require(length >= 16, "Truncated PCAPNG Simple Packet Block");
                    require(!interfaces.isEmpty(), "PCAPNG Simple Packet Block has no interface zero");
                    Interface iface = interfaces.getFirst();
                    long original = u32(b, pos + 8);
                    long captured = iface.snaplen == 0 ? original : Math.min(iface.snaplen, original);
                    packetLengths(captured, original, iface.snaplen);
                    require(((captured + 3) & ~3L) == length - 16, "Invalid PCAPNG Simple Packet Block data length");
                    warn("PCAPNG Simple Packet Block has no capture timestamp; skipped");
                }
                pos = end;
            }
            require(sectionEnd < 0 || sectionEnd == bytes.length, "PCAPNG section length does not match end of file");
            return result("pcapng");
        }

        private void options(ByteBuffer b, int pos, int end, Interface iface, int blockType) throws IOException {
            boolean resolutionSeen = false, offsetSeen = false;
            int lossOptionsSeen = 0;
            while (pos < end) {
                require(end - pos >= 4, "Truncated PCAPNG option header");
                int code = u16(b, pos), length = u16(b, pos + 2);
                pos += 4;
                require(((length + 3) & ~3) <= end - pos, "PCAPNG option length exceeds block");
                if (code == 0) {
                    require(length == 0 && pos == end, "Invalid PCAPNG end-of-options marker");
                    break;
                }
                if ((blockType == 6 && code == 4) || (blockType == 5 && (code == 5 || code == 7))) {
                    require(length == 8 && (lossOptionsSeen & (1 << code)) == 0,
                            "Invalid or duplicate PCAPNG packet loss option");
                    lossOptionsSeen |= 1 << code;
                    long dropped = b.getLong(pos);
                    if (dropped != 0) warn("PCAPNG packet loss counter (block " + blockType + ", option " + code + "): " + Long.toUnsignedString(dropped));
                } else if (iface != null && code == 9) {
                    require(length == 1 && !resolutionSeen, "Invalid or duplicate PCAPNG timestamp resolution");
                    int resolution = Byte.toUnsignedInt(b.get(pos));
                    iface.unitsPerSecond = (resolution & 0x80) == 0 ? BigInteger.TEN.pow(resolution) : BigInteger.ONE.shiftLeft(resolution & 0x7f);
                    resolutionSeen = true;
                } else if (iface != null && code == 14) {
                    require(length == 8 && !offsetSeen, "Invalid or duplicate PCAPNG timestamp offset");
                    iface.offsetSeconds = b.getLong(pos);
                    offsetSeen = true;
                }
                pos += (length + 3) & ~3;
            }
        }

        private long timestamp(ByteBuffer b, int pos, Interface iface) throws IOException {
            BigInteger ticks = BigInteger.valueOf(u32(b, pos)).shiftLeft(32).add(BigInteger.valueOf(u32(b, pos + 4)));
            BigInteger[] scaled = ticks.multiply(MILLION).divideAndRemainder(iface.unitsPerSecond);
            if (scaled[1].signum() != 0) warn("Sub-microsecond timestamp precision was discarded");
            try {
                return scaled[0].add(BigInteger.valueOf(iface.offsetSeconds).multiply(MILLION)).longValueExact();
            } catch (ArithmeticException ex) { throw new IOException("PCAPNG timestamp exceeds signed 64-bit microseconds", ex); }
        }

        private void packetLengths(long captured, long original, long snaplen) throws IOException {
            require(captured <= MAX_PACKET, "Captured USB packet exceeds the 1 MiB packet limit");
            require(captured <= original, "Captured packet length exceeds original length");
            require(snaplen == 0 || captured <= snaplen, "Captured packet exceeds interface snapshot length");
        }

        private void packet(int link, ByteBuffer container, int offset, int length, long stamp, boolean truncated) {
            if (link != 189 && link != 220 && link != 249) {
                warn("Unsupported capture link type " + link + "; packets skipped");
                return;
            }
            int header = link == 249 ? 27 : link == 220 ? 64 : 48;
            if (length < header) { warn("Truncated USB header for link type " + link + "; packet skipped"); return; }
            ByteBuffer b = ByteBuffer.wrap(bytes, offset, length).slice().order(link == 249 ? ByteOrder.LITTLE_ENDIAN : container.order());
            int kind = Byte.toUnsignedInt(b.get(link == 249 ? 22 : 9));
            if (kind != 1 && kind != 3) {
                warn("Unsupported " + (kind == 0 ? "isochronous" : kind == 2 ? "control" : "USB transfer type " + kind) + " events were skipped");
                return;
            }
            int bus, device, endpoint, status;
            String phase;
            long delivered, expected;
            boolean present;
            if (link == 249) {
                header = u16(b, 0);
                if (header < 27 || header > length) { warn("Invalid or truncated USBPcap header length; packet skipped"); return; }
                int info = Byte.toUnsignedInt(b.get(16));
                if ((info & ~1) != 0) { warn("Unsupported USBPcap info bits; packet skipped"); return; }
                bus = u16(b, 17); device = u16(b, 19); endpoint = Byte.toUnsignedInt(b.get(21));
                status = b.getInt(10); phase = (info & 1) == 0 ? "SUBMIT" : "COMPLETE";
                delivered = expected = u32(b, 23); present = delivered > 0;
            } else {
                phase = phase((char) Byte.toUnsignedInt(b.get(8)));
                if (phase == null) { warn("Unknown usbmon event phase; packet skipped"); return; }
                bus = u16(b, 12); device = Byte.toUnsignedInt(b.get(11)); endpoint = Byte.toUnsignedInt(b.get(10));
                status = b.getInt(28); expected = u32(b, 32); delivered = u32(b, 36); present = b.get(15) == 0;
                long seconds = b.getLong(16);
                int micros = b.getInt(24);
                if (micros < 0 || micros >= 1_000_000) { warn("Invalid usbmon timestamp fraction; packet skipped"); return; }
                try {
                    long embedded = Math.addExact(Math.multiplyExact(seconds, 1_000_000), micros);
                    if (embedded != stamp) warn("usbmon header timestamp differs from capture timestamp; capture timestamp retained");
                } catch (ArithmeticException ex) { warn("usbmon header timestamp overflow; packet skipped"); return; }
            }
            int available = length - header;
            int captured = (int) Math.min(delivered, available);
            if (delivered > available || (expected > captured && (present || carriesPayload(endpoint, phase)))) truncated = true;
            if (delivered > expected) {
                truncated = true;
                warn("Delivered USB payload exceeds the URB length; raw bytes retained as incomplete evidence");
            }
            if (available > delivered) {
                truncated = true;
                warn("Bytes after the declared USB payload were ignored; transfer marked incomplete");
            }
            if (!present && delivered > 0) {
                truncated = true;
                warn("usbmon data flag conflicts with delivered payload; raw bytes retained as incomplete evidence");
            }
            if (truncated) warn("One or more USB payloads are truncated or unavailable");
            transfers.add(new UsbTransfer(stamp, bus, device, endpoint, phase, status, truncated,
                    Arrays.copyOfRange(bytes, offset + header, offset + header + captured)));
        }
    }

    private static final class Interface {
        final int link;
        final long snaplen;
        BigInteger unitsPerSecond = MILLION;
        long offsetSeconds;
        Interface(int link, long snaplen) { this.link = link; this.snaplen = snaplen; }
    }

    private static boolean carriesPayload(int endpoint, String phase) {
        return (endpoint & 0x80) == 0 ? "SUBMIT".equals(phase) : "COMPLETE".equals(phase);
    }
    private static String phase(char phase) {
        return switch (phase) { case 'S' -> "SUBMIT"; case 'C' -> "COMPLETE"; case 'E' -> "ERROR"; default -> null; };
    }
    private static int decimal(String value, int max) {
        int n = Integer.parseInt(value);
        if (n < 0 || n > max) throw new IllegalArgumentException("USB address out of range");
        return n;
    }
    private static int u16(ByteBuffer b, int pos) { return Short.toUnsignedInt(b.getShort(pos)); }
    private static long u32(ByteBuffer b, int pos) { return Integer.toUnsignedLong(b.getInt(pos)); }
    private static void require(boolean condition, String message) throws IOException {
        if (!condition) throw new IOException(message);
    }
}
