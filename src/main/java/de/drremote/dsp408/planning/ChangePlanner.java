package de.drremote.dsp408.planning;

import de.drremote.dsp408.model.DeviceIdentity;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.Evidence;
import de.drremote.dsp408.parameters.ParameterDefinition;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ParameterProfile;
import de.drremote.dsp408.parameters.ParameterProfiles;
import de.drremote.dsp408.parameters.ParameterValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Pure comparison of saved parameter readings and requested target values. */
public final class ChangePlanner {
    private ChangePlanner() { }

    public static ChangePlan plan(String version, BlockData baseline, ChangeRequest request) {
        Objects.requireNonNull(version); Objects.requireNonNull(baseline); Objects.requireNonNull(request);
        if (!version.strip().equalsIgnoreCase(request.deviceVersion()))
            throw new IllegalArgumentException("Requested device_version differs from snapshot: " + request.deviceVersion() + " / " + version);
        var profile = ParameterProfiles.forVersion(version);
        boolean compact = DeviceIdentity.isCompactClassic(version);
        boolean v0104 = compact || "DSP408 V0104".equalsIgnoreCase(version.strip());
        var entries = new ArrayList<ChangePlan.Entry>();
        var groups = new HashMap<List<ParameterDefinition>, ChangePlan.Entry>();
        for (var change : request.changes()) {
            if (profile.isEmpty()) {
                entries.add(new ChangePlan.Entry(change, null, ChangePlan.Status.BLOCKED, "No confirmed parameter profile for this firmware"));
                continue;
            }
            var definition = profile.get().findDefinition(change.channelIndex(), change.kind());
            if (definition.isEmpty()) {
                entries.add(new ChangePlan.Entry(change, null, ChangePlan.Status.BLOCKED,
                        change.channel() + " " + change.kind().label() + " is unavailable on " + version));
                continue;
            }
            var parameter = definition.orElseThrow();
            var before = parameter.read(baseline);
            int targetRaw = v0104 && change.kind() == ParameterKind.DELAY
                    ? (int) (change.value() * 96.0) : change.writeRaw();
            ChangePlan.Status status;
            String reason;
            if (before.status() != ParameterValue.Status.CONFIRMED) {
                status = ChangePlan.Status.BLOCKED;
                reason = before.status() + ": " + before.detail();
            } else if (parameter.writeEvidence().level() != Evidence.Level.CONFIRMED) {
                status = ChangePlan.Status.BLOCKED;
                reason = "Unconfirmed write mapping";
            } else if (compact) {
                entries.add(planCompact(profile.get(), baseline, change, before, targetRaw, groups));
                continue;
            } else if (change.kind().valueToRaw(before.value()) == targetRaw) {
                status = ChangePlan.Status.UNCHANGED;
                reason = "Representable target value matches the starting value";
            } else {
                status = ChangePlan.Status.READY;
                reason = "Confirmed starting value and proven write format";
            }
            entries.add(new ChangePlan.Entry(change, before, status, reason, targetRaw));
        }
        return new ChangePlan(version, entries);
    }

    private static ChangePlan.Entry planCompact(ParameterProfile profile, BlockData baseline, ParameterChange change,
                                               ParameterValue before, int targetRaw,
                                               Map<List<ParameterDefinition>, ChangePlan.Entry> groups) {
        var members = CompactV0104Links.members(profile, baseline, before.definition());
        if (members.isEmpty())
            return new ChangePlan.Entry(change, before, ChangePlan.Status.BLOCKED, "Link group cannot be resolved", targetRaw);
        var values = members.stream().map(member -> member.read(baseline)).toList();
        if (values.stream().anyMatch(value -> value.status() != ParameterValue.Status.CONFIRMED))
            return new ChangePlan.Entry(change, before, ChangePlan.Status.BLOCKED, "Link group starting value is unconfirmed",
                    targetRaw, members);
        var first = groups.get(members);
        if (first != null && first.targetRaw() != targetRaw)
            return new ChangePlan.Entry(change, before, ChangePlan.Status.BLOCKED,
                    "Conflicting target for link group with " + first.change().channel(), targetRaw, members);
        if (first != null && first.status() == ChangePlan.Status.READY)
            return new ChangePlan.Entry(change, before, ChangePlan.Status.LINKED,
                    "Included in the write to " + first.change().channel(), targetRaw, members);
        boolean unchanged = values.stream().allMatch(value -> change.kind().valueToRaw(value.value()) == targetRaw);
        var status = unchanged ? ChangePlan.Status.UNCHANGED : ChangePlan.Status.READY;
        var reason = unchanged ? "Representable target value matches all affected channels"
                : "Confirmed starting values and proven write format";
        var entry = new ChangePlan.Entry(change, before, status, reason, targetRaw, members);
        groups.putIfAbsent(members, entry);
        return entry;
    }
}
