# Preparing changes offline

[Overview](README.md) · [CLI](CLI.md) · [Parameters](PARAMETERS.md) · [Execution](EXECUTION.md)

`plan` compares requested gain, mute and delay values with a saved snapshot.
The preview shows the starting value, requested value, representable target
value, rounding and prepared command bytes. It opens no device connection and
sends no commands.

Example from `tracks-dsp-raider` after [building](DEVELOPMENT.md#building):

```bash
java -jar target/dsp-raider.jar plan \
  --in src/test/resources/fixtures/fir408-example-snapshot.json \
  --changes examples/change-preview.json
```

The [example](../examples/change-preview.json) contains only simulated requests
against the synthetic snapshot. It does not change the reference:

- Out2 gain −3.04 dB is prepared as −3.0 dB.
- Out8 delay 20.004 ms is prepared as 20.000 ms.
- InD and InA mute ON can be prepared with confirmed starting values.
- Out3 gain −6 dB already matches the reference value and produces no command.

Default output is text. JSON with full numeric precision:

```bash
java -jar target/dsp-raider.jar plan \
  --in snapshot.json --changes changes.json --format json --out preview.json
```

`--out` is optional. Existing files are not overwritten. Network options and
`--apply` are unavailable for `plan`.

## Input file

```json
{
  "device_version": "FIR408 V0113P",
  "changes": [
    { "channel": "Out2", "parameter": "gain", "value": -3.04 },
    { "channel": "Out8", "parameter": "delay", "value": 20 },
    { "channel": "InD", "parameter": "mute", "value": true }
  ]
}
```

`device_version` must match the firmware determined from the snapshot's wire
data. Case and surrounding whitespace are ignored. DSP204 and DSP206
V0104 or V0104P, DSP408 V0104 and FIR408 V0113P have verified write definitions.
A request for a channel absent from that model receives its own blocked entry.

`changes` contains up to 36 entries; an empty array is allowed. Channels are
InA–InD and Out1–Out8; parameters are `gain`, `mute`, `delay`. Names are
case-insensitive. Numbers use dB for gain and ms for delay. Mute accepts numeric
0/1 or JSON false/true. Other fields and units are not allowed. Duplicate JSON
keys, multiple values for the same channel parameter, invalid values and
unknown names are rejected. An invalid request produces no partial preview.

## Status and rounding

| Status | Meaning | Payload |
| --- | --- | --- |
| READY | confirmed starting values, proven write format, at least one affected channel differs from the target | prepared, not sent |
| LINKED | another requested write in the same DSP204/206 link group sets this value | none |
| UNCHANGED | encoded target value matches the starting value | none |
| BLOCKED | starting value missing, invalid/unconfirmed, or firmware/write format unknown | none |

Comparison uses representable raw values. A request such as −6.01 dB therefore
produces UNCHANGED when −6.0 dB is already set. Mute compares the relevant
channel bit in the stored mask. Gain supports −60..12 dB and delay 0..680 ms.
Out-of-range values are rejected.

Delay on DSP204 and DSP206 V0104 or V0104P and DSP408 V0104 uses the
editor's integer truncation at 96 ticks/ms.
FIR408 V0113P delay rounds to the nearest tick. Both report the encoded
target. See [parameter encoding](PARAMETERS.md).

Request order is preserved. Available fields in a partial snapshot can be
evaluated; requested missing fields are BLOCKED. Existing blocks must contain
valid wire data and have the expected size. DSP204/206 previews also need the
link words and starting values of the affected group members. Requests for
different encoded values of a parameter in the same link group are blocked.
Identical encoded targets share one write.

## JSON output and exit codes

JSON has `schema_version: 1`, `type: "change_plan"`, `preview_only: true`,
`device_version`, `summary` and `entries`. Entries include:

- `before_value` and `before_status`: confirmed parameter value, or null with status.
- `before_storage_raw`: original storage value, including the entire mask for mute.
- `requested_value`, `target_value`, `target_write_raw`, `rounded`: request and actual encoding.
- `read_evidence`, `write_evidence`: separate evidence, possibly null.
- `status`, `reason`, `payload_hex`: assessment and, for READY, prepared payload.
- `affected_channels`: all channels in a DSP204/206 link group, when a group has multiple members.

The summary includes `linked` when the plan has LINKED entries. `ready` counts
actual prepared payloads.

A valid preview returns exit code 0 even if some entries are BLOCKED. Invalid
options or invalid parameter requests return 2; file/JSON/snapshot read errors
return 1. Errors produce no output file.

The preview refers to saved state and executes nothing. Explicit CLI `apply`
and checked DSPD `applyChanges` now use the same planner in a separate active
workflow. They accept a baseline plus the original change request, not this
preview JSON; they check fresh firmware/requested values, validate ACKs and
confirm targets by full-snapshot readback. A blocked request is rejected as a
whole. Failures retain partial results and do not roll back earlier effects.
See [Execution](EXECUTION.md#apply-a-change-request). `plan` itself remains
offline and has no `--apply` option.
