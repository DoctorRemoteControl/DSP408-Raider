package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.FilterCatalog;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ReadLocation;
import de.drremote.dsp408.parameters.TestToneCatalog;

import java.io.IOException;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.IntFunction;

/** Read-only configuration fields observed in the two Mini profiles. */
final class MiniReadback {
    private static final String UNKNOWN = "unknown";
    private static final int CROSSOVER_MODE_RAW_MAX = 10;
    private static final int ACTIVE_NAME_ADDRESS = 2;
    private static final int ACTIVE_NAME_BYTES = 14;

    private MiniReadback() { }

    static void append(StringBuilder report, BlockData data) throws IOException {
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
        MiniLinkReadback.append(report, data);
        appendRouting(report, data);
        var catalog = Dsp408V0104Readback.loadClassicCatalog(null);
        var filters = new FilterCatalog(catalog);
        appendCrossover(report, data, filters);
        MiniPeqReadback.append(report, data, filters);
        MiniDynamicsReadback.append(report, data, catalog.at("/enums/compressor_ratios"));
        appendTestTone(report, data, new TestToneCatalog(catalog));
        appendPreset(report, data);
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
            report.append("| In%c | %s |\n".formatted('A' + index, channelName(data, 16 + 24 * index)));
        }
        for (int index = 0; index < 4; index++) {
            report.append("| Out%d | %s |\n".formatted(index + 1, channelName(data, 112 + 74 * index)));
        }
        report.append('\n');
    }

    private static String channelName(BlockData data, int address) {
        return readName(data, address, 8).map(MiniReadback::markdownName).orElse(UNKNOWN);
    }

    private static Optional<String> readName(BlockData data, int address, int width) {
        StringBuilder name = new StringBuilder(width);
        for (int index = 0; index < width; index++) {
            var raw = readByte(data, address + index);
            if (raw.isEmpty()) return Optional.empty();
            int value = raw.getAsInt();
            if (value == 0) break;
            name.append(value >= 0x20 && value <= 0x7E ? (char) value : '?');
        }
        return Optional.of(name.toString());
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

    private static void appendCrossover(StringBuilder report, BlockData data, FilterCatalog filters) {
        report.append("## Crossover\n\n")
                .append("| Channel | Filter | Frequency | State | Slope | Raw frequency | Raw mode |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- |\n");
        for (int index = 0; index < 4; index++) {
            int address = 122 + 74 * index;
            String channel = "Out" + (index + 1);
            appendFilter(report, filters, channel, "High-pass", word(data, address), readByte(data, address + 4));
            appendFilter(report, filters, channel, "Low-pass", word(data, address + 2), readByte(data, address + 5));
        }
        report.append('\n');
    }

    private static void appendFilter(StringBuilder report, FilterCatalog filters, String channel, String pass,
                                     OptionalInt frequency, OptionalInt mode) {
        int rawFrequency = frequency.orElse(-1);
        String displayFrequency = rawFrequency >= 0 && rawFrequency <= FilterCatalog.FREQUENCY_RAW_MAX
                ? FilterCatalog.formatFrequency(filters.v0104FrequencyHz(rawFrequency)) : UNKNOWN;
        int rawMode = mode.orElse(-1);
        String state = UNKNOWN;
        String slope = "--";
        if (rawMode == 0) {
            state = "bypass";
        } else if (rawMode >= 1 && rawMode <= CROSSOVER_MODE_RAW_MAX) {
            state = "active";
            slope = filters.crossoverSlopeByRaw(rawMode);
        }
        report.append("| %s | %s | %s | %s | %s | %s | %s |\n".formatted(channel, pass, displayFrequency,
                state, slope, frequency.isPresent() ? "0x%04X".formatted(rawFrequency) : "--",
                mode.isPresent() ? "0x%02X".formatted(rawMode) : "--"));
    }

    private static void appendTestTone(StringBuilder report, BlockData data, TestToneCatalog labels) {
        report.append("## Test tone\n\n")
                .append("| Setting | Value | Raw word | Read position |\n")
                .append("| --- | --- | --- | --- |\n");
        appendToneSetting(report, data, "Test tone source", 420, TestToneCatalog.SOURCE_MAX, labels::source);
        appendToneSetting(report, data, "Stored test tone sine frequency", 422,
                TestToneCatalog.SINE_SELECTOR_MAX, labels::frequency);
        report.append('\n');
    }

    private static void appendToneSetting(StringBuilder report, BlockData data, String setting,
                                          int address, int max, IntFunction<String> display) {
        int raw = word(data, address).orElse(-1);
        String value = raw >= 0 && raw <= max ? display.apply(raw) : UNKNOWN;
        String hex = raw >= 0 ? "0x%04X".formatted(raw) : "--";
        report.append("| %s | %s | %s | 0x%02X+0x%02X/2 |\n".formatted(setting, value, hex, address / 50, address % 50));
    }

    private static void appendPreset(StringBuilder report, BlockData data) {
        String name = readName(data, ACTIVE_NAME_ADDRESS, ACTIVE_NAME_BYTES)
                .map(String::stripTrailing).map(MiniReadback::markdownName).orElse(UNKNOWN);
        report.append("## Preset\n\n")
                .append("| Setting | Value | Read position |\n")
                .append("| --- | --- | --- |\n")
                .append("| Active configuration name | %s | 0x00+0x%02X/%d |\n\n"
                        .formatted(name, ACTIVE_NAME_ADDRESS, ACTIVE_NAME_BYTES));
    }

    private static OptionalInt readByte(BlockData data, int offset) {
        return data.byteAt(offset / 50, offset % 50);
    }

    private static OptionalInt word(BlockData data, int offset) {
        return new ReadLocation(offset / 50, offset % 50, 2, 0).raw(data);
    }
}
