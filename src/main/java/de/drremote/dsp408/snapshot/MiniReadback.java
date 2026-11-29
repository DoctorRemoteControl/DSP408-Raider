package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.Locale;
import java.util.OptionalInt;

/** Read-only configuration fields observed in the two Mini profiles. */
final class MiniReadback {
    private static final String UNKNOWN = "unknown";

    private MiniReadback() { }

    static void append(StringBuilder report, BlockData data) {
        report.append("## Channel settings\n\n")
                .append("| Channel | Gain | Mute | Polarity | Delay |\n")
                .append("| --- | --- | --- | --- | --- |\n");
        var inputMutes = word(data, 408);
        var outputMutes = word(data, 410);
        for (int index = 0; index < 4; index++) {
            appendChannel(report, data, "In" + (char) ('A' + index), 34 + 24 * index, inputMutes, index, false);
        }
        for (int index = 0; index < 4; index++) {
            appendChannel(report, data, "Out" + (index + 1), 178 + 74 * index, outputMutes, index, true);
        }
        report.append('\n');
        appendChannelNames(report, data);
        appendRouting(report, data);
    }

    private static void appendChannel(StringBuilder report, BlockData data, String channel, int gainAddress,
                                      OptionalInt mutes, int index, boolean output) {
        var gain = word(data, gainAddress);
        String level = gain.isPresent() && gain.getAsInt() <= ParameterKind.GAIN.rawMaximum()
                ? ParameterKind.GAIN.format(ParameterKind.GAIN.rawToValue(gain.getAsInt())) : UNKNOWN;
        String mute = mutes.isPresent() ? ParameterKind.MUTE.format((mutes.getAsInt() >> index) & 1) : UNKNOWN;
        var phase = word(data, gainAddress + 2);
        String polarity = UNKNOWN;
        if (phase.isPresent()) {
            polarity = phase.getAsInt() == 0 ? "normal" : "inverted";
        }
        String delay = "—";
        if (output) {
            var raw = word(data, gainAddress + 4);
            delay = raw.isPresent() && raw.getAsInt() <= 32640
                    ? String.format(Locale.ROOT, "%.3f ms", raw.getAsInt() / 48.0) : UNKNOWN;
        }
        report.append("| %s | %s | %s | %s | %s |\n".formatted(channel, level, mute, polarity, delay));
    }

    private static void appendChannelNames(StringBuilder report, BlockData data) {
        report.append("## Channel names\n\n")
                .append("| Channel | Name |\n")
                .append("| --- | --- |\n");
        for (int index = 0; index < 4; index++) {
            report.append("| In%c | %s |\n".formatted('A' + index, name(data, 16 + 24 * index)));
        }
        for (int index = 0; index < 4; index++) {
            report.append("| Out%d | %s |\n".formatted(index + 1, name(data, 112 + 74 * index)));
        }
        report.append('\n');
    }

    private static String name(BlockData data, int offset) {
        StringBuilder name = new StringBuilder(8);
        for (int index = 0; index < 8; index++) {
            var raw = data.byteAt(offset / 50, offset % 50 + index);
            if (raw.isEmpty()) return UNKNOWN;
            int value = raw.getAsInt();
            if (value == 0) break;
            name.append(value >= 0x20 && value <= 0x7E ? (char) value : '?');
        }
        return markdownName(name.toString());
    }

    private static String markdownName(String name) {
        int start = name.length() - name.stripLeading().length();
        int end = name.stripTrailing().length();
        StringBuilder escaped = new StringBuilder(name.length());
        for (int index = 0; index < name.length(); index++) {
            char value = name.charAt(index);
            if (value == ' ' && (index < start || index >= end)) {
                // Markdown trims literal spaces at the edges of a table cell.
                escaped.append("&#32;");
                continue;
            }
            switch (value) {
                case '&', '<', '>', '|', '\\', '`', '*', '_', '[', ']', '~' ->
                        escaped.append("&#").append((int) value).append(';');
                default -> escaped.append(value);
            }
        }
        return escaped.toString();
    }

    private static void appendRouting(StringBuilder report, BlockData data) {
        report.append("## Routing\n\n")
                .append("| Output | InA | InB | InC | InD |\n")
                .append("| --- | --- | --- | --- | --- |\n");
        for (int output = 0; output < 4; output++) {
            var mask = word(data, 120 + 74 * output);
            report.append("| Out").append(output + 1).append(" |");
            for (int input = 0; input < 4; input++) {
                String route = UNKNOWN;
                if (mask.isPresent()) {
                    route = (mask.getAsInt() & (1 << input)) != 0 ? "ON" : "OFF";
                }
                report.append(' ').append(route).append(" |");
            }
            report.append('\n');
        }
        report.append('\n');
    }

    private static OptionalInt word(BlockData data, int offset) {
        return new ReadLocation(offset / 50, offset % 50, 2, 0).raw(data);
    }
}
