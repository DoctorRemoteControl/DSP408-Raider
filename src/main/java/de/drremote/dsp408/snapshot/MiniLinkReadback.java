package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.List;
import java.util.StringJoiner;

/** Validates the stored owner and follower masks of each Mini channel bank. */
final class MiniLinkReadback {
    private static final String INVALID = "unknown (invalid masks)";

    private MiniLinkReadback() { }

    static void append(StringBuilder report, BlockData data) {
        report.append("## Channel link groups\n\n")
                .append("| Bank | Raw masks | Groups |\n")
                .append("| --- | --- | --- |\n");
        appendBank(report, data, "Inputs", List.of("InA", "InB", "InC", "InD"), 38, 24);
        appendBank(report, data, "Outputs", List.of("Out1", "Out2", "Out3", "Out4"), 184, 74);
        report.append('\n');
    }

    private static void appendBank(StringBuilder report, BlockData data, String label, List<String> channels,
                                   int base, int stride) {
        int[] masks = new int[channels.size()];
        var rawMasks = new StringJoiner(", ");
        boolean missing = false;
        for (int index = 0; index < masks.length; index++) {
            int address = base + stride * index;
            int mask = new ReadLocation(address / 50, address % 50, 2, 0).raw(data).orElse(-1);
            masks[index] = mask;
            missing |= mask < 0;
            String value = mask < 0 ? "--" : "0x%04X".formatted(mask);
            rawMasks.add(channels.get(index) + "=" + value);
        }
        String groups = missing ? "unknown (missing masks)" : describeGroups(channels, masks);
        report.append("| %s | %s | %s |\n".formatted(label, rawMasks, groups));
    }

    private static String describeGroups(List<String> channels, int[] masks) {
        int bankBits = (1 << masks.length) - 1;
        int covered = 0;
        var groups = new StringJoiner(", ");
        for (int index = 0; index < masks.length; index++) {
            int mask = masks[index];
            int bit = 1 << index;
            if ((covered & bit) != 0) {
                if (mask != 0) return INVALID;
                continue;
            }
            // The lowest slot in a group owns its mask and must include itself.
            if ((mask & bit) == 0 || (mask & ~bankBits) != 0 || (mask & covered) != 0) return INVALID;
            covered |= mask;

            var members = new StringJoiner("+");
            for (int member = index; member < masks.length; member++) {
                if ((mask & (1 << member)) != 0) {
                    members.add(channels.get(member));
                }
            }
            groups.add(members.toString());
        }
        return groups.toString();
    }
}
