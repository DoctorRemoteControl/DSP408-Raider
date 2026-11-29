package de.drremote.dsp408.snapshot;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.FilterCatalog;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.function.IntFunction;

/** Output-only parametric EQ stored by Mini and Mini Pro. */
final class MiniPeqReadback {
    private static final int OUTPUTS = 4;
    private static final int BANDS_PER_OUTPUT = 7;
    private static final String UNKNOWN = "unknown";
    private static final List<String> TYPES = List.of("peak", "low-shelf", "high-shelf", "lp12", "hp12", "allpass1", "allpass2");

    private MiniPeqReadback() { }

    static void append(StringBuilder report, BlockData data, FilterCatalog filters) {
        report.append("## Parametric EQ\n\n")
                .append("| Channel | Band | Gain | Frequency | Q | Type | Band state | Raw gain | Raw frequency | Raw Q | Raw type | Band mask |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (int output = 0; output < OUTPUTS; output++) {
            String channel = "Out" + (output + 1);
            var mask = read(data, 412 + 2 * output, 2);
            int address = 128 + 74 * output;
            for (int band = 0; band < BANDS_PER_OUTPUT; band++) {
                appendBand(report, data, filters, channel, address + 6 * band, mask, band);
            }
        }

        var bankMask = read(data, 428, 2);
        report.append("\n## Global PEQ bypass\n\n")
                .append("| Channel | State | Bank mask |\n")
                .append("| --- | --- | --- |\n");
        for (int output = 0; output < OUTPUTS; output++) {
            report.append("| Out%d | %s | %s |\n".formatted(output + 1, state(bankMask, output), raw(bankMask, "0x%04X")));
        }
        report.append('\n');
    }

    private static void appendBand(StringBuilder report, BlockData data, FilterCatalog filters, String channel,
                                   int address, OptionalInt mask, int band) {
        var gain = read(data, address, 2);
        var frequency = read(data, address + 2, 2);
        var q = read(data, address + 4, 1);
        var type = read(data, address + 5, 1);
        report.append("| %s | PEQ%d | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n".formatted(
                channel, band + 1,
                format(gain, 240, raw -> String.format(Locale.ROOT, "%.1f dB", (raw - 120) / 10.0)),
                format(frequency, FilterCatalog.FREQUENCY_RAW_MAX,
                        raw -> FilterCatalog.formatFrequency(filters.v0104FrequencyHz(raw))),
                format(q, FilterCatalog.PEQ_Q_RAW_MAX, MiniPeqReadback::formatQ),
                format(type, TYPES.size() - 1, TYPES::get), state(mask, band),
                raw(gain, "0x%04X"), raw(frequency, "0x%04X"), raw(q, "0x%02X"), raw(type, "0x%02X"), raw(mask, "0x%04X")));
    }

    private static String formatQ(int raw) {
        // The original Mini editor rounds Q to different precisions along the curve.
        int scale = 1;
        if (raw <= 20) {
            scale = 100;
        } else if (raw <= 61) {
            scale = 10;
        }
        double q = Math.pow(2.0, (raw - 16) / 12.0);
        return String.format(Locale.ROOT, "%.2f", Math.round(q * scale) / (double) scale);
    }

    private static OptionalInt read(BlockData data, int address, int width) {
        return new ReadLocation(address / 50, address % 50, width, 0).raw(data);
    }

    private static String format(OptionalInt field, int max, IntFunction<String> display) {
        if (field.isEmpty()) return UNKNOWN;
        int value = field.getAsInt();
        return value <= max ? display.apply(value) : UNKNOWN;
    }

    private static String state(OptionalInt mask, int bit) {
        if (mask.isEmpty()) return UNKNOWN;
        return (mask.getAsInt() & (1 << bit)) == 0 ? "active" : "bypass";
    }

    private static String raw(OptionalInt field, String format) {
        return field.isPresent() ? format.formatted(field.getAsInt()) : "--";
    }
}
