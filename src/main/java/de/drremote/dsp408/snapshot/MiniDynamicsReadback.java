package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.JsonNode;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.Locale;
import java.util.OptionalInt;
import java.util.function.IntFunction;

/** Stored input gate and output compressor controls for Mini and Mini Pro. */
final class MiniDynamicsReadback {
    private static final int GATE_THRESHOLD_RAW_MAX = 180;
    private static final int COMPRESSOR_THRESHOLD_RAW_MAX = 220;
    private static final int RATIO_LIMIT = 15;
    private static final int ATTACK_HOLD_RAW_MAX = 998;
    private static final int RELEASE_RAW_MAX = 2999;
    private static final String UNKNOWN = "unknown";

    private MiniDynamicsReadback() { }

    static void append(StringBuilder report, BlockData data, JsonNode ratios) {
        report.append("## Dynamics\n\n")
                .append("| Channel | Processor | Threshold | Attack | Release | Hold | Knee | Ratio | State |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (int input = 0; input < 4; input++) {
            int address = 26 + 24 * input;
            var threshold = read(data, address + 6, 2);
            report.append("| In%c | Gate | %s | %s | %s | %s | -- | -- | %s |\n".formatted('A' + input,
                    cell(threshold, GATE_THRESHOLD_RAW_MAX, MiniDynamicsReadback::thresholdDb),
                    time(data, address, ATTACK_HOLD_RAW_MAX), time(data, address + 2, RELEASE_RAW_MAX),
                    time(data, address + 4, ATTACK_HOLD_RAW_MAX), state(threshold, GATE_THRESHOLD_RAW_MAX)));
        }
        for (int output = 0; output < 4; output++) {
            int address = 170 + 74 * output;
            var ratio = read(data, address, 1);
            var knee = read(data, address + 1, 1);
            var threshold = read(data, address + 6, 2);
            report.append("| Out%d | Compressor | %s | %s | %s | -- | %s | %s | %s |\n".formatted(output + 1,
                    cell(threshold, COMPRESSOR_THRESHOLD_RAW_MAX, MiniDynamicsReadback::thresholdDb),
                    time(data, address + 2, ATTACK_HOLD_RAW_MAX), time(data, address + 4, RELEASE_RAW_MAX),
                    cell(knee, 12, raw -> raw + " dB"), cell(ratio, RATIO_LIMIT, raw -> ratioCaption(ratios, raw)),
                    state(ratio, RATIO_LIMIT)));
        }
        report.append('\n');
    }

    private static OptionalInt read(BlockData data, int address, int width) {
        return new ReadLocation(address / 50, address % 50, width, 0).raw(data);
    }

    private static String time(BlockData data, int address, int max) {
        return cell(read(data, address, 2), max, raw -> (raw + 1) + " ms");
    }

    private static String thresholdDb(int raw) {
        return String.format(Locale.ROOT, "%.1f dB", (raw - 180) / 2.0);
    }

    private static String ratioCaption(JsonNode ratios, int raw) {
        return raw == RATIO_LIMIT ? "Limit" : ratios.path(raw).asText(UNKNOWN);
    }

    private static String cell(OptionalInt field, int max, IntFunction<String> display) {
        if (field.isEmpty()) return UNKNOWN;
        int raw = field.getAsInt();
        return "%s (raw %d)".formatted(raw <= max ? display.apply(raw) : UNKNOWN, raw);
    }

    private static String state(OptionalInt field, int max) {
        int raw = field.orElse(-1);
        if (raw < 0 || raw > max) return UNKNOWN;
        return raw == 0 ? "disabled" : "active";
    }
}
