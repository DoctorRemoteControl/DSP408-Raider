package de.drremote.dsp408.planning;

import de.drremote.dsp408.parameters.ParameterDefinition;
import de.drremote.dsp408.parameters.ParameterValue;
import de.drremote.dsp408.protocol.Hex;

import java.util.List;

/** A preview only. This value object has no execution operation. */
public record ChangePlan(String deviceVersion, List<Entry> entries) {
    public ChangePlan { entries = List.copyOf(entries); }

    public enum Status { READY, LINKED, UNCHANGED, BLOCKED }

    public record Entry(ParameterChange change, ParameterValue before, Status status, String reason, int targetRaw,
                        List<ParameterDefinition> affectedParameters) {
        public Entry {
            affectedParameters = List.copyOf(affectedParameters);
        }

        public Entry(ParameterChange change, ParameterValue before, Status status, String reason, int targetRaw) {
            this(change, before, status, reason, targetRaw, List.of());
        }

        public Entry(ParameterChange change, ParameterValue before, Status status, String reason) {
            this(change, before, status, reason, change.writeRaw());
        }

        public double targetValue() {
            return change.kind().rawToValue(targetRaw);
        }

        public byte[] payload() {
            return status == Status.READY ? change.kind().writeRawPayload(before.definition().wireSelector(), targetRaw) : new byte[0];
        }

        public String payloadHex() {
            return Hex.bytes(payload());
        }
    }

    public long readyCount() { return count(Status.READY); }
    public long linkedCount() { return count(Status.LINKED); }
    public long unchangedCount() { return count(Status.UNCHANGED); }
    public long blockedCount() { return count(Status.BLOCKED); }
    private long count(Status status) { return entries.stream().filter(entry -> entry.status() == status).count(); }
}
