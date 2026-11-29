package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.JsonNode;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.CompactDynamics;
import de.drremote.dsp408.parameters.CompactDynamics.Field;

import java.util.OptionalInt;

final class DynamicsReadback {
    private DynamicsReadback() { }

    static void appendCompact(StringBuilder report, BlockData data, int outputs, JsonNode catalog) {
        append(report, 2, outputs, catalog, (kind, index, field) -> kind.read(data, index, field));
    }

    static void appendDsp408(StringBuilder report, BlockData data, JsonNode catalog) {
        append(report, 4, 8, catalog, (kind, index, field) -> {
            int address = switch (kind) {
                case GATE -> 24 + 140 * index;
                case COMPRESSOR -> 654 + 104 * index;
                case LIMITER -> 664 + 104 * index;
            };
            return kind.readAt(data, address, field);
        });
    }

    private static void append(StringBuilder report, int inputs, int outputs, JsonNode catalog, WordReader fields) {
        report.append("\n## Dynamics\n\n")
                .append("Bypass shows the stored control state. Live activity comes from meter replies.\n\n")
                .append("| Channel | Processor | Threshold | Attack | Release | Hold | Knee | Ratio | Bypass |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
        var ratios = catalog.at("/enums/compressor_ratios");
        for (int input = 0; input < inputs; input++) {
            appendRow(report, fields, "In" + (char) ('A' + input), input, CompactDynamics.GATE, ratios);
        }
        for (int output = 0; output < outputs; output++) {
            String name = "Out" + (output + 1);
            appendRow(report, fields, name, output, CompactDynamics.COMPRESSOR, ratios);
            appendRow(report, fields, name, output, CompactDynamics.LIMITER, ratios);
        }
    }

    private static void appendRow(StringBuilder report, WordReader fields, String channel, int index,
                                  CompactDynamics kind, JsonNode ratios) {
        boolean gate = kind == CompactDynamics.GATE;
        boolean limiter = kind == CompactDynamics.LIMITER;
        report.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s |\n".formatted(
                channel, kind.label(),
                cell(fields, index, kind, gate ? Field.GATE_THRESHOLD : Field.THRESHOLD, ratios),
                cell(fields, index, kind, Field.ATTACK, ratios), cell(fields, index, kind, Field.RELEASE, ratios),
                gate ? cell(fields, index, kind, Field.HOLD, ratios) : "--",
                gate ? "--" : cell(fields, index, kind, Field.KNEE, ratios),
                gate ? "--" : limiter ? "fixed Limit" : cell(fields, index, kind, Field.RATIO, ratios),
                kind.bypass(fields.read(kind, index, kind.bypassField()))));
    }

    private static String cell(WordReader fields, int index, CompactDynamics kind, Field field, JsonNode ratios) {
        var word = fields.read(kind, index, field);
        if (word.isEmpty()) return "unknown";
        int raw = word.getAsInt();
        return "%s (raw %d)".formatted(field.describe(raw, ratios), raw);
    }

    @FunctionalInterface
    private interface WordReader {
        OptionalInt read(CompactDynamics kind, int index, Field field);
    }
}
