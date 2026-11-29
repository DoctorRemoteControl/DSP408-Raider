# Workflows

[Overview](README.md) · [CLI reference](CLI.md) · [Parameters and evidence](PARAMETERS.md)

Run commands from the Raider project. Output files such as `before.json` and
`frames.json` must be new; use a separate directory or filename for each
experiment.

## 1. Start without hardware

After [building](DEVELOPMENT.md#building), use the supplied inputs to explore
the compiler, decoder and change planning:

```bash
java -jar target/dsp-raider.jar check --in examples/offline-run.dspd
java -jar target/dsp-raider.jar run --in examples/offline-run.dspd
java -jar target/dsp-raider.jar run --in examples/offline-parameters.dspd
java -jar target/dsp-raider.jar decode --in src/test/resources/fixtures/fir408-example-snapshot.json
java -jar target/dsp-raider.jar diff \
  --before src/test/resources/fixtures/fir408-example-snapshot.json \
  --after src/test/resources/fixtures/fir408-example-snapshot.json
java -jar target/dsp-raider.jar plan \
  --in src/test/resources/fixtures/fir408-example-snapshot.json \
  --changes examples/change-preview.json
```

Expect a valid check, a FIR408 V0113P report, no raw change when comparing the
same file, checked-script output and a preview with four READY entries and
one UNCHANGED entry. The preview uses simulated requests. The offline scripts
use the synthetic snapshot or local values. Use the older `offline-check.dspd`
with `check` when working offline because it contains `connect`.

## 2. Read current state

### Through the proxy

Start the proxy in its own open terminal with stream and control enabled. Set
the target to your DSP address and port. [Proxy startup](https://github.com/DoctorRemoteControl/dsp408-proxy#start-for-raider)

Run the following commands in a second terminal in the Raider project. They
use the local proxy defaults.

```bash
java -jar target/dsp-raider.jar connect
java -jar target/dsp-raider.jar identify --out identity.json
java -jar target/dsp-raider.jar dump --out before.json
java -jar target/dsp-raider.jar decode --in before.json --out before-report.md
```

Control establishes a device session as needed and reuses a ready session.
The original editor is optional for these reads. When the proxy runs on another
computer, pass its reachable stream and control addresses to Raider as separate
host and port arguments. Replace `192.0.2.10` with the proxy address and use the
ports that it listens on.

```sh
java -jar target/dsp-raider.jar identify --stream-host 192.0.2.10 --stream-port 19081 --control-host 192.0.2.10 --control-port 19082
```

### Directly over USB

On Linux or Windows, run the commands below with the DSP attached to the same
computer as Raider. Use a new filename for the output snapshot.

```sh
java -jar target/dsp-raider.jar usb-devices
java -jar target/dsp-raider.jar identify --transport usb
java -jar target/dsp-raider.jar dump --transport usb --out before-usb.json
```

With more than one matching interface, add `--usb-device` followed by the
Linux path or Windows `selector` reported by `usb-devices`. Linux requires
read/write access to the HID node. [USB options](CLI.md#commands-and-options)

The dump chooses its block range from the detected model. An unknown model
requires an explicit `--end-block` for raw collection. Use the reported identity
to select firmware-specific field evidence.

A saved reference dump shows state at the time it was captured. Later change
decisions require a fresh dump from the relevant device. Partial failures with
`ok: false` remain diagnostic evidence.

## 3. Record traffic passively

`capture` records the proxy event stream while the editor or another client
communicates with the DSP. To analyze FIR408 V0113P traffic with its field
catalog, run the following commands.

```bash
java -jar target/dsp-raider.jar capture --out frames.json --duration-ms 15000
java -jar target/dsp-raider.jar decode \
  --in frames.json --lib DspLib-408-fir.json --out capture-report.md
```

For DSP408 traffic, select the appropriate `DspLib-408.json` instead. Explicit
library selection prevents a mapping from being adopted solely because of a
filename or assumed device family.

An empty capture can be correct when nobody communicates with the DSP during
the time window. The proxy must stay open throughout recording.

For raw USB transfers, record with Linux usbmon or Windows USBPcap and use
`usb-decode` on the saved PCAP or PCAPNG. Direct `identify` and `dump` use the
HID session for read requests and return structured responses. [Passive USB capture](USB-CAPTURE.md)

## 4. Compare with the original Windows software

The original software is supplied as a Windows EXE. Direct GUI value comparison
and running the firmware updater have not been performed in the Linux workflow
so far. A firmware update is not required for the steps described here.

For GUI capture, the original software must use the proxy as its DSP target:

```text
Windows editor → Proxy GUI listener :9761 → DSP :9761
Raider capture → Proxy stream       :19081
Raider dump    → Proxy control      :19082 + Stream :19081
```

On the same computer, the GUI can use `127.0.0.1:9761`. On another Windows
computer, `127.0.0.1` refers to that computer's own loopback interface; use the
reachable address of the proxy computer and bind its GUI listener accordingly
with `--listen-host`. Stream and control can remain local if Raider continues
to run on the proxy computer.

Build evidence for a mapping step by step:

1. Record the firmware identity and initial GUI value; read a `before` snapshot.
2. Start capture, change exactly one agreed GUI value and record the displayed
   target value.
3. After capture ends, read a second `after` snapshot.
4. Analyze write traffic and compare the snapshots:

   ```bash
   java -jar target/dsp-raider.jar diff --before before.json --after after.json --out comparison.txt
   ```

5. Document channel, unit, raw bytes, block/data offset, firmware and source
   paths. Check further values and both directions before treating a scale or
   bit mapping as confirmed.

An observed write command does not confirm a read position. For mute, the
specific bit must be distinguished from unchanged neighboring bits. The
[parameter documentation](PARAMETERS.md) lists currently confirmed fields.
The November 26 bench verified all twelve FIR mute mappings used by the Raider
profile. The [FIR408 audit](FIR408-LIBRARY-AUDIT.md) records the evidence.

## 5. Prepare changes

Create your own change file following the [schema](CHANGE-PREVIEW.md) and check
it against the saved current dump:

```bash
java -jar target/dsp-raider.jar plan \
  --in before.json --changes changes.json --format json --out preview.json
```

READY means matching bytes with a proven starting value have been prepared.
UNCHANGED produces no command; neither does BLOCKED. This preview executes
nothing. Explicit application is a separate step described below. The old
writer and raw DSPD writes retain their independent active behavior.

## 6. Explicitly apply a request

With the intended device connected through the proxy, use your own fresh
`before.json` baseline and a reviewed `changes.json` request:

```bash
java -jar target/dsp-raider.jar apply \
  --in before.json --changes changes.json --format json --out application.json
```

This command can write parameters. It reads the original request, not
`preview.json`. A single BLOCKED field rejects the entire application before
CLI session creation. A valid request must match fresh firmware and all
requested baseline values, including unchanged ones. Each transmitted change
requires an actual DSP ACK and full-snapshot target readback. A nonempty
all-UNCHANGED request checks fresh state but sends no parameter writes; an
empty request does neither.

Read the report and exit code together. `write_attempted: true` may mean a
FAILED entry already affected the device. Earlier APPLIED entries remain
recorded, later READY entries remain NOT_ATTEMPTED, and there is no retry or
rollback. Firmware/value checks do not identify a unique physical serial;
snapshots are not atomic against other writers.

The application workflow uses injected sessions in automated tests. The
FIR408 V0113P live integration test verified one Out8 gain change and
restoration through the proxy. See [Execution](EXECUTION.md) and the
[live validation record](LIVE-VALIDATION.md).

## Troubleshooting

| Observation | Next step |
| --- | --- |
| `dsp408-protocol` missing in an individual build | Build the shared workspace or install the library with Maven first |
| Stream/control unreachable | Both listener pairs configured? Ports match? Proxy terminal still open? |
| GUI reaches the DSP but Raider does not | Distinguish GUI port 9761 from stream/control ports 19081/19082 |
| Empty capture | Check traffic during the time window; GUI must connect through the proxy |
| Capture ends with EOF | Check proxy and connection; a disconnect is not an empty successful capture |
| Dump or offline read fails | Check exit code, `ok`, wire checksum and profile; do not alter preserved raw files to make them fit |
| `plan` contains BLOCKED | Check evidence status and required block data; read the entry's details |
| `check` succeeds but runner fails | Static checking proves neither runtime data, reachability nor ACKs |
| `apply` rejects the baseline | Re-read current firmware/requested values; inspect the report before changing the request |
| `apply` fails after a write attempt | Inspect partial results and actual device state; there is no rollback or automatic retry |

Retain original captures, JSON libraries and `.dspd` scripts. Add corrections
to an interpretation with source references; do not rewrite the underlying
raw data for that purpose.
