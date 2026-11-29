# Status and next steps

[Overview](README.md) · [Architecture](ARCHITECTURE.md) · [Execution](EXECUTION.md)

As of 2026-11-28. The first three architecture stages are implemented.
Physical checks include FIR408 V0113P configuration reads and an Out8 gain
change and restoration. DSP204 and DSP206 crossover decoding and confirmed
gain, mute and delay writes on V0104 and V0104P were checked against
emulated manufacturer firmware.

## Available now

- Shared wire framing for Raider, proxy and OSGi controller; replaceable sessions
  and separate FIR analysis, diagnostics and uploads.
- Common CLI for reading, passive capture and offline analysis.
- Gain, mute and delay definitions for DSP204 and DSP206 V0104 and V0104P,
  DSP408 V0104, and FIR408 V0113P, with separate read and write evidence.
- DSP204 and DSP206 V0104 and V0104P crossover reads in snapshots and
  identity-based crossover write decoding in captures.
- Offline change previews with quantization, READY/UNCHANGED/BLOCKED and a strict
  JSON request format.
- DSPD compiler frontend and offline `check`; explicit `run` executes its checked
  AST after whole-source validation, with original source positions on failures.
- Checked DSPD `loadSnapshot`, `parameter`, `planChange` and `applyChanges` share
  the snapshot, parameter, planning and application models.
- Explicit `apply` and `applyChanges` validate fresh firmware/values, DSP ACKs and
  readback, stop at the first failure and retain partial results.

## Completed architecture stages

**1. Checked AST execution:** `CheckedDspScriptEngine` compiles before creating a
runtime. `DspdExecutor` walks that AST without reparsing source. Modern and legacy
forms, variables, `_`, inclusive descending loops, conversions and resource
cleanup have compatibility coverage. The separate original interpreter remains
available without automatic checking. There is no general bytecode compiler or
`compile` CLI command.

**2. Parameter-oriented DSPD:** saved snapshots expose gain/mute/delay readings,
including status and raw values. Pure `planChange` uses the same codecs and
rounding as the CLI preview. Inferred readings retain null parameter values;
identical encoded targets produce no write payload.

**3. Explicit application:** `ChangeApplier` rejects a blocked request before
live work, checks a fresh snapshot against all requested baseline values,
validates an ACK and full-snapshot readback per write, and retains APPLIED,
UNCHANGED, BLOCKED, FAILED and NOT_ATTEMPTED results. No retry or rollback is
provided. These checks bind firmware and requested values, not a unique physical
serial, and cannot make snapshots atomic against other writers.

## Remaining protocol and integration work

- Compare values directly with Editor V1.12. The
  [FIR408 audit](FIR408-LIBRARY-AUDIT.md) records the available device evidence.
- Extend [live validation](LIVE-VALIDATION.md) beyond the completed FIR408 V0113P
  raw-read and Out8 gain change/restoration test. Other parameter families,
  interrupted communication and concurrent writers still need dedicated checks.
  Automated tests use saved fixtures and injected sessions.
- Extend checked planning and application to further parameter families as
  their read and write evidence permits. Crossover decoding is already
  available for the classic compact models.
- Keep the published protocol source pin and automated builds current, and
  complete the owner's license decision. The local
  [verification script](../ci/verify.sh) requires the protocol source checkout;
  see [Contributing](../CONTRIBUTING.md#automated-verification).

Existing raw DSPD tools remain available for investigations. Firmware updates
and treating other firmware revisions as equivalent are outside this roadmap.
