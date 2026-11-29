package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ParameterProfile;
import de.drremote.dsp408.parameters.ParameterProfiles;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.function.IntFunction;
import java.util.stream.IntStream;

/** Renders physical channel banks from their saved link words. */
final class ChannelLinkReadback {
    // FIR408 V0113P USB readback and V0115P firmware replay share this layout.
    private static final List<ReadLocation> FIR_LOCATIONS = IntStream.of(
                    152, 290, 428, 566, 674, 782, 890, 998, 1106, 1214, 1322, 1430)
            .mapToObj(address -> new ReadLocation(address / 50, address % 50, 2, 0))
            .toList();

    private static final List<ReadLocation> MATRIX_LOCATIONS = IntStream.range(0, 16)
            .map(channel -> channel < 8 ? 76 + 62 * channel : 680 + 76 * (channel - 8))
            .mapToObj(address -> new ReadLocation(address / 50, address % 50, 2, 0))
            .toList();

    private ChannelLinkReadback() { }

    static void appendFir(StringBuilder report, BlockData data) {
        append(report, data, FIR_LOCATIONS);
    }

    static void appendMatrix(StringBuilder report, BlockData data) {
        report.append("Link locations use the original 8x8 Matrix v1.0 editor's configuration decoder.\n\n");
        append(report, data, MATRIX_LOCATIONS, 8);
    }

    static void appendCompact(StringBuilder report, BlockData data, ParameterProfile profile) {
        var locations = profile.definitions().stream()
                .filter(definition -> definition.kind() == ParameterKind.GAIN)
                .map(definition -> ParameterProfiles.compactLinkLocation(definition.readLocation()))
                .toList();
        append(report, data, locations, 2);
    }

    static void append(StringBuilder report, BlockData data, List<ReadLocation> locations) {
        append(report, data, locations, 4);
    }

    private static void append(StringBuilder report, BlockData data, List<ReadLocation> locations, int inputs) {
        report.append("## Channel links\n\n")
                .append("Peer lists require a complete, valid bank. Stored masks are the original channel words.\n")
                .append("Read positions use zero-based offsets in block data.\n\n")
                .append("| Channel | Linked peers | Mask owner | Stored mask | Read position |\n")
                .append("| --- | --- | --- | --- | --- |\n");
        appendBank(report, data, locations.subList(0, inputs), channel -> "In" + (char) ('A' + channel));
        appendBank(report, data, locations.subList(inputs, locations.size()), channel -> "Out" + (1 + channel));
    }

    private static void appendBank(StringBuilder report, BlockData data, List<ReadLocation> locations,
                                   IntFunction<String> names) {
        var words = locations.stream()
                .map(location -> location == null ? OptionalInt.empty() : location.raw(data))
                .toList();
        boolean valid = completeLinkBank(words);
        for (int i = 0; i < words.size(); i++) {
            int owner = valid ? maskOwner(words, i) : -1;
            String peers = "unknown";
            String ownerName = "--";
            if (owner >= 0) {
                int mask = words.get(owner).getAsInt();
                peers = channelNamesInMask(names, words.size(), mask & ~(1 << i));
                ownerName = names.apply(owner);
            }
            var word = words.get(i);
            String stored = word.isPresent() ? "0x%04X".formatted(word.getAsInt()) : "--";
            var location = locations.get(i);
            String position = location == null ? "unknown" : "0x%02X+0x%02X/2".formatted(
                    location.block(), location.dataOffset());
            report.append("| %s | %s | %s | %s | %s |\n".formatted(
                    names.apply(i), peers, ownerName, stored, position));
        }
    }

    private static boolean completeLinkBank(List<OptionalInt> words) {
        int assigned = 0;
        for (int row = 0; row < words.size(); row++) {
            OptionalInt raw = words.get(row);
            if (raw.isEmpty()) return false;
            int mask = raw.getAsInt();
            if (mask == 0) continue;
            int owner = 1 << row;
            // The first member owns the mask. Followers have zero, and groups cannot overlap.
            if ((mask & owner) == 0 || (mask & (owner - 1)) != 0 || (mask & assigned) != 0) return false;
            assigned |= mask;
        }
        return assigned == (1 << words.size()) - 1;
    }

    private static int maskOwner(List<OptionalInt> words, int channel) {
        int selfBit = 1 << channel;
        for (int owner = 0; owner <= channel; owner++) {
            if ((words.get(owner).getAsInt() & selfBit) != 0) return owner;
        }
        throw new IllegalStateException("A validated link bank must contain every channel");
    }

    static String channelName(int index) {
        return index < 4 ? "In" + (char) ('A' + index) : "Out" + (index - 3);
    }

    static String channelNamesInMask(int groupStart, int groupSize, int mask) {
        return channelNamesInMask(index -> channelName(groupStart + index), groupSize, mask);
    }

    private static String channelNamesInMask(IntFunction<String> channelName, int groupSize, int mask) {
        List<String> names = new ArrayList<>();
        for (int bit = 0; bit < groupSize; bit++) {
            if ((mask & (1 << bit)) != 0) {
                names.add(channelName.apply(bit));
            }
        }
        return names.isEmpty() ? "none" : String.join(" + ", names);
    }
}
