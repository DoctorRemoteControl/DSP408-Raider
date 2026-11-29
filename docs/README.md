# DSP Raider documentation

Commands in these guides run from the Raider checkout unless they specify a
different working directory. Bash uses `\` for line continuation. In PowerShell,
put commands on one line or use its continuation syntax.

## Start with your task

| I want to… | Start here |
| --- | --- |
| build and try it without hardware | [Project README](../README.md#quick-start-without-a-dsp) |
| look up a command or its exit code | [CLI reference](CLI.md) |
| read the DSP or record GUI traffic | [Workflows](WORKFLOWS.md) |
| build on Windows or read a DSP over USB | [Windows USB](USB-WINDOWS.md) |
| record or analyze raw USB transfers | [Passive USB capture](USB-CAPTURE.md) |
| connect my own stream/control client | [Proxy interfaces](https://github.com/DoctorRemoteControl/dsp408-proxy/blob/main/PROTOCOL.md) |
| write a DSPD script | [DSPD syntax](../DSPD-SYNTAX.md) |
| understand what the compiler can check | [DSPD check](DSPD-CHECK.md) |
| execute a checked script or apply parameter changes | [Execution](EXECUTION.md) |
| prepare changes with old/new values | [Change preview](CHANGE-PREVIEW.md) |
| assess confidence in a read position or unit | [Parameters and evidence](PARAMETERS.md) |
| extend the code | [Development](DEVELOPMENT.md) and [Architecture](ARCHITECTURE.md) |
| choose the next work | [Roadmap](ROADMAP.md) |
| contribute and reproduce verification | [Contributing](../CONTRIBUTING.md) |

## Scope

The [live validation record](LIVE-VALIDATION.md) documents checked raw reads and
one verified Out8 gain change/restoration on FIR408 V0113P.

`check`, `decode`, `diff`, `plan` and `usb-decode` work offline. `capture`
receives the proxy's stream. `connect`, `identify` and `dump` support a proxy
session or direct USB on Linux and Windows. `run` compiles the whole script
before executing it. Script device operations use the proxy. Explicit
`apply` and checked DSPD `applyChanges` can write confirmed parameters through
the proxy using fresh-state checks, ACK validation and readback. Linux direct
USB application is limited to Out8 gain on FIR408 V0113P. Windows direct USB
is read-only.

The key distinction is that **checking**, **preparing** and **executing** are
separate operations. `plan` remains offline. `apply` consumes the same pure
planner through a separate active workflow; raw writers do not automatically
use it. See [Execution](EXECUTION.md) for partial failure handling and limits.

## Sources

[DSPINFO.md](../DSPINFO.md) collects earlier DSP408 V0104 observations.
The [distributed examples](../examples/) and
[fixture directory](../src/test/resources/fixtures/) cover offline workflows.
Historical capture references in the catalogs identify private sources.
