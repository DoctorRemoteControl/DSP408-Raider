package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.JsonNode;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.FilterCatalog;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.Locale;
import java.util.OptionalInt;
import java.util.function.IntFunction;

/** Readout of the compact classic PEQ records and their two independent bypass layers. */
final class CompactPeqReadback {
    private static final int INPUTS = 2;
    private static final int BLOCK_BYTES = 50;
    private static final int RECORD_BYTES = 6;

    private CompactPeqReadback() { }

    static void append(StringBuilder report, BlockData data, int outputs, JsonNode catalog) {
        var filters = new FilterCatalog(catalog);
        var types = catalog.at("/enums/peq_types");
        int bandMasks = 300 + outputs * 100;
        int globalMasks = outputs == 4 ? 718 : 922;
        report.append("\n## Parametric EQ\n\n")
                .append("| Channel | Band | Gain | Frequency | Q | Type | Band state | Raw gain | Raw frequency | Raw Q | Raw type | Band mask |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (int selector = 0; selector < INPUTS + outputs; selector++) {
            boolean input = selector < INPUTS;
            String channel = channelName(selector);
            int address = input ? 94 + 140 * selector : 316 + 100 * (selector - INPUTS);
            int bands = input ? 8 : 9;
            var mask = read(data, bandMasks + 2 * selector, 2);
            for (int band = 0; band < bands; band++) {
                int record = address + RECORD_BYTES * band;
                var gain = read(data, record, 2);
                var frequency = read(data, record + 2, 2);
                var q = read(data, record + 4, 1);
                var type = read(data, record + 5, 1);
                report.append("| %s | PEQ%d | %s | %s | %s | %s | %s | %s | %s | %s | %s | %s |\n".formatted(
                        channel, band + 1,
                        format(gain, 240, raw -> String.format(Locale.ROOT, "%.1f dB", (raw - 120) / 10.0)),
                        format(frequency, FilterCatalog.FREQUENCY_RAW_MAX,
                                raw -> FilterCatalog.formatFrequency(filters.v0104FrequencyHz(raw))),
                        format(q, 100, raw -> String.format(Locale.ROOT, "%.2f", FilterCatalog.estimatePeqQ(raw))),
                        format(type, 8, raw -> types.path(raw).asText("unknown")),
                        state(mask, band), raw(gain, "0x%04X"), raw(frequency, "0x%04X"),
                        raw(q, "0x%02X"), raw(type, "0x%02X"), raw(mask, "0x%04X")));
            }
        }
        var inputs = read(data, globalMasks, 2);
        var outputMask = read(data, globalMasks + 2, 2);
        report.append("\n## Global PEQ bypass\n\n")
                .append("| Channel | State | Bank mask |\n")
                .append("| --- | --- | --- |\n");
        for (int selector = 0; selector < INPUTS + outputs; selector++) {
            boolean input = selector < INPUTS;
            var mask = input ? inputs : outputMask;
            report.append("| %s | %s | %s |\n".formatted(channelName(selector),
                    state(mask, input ? selector : selector - INPUTS), raw(mask, "0x%04X")));
        }
    }

    private static String channelName(int selector) {
        return selector < INPUTS ? "In" + (char) ('A' + selector) : "Out" + (selector - INPUTS + 1);
    }

    private static OptionalInt read(BlockData data, int address, int width) {
        return new ReadLocation(address / BLOCK_BYTES, address % BLOCK_BYTES, width, 0).raw(data);
    }

    private static String format(OptionalInt word, int max, IntFunction<String> display) {
        if (word.isEmpty()) return "unknown";
        int raw = word.getAsInt();
        return raw <= max ? display.apply(raw) : "invalid";
    }

    private static String state(OptionalInt mask, int bit) {
        if (mask.isEmpty()) return "unknown";
        return (mask.getAsInt() & (1 << bit)) == 0 ? "active" : "bypass";
    }

    private static String raw(OptionalInt field, String format) {
        return field.isPresent() ? format.formatted(field.getAsInt()) : "--";
    }
}
