package de.drremote.dsp408.planning;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.parameters.Evidence;
import de.drremote.dsp408.parameters.ParameterKind;

import java.util.stream.Collectors;

/** Human and machine-readable views of the same offline plan. */
public final class ChangePlanReport {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private ChangePlanReport() { }

    public static String text(ChangePlan plan) {
        var report = new StringBuilder("DSP Raider change preview\nDevice: ")
                .append(plan.deviceVersion()).append("\nPreview – no transmission.\n\n");
        for (var entry : plan.entries()) {
            var change = entry.change();
            String before = entry.before() == null ? "unknown" : entry.before().display();
            report.append("%s %s [%s]: %s -> %s\n".formatted(change.channel(), change.kind().label(), entry.status(), before,
                    change.kind().format(entry.targetValue())));
            String requested = change.kind() == ParameterKind.MUTE ? change.kind().format(change.value())
                    : change.requestedValue().toString() + " " + change.kind().unit();
            report.append("  requested: %s; representable: %s; rounded: %s\n".formatted(requested,
                    change.kind().format(entry.targetValue()), rounded(entry) ? "yes" : "no"));
            report.append("  ").append(entry.reason()).append('\n');
            if (entry.affectedParameters().size() > 1)
                report.append("  Link group: ").append(entry.affectedParameters().stream()
                        .map(parameter -> parameter.channel()).collect(Collectors.joining(", "))).append('\n');
            var reading = entry.before();
            report.append("  Storage raw value: ").append(reading == null || reading.raw() == null ? "unknown" : reading.raw()).append('\n');
            report.append("  Read evidence: ").append(reading == null ? "unknown" : evidence(reading.definition().readEvidence())).append('\n');
            report.append("  Write evidence: ").append(reading == null ? "unknown" : evidence(reading.definition().writeEvidence())).append('\n');
            if (!entry.payloadHex().isEmpty()) report.append("  payload: ").append(entry.payloadHex()).append('\n');
        }
        report.append("\nready=%d unchanged=%d blocked=%d".formatted(plan.readyCount(), plan.unchangedCount(), plan.blockedCount()));
        if (plan.linkedCount() > 0) report.append(" linked=").append(plan.linkedCount());
        return report.append('\n').toString();
    }

    public static String json(ChangePlan plan) throws JsonProcessingException {
        var root = MAPPER.createObjectNode().put("schema_version", 1).put("type", "change_plan")
                .put("preview_only", true).put("device_version", plan.deviceVersion());
        var summary = root.putObject("summary").put("ready", plan.readyCount()).put("unchanged", plan.unchangedCount())
                .put("blocked", plan.blockedCount());
        if (plan.linkedCount() > 0) summary.put("linked", plan.linkedCount());
        var entries = root.putArray("entries");
        for (var entry : plan.entries()) {
            var change = entry.change();
            var row = entries.addObject().put("channel", change.channel()).put("parameter", change.kind().name().toLowerCase(java.util.Locale.ROOT))
                    .put("unit", change.kind().unit()).put("requested_value", change.requestedValue()).put("target_value", entry.targetValue())
                    .put("target_write_raw", entry.targetRaw()).put("rounded", rounded(entry))
                    .put("status", entry.status().name()).put("reason", entry.reason());
            if (entry.affectedParameters().size() > 1) {
                var affected = row.putArray("affected_channels");
                entry.affectedParameters().forEach(parameter -> affected.add(parameter.channel()));
            }
            var before = entry.before();
            row.put("before_status", before == null ? "UNKNOWN" : before.status().name());
            if (before != null && before.value() != null) row.put("before_value", before.value()); else row.putNull("before_value");
            if (before != null && before.raw() != null) row.put("before_storage_raw", before.raw()); else row.putNull("before_storage_raw");
            if (before != null) {
                row.set("read_evidence", MAPPER.valueToTree(before.definition().readEvidence()));
                row.set("write_evidence", MAPPER.valueToTree(before.definition().writeEvidence()));
            } else {
                row.putNull("read_evidence"); row.putNull("write_evidence");
            }
            if (entry.status() == ChangePlan.Status.READY) row.put("payload_hex", entry.payloadHex()); else row.putNull("payload_hex");
        }
        return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(root);
    }

    private static boolean rounded(ChangePlan.Entry entry) {
        return entry.change().differsFrom(entry.targetValue());
    }

    private static String evidence(Evidence evidence) {
        return evidence.level() + " " + evidence.source() + " (" + evidence.status() + ")";
    }
}
