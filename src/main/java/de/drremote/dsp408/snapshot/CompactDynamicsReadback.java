package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.JsonNode;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.CompactDynamics;
import de.drremote.dsp408.parameters.CompactDynamics.Field;

final class CompactDynamicsReadback {
    private CompactDynamicsReadback() { }

    static void append(StringBuilder report, BlockData data, int outputs, JsonNode catalog) {
        report.append("\n## Dynamics\n\n")
                .append("Bypass shows the stored control state. Live activity comes from meter replies.\n\n")
                .append("| Channel | Processor | Threshold | Attack | Release | Hold | Knee | Ratio | Bypass |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        var ratios = catalog.at("/enums/compressor_ratios");
        for (int input = 0; input < 2; input++) {
            appendRow(report, data, "In" + (char) ('A' + input), input, CompactDynamics.GATE, ratios);
        }
        for (int output = 0; output < outputs; output++) {
            String name = "Out" + (output + 1);
            appendRow(report, data, name, output, CompactDynamics.COMPRESSOR, ratios);
            appendRow(report, data, name, output, CompactDynamics.LIMITER, ratios);
        }
    }

    private static void appendRow(StringBuilder report, BlockData data, String channel, int index,
                                  CompactDynamics kind, JsonNode ratios) {
        boolean gate = kind == CompactDynamics.GATE;
        boolean limiter = kind == CompactDynamics.LIMITER;
        report.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s |\n".formatted(
                channel, kind.label(),
                cell(data, index, kind, gate ? Field.GATE_THRESHOLD : Field.THRESHOLD, ratios),
                cell(data, index, kind, Field.ATTACK, ratios), cell(data, index, kind, Field.RELEASE, ratios),
                gate ? cell(data, index, kind, Field.HOLD, ratios) : "--",
                gate ? "--" : cell(data, index, kind, Field.KNEE, ratios),
                gate ? "--" : limiter ? "fixed Limit" : cell(data, index, kind, Field.RATIO, ratios),
                kind.bypass(kind.read(data, index, kind.bypassField()))));
    }

    private static String cell(BlockData data, int index, CompactDynamics kind, Field field, JsonNode ratios) {
        var word = kind.read(data, index, field);
        if (word.isEmpty()) return "unknown";
        int raw = word.getAsInt();
        return "%s (raw %d)".formatted(field.describe(raw, ratios), raw);
    }
}
