package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.Locale;
import java.util.OptionalInt;

/** Read-only scalar fields observed in the two Mini profiles. */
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

    private static OptionalInt word(BlockData data, int offset) {
        return new ReadLocation(offset / 50, offset % 50, 2, 0).raw(data);
    }
}
