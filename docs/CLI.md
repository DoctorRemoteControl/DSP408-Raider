# CLI reference

[Overview](README.md) · [Workflows](WORKFLOWS.md) · [Development](DEVELOPMENT.md)

Run all commands from the Raider checkout after building. The current common
entry point is `target/dsp-raider.jar`. Older imported JARs in the project root
are not updated by the build.

```bash
java -jar target/dsp-raider.jar --help
```

## Commands and options

`usb-devices` lists local HID interfaces on Linux and Windows. `capture`
receives proxy events. `usb-decode` analyzes previously recorded USB transfers
in a PCAP or PCAPNG file. [Passive USB capture](USB-CAPTURE.md)

| Command | Required options | Other options | Access |
| --- | --- | --- | --- |
| `check` | `--in script.dspd` | `--format text\|json`, `--out` | offline |
| `run` | `--in script.dspd` | proxy options | script-dependent; can be active |
| `apply` | `--in baseline.json`, `--changes changes.json` | proxy or Linux USB options, `--format text\|json`, `--out` | active parameter application |
| `decode` | `--in snapshot-or-capture.json` | `--lib`, `--out` | offline |
| `diff` | `--before`, `--after` | `--out` | offline |
| `plan` | `--in snapshot.json`, `--changes changes.json` | `--format text\|json`, `--out` | offline |
| `connect` | none | proxy or USB options, `--out` | establish a device session |
| `identify` | none | proxy or USB options, `--out` | read identity/system |
| `dump` | none | proxy or USB options, `--end-block`, `--out` | read configuration |
| `capture` | `--out frames.json` | `--stream-host`, `--stream-port`, `--duration-ms` | passive stream only |
| `usb-devices` | none | `--vid`, `--pid`, `--out` | Linux sysfs or Windows HID enumeration |
| `usb-decode` | `--in trace.pcap`, `--bus`, `--device` | `--lib`, `--out` | offline |

Proxy options are `--stream-host` and `--stream-port` (default
`127.0.0.1:19081`), `--control-host` and `--control-port` (default
`127.0.0.1:19082`), plus `--verbose`. They apply to `connect`, `identify`, `dump`, `run` and
`apply`. `capture` uses only the two stream options.
The [proxy](https://github.com/DoctorRemoteControl/dsp408-proxy#start-for-raider) must have its
corresponding listeners explicitly enabled.

`connect`, `identify` and `dump` accept `--transport usb` on Linux and Windows.
With one compatible device, Raider can select it automatically. To select a
device explicitly, pass the `path` from `usb-devices` on Linux or the
`selector` on Windows to `--usb-device`. Windows selectors start with `hid:`
followed by 64 lowercase hexadecimal characters. USB device reads send HID
requests, so on Linux the account needs read and write access to the hidraw
node. See the [Windows commands](USB-WINDOWS.md#read-the-device-with-raider).

Specify options as `--name value`. Unknown, duplicate or command-inappropriate
options are rejected. Ports range from 1..65535. Numeric CLI options accept
decimal and `0x` hexadecimal numbers. `--help` or `-h` displays help without
operating the device.

## Check, analyze and plan offline

These examples use only supplied files:

```bash
java -jar target/dsp-raider.jar check --in examples/offline-check.dspd
java -jar target/dsp-raider.jar check --in examples/offline-check.dspd --format json
java -jar target/dsp-raider.jar decode --in src/test/resources/fixtures/fir408-example-snapshot.json
java -jar target/dsp-raider.jar diff \
  --before src/test/resources/fixtures/fir408-example-snapshot.json \
  --after src/test/resources/fixtures/fir408-example-snapshot.json
java -jar target/dsp-raider.jar plan \
  --in src/test/resources/fixtures/fir408-example-snapshot.json \
  --changes examples/change-preview.json --format json
```

Comparing the same file produces no change. The preview has four READY
entries and one UNCHANGED entry. It sends nothing.

`check` checks the complete source, including unexecuted branches. The report
contains source positions. Functions are not invoked even when the script
contains `connect`, `write`, `sleep` or `saveText`.
Limits and JSON format: [DSPD check](DSPD-CHECK.md).

`decode` recognizes a capture by its `type: "capture"` field and also accepts
a successful snapshot. DSP204 and DSP206 V0104/V0104P, DSP408 V0104/V0104P,
FIR408 V0113P/V0115P, `4x4MINI V010`, `4x4MINIPRO V010` and saved Matrix v1.0
snapshots report linked peers, the mask owner and the original stored word
for each physical channel. The earliest channel in a valid group holds its
members' bits. The followers store zero. An incomplete or contradictory bank
reports unknown group membership and retains the available raw words. Each
bank is checked independently. The detailed FIR408 V0113P tables require
complete configuration memory. A partial snapshot still shows the link table
and a raw block overview.
DSP408 V0104 also shows global EQ bypass masks, the delay display unit, matrix
routing and gain for Out1–Out8, and high-pass and low-pass filters for all
twelve channels. The crossover table shows the stored frequency, active slope
or bypass, and raw positions.
Bypassed filters retain their frequency. Mode zero supplies no slope.
DSP204 and DSP206 V0104 and V0104P show the same crossover fields using
their compact memory layout and two inputs with four or six outputs.
Their matrix reports display the two active route bits, the full stored
route word and both mix gains for every output. An observed compact identity
and the classic catalog also enable decoding of matrix routing and gain
writes in captures. Compact input gate and output compressor and limiter
records also appear in dumps. Matching captures decode the three write
forms after observing the compact identity. The report distinguishes stored
bypass settings from activity in meter replies.
The PEQ table includes frequency, gain, Q, filter type and band bypass for
eight bands per input and nine per output. Channel-wide PEQ bypass is shown
in its own table. With the classic catalog and a preceding device identity
for the same address, captures decode the compact per-band and channel-wide
PEQ writes as well.
The DSP408 V0104 matrix shows the full 16-bit route word, the inputs selected
by bits 0–3 and the four stored gains per output in dB with their raw values. Gain words
above 280 are marked invalid and retain their raw values. Use
`--lib DspLib-408.json` to select an explicit V0104 catalog. Fields that depend
on missing blocks are shown as unknown. All profiles retain a raw block overview
where applicable. `diff` can also reveal missing, added and differently sized
blocks. Semantic comparison requires the same documented firmware profile.

A capture with a preceding identity reply for the same wire address can
also show meter replies from DSP204, DSP206 or DSP408 V0104 and V0104P. Each decoded
physical channel shows the original editor's dB scale and CLIP state. The
wire truncates the amplitude and leaves CLIP unknown at the boundary.
Outputs show the raw compressor and limiter events and the combined panel
LIMIT. An active event's LIMIT requires an observed configuration request
and matching reply for that output. The decoder drops earlier settings on
potential writes or session changes in the capture. With neither event
active, LIMIT is off. The report always retains the original reply bytes.
The meter decoder works with or without `--lib`.

Captures with `4x4MINI V010` or `4x4MINIPRO V010` have eight meter slots.
Their readings use the original editor's unsigned Q27 level conversion.
Raider reports the combined input signal and CLIP GPIO states separately.
On outputs, the raw activity bit and the editor LIMIT indicator are
separate fields. The editor indicator also needs the output ratio byte
from an observed configuration reply. Individual CLIP states are unknown.
The shared Mini Pro/Amp updater does not identify the amplifier SKU.

For the two Mini profiles, a snapshot reports the current configuration name
from the first block. The capture decoders can label the recall, name and store
requests and the addressed active slot reply when they have the corresponding
device identity. The reply supplies separate evidence of the active slot.
[Mini preset traffic and capture limits](USB-CAPTURE.md#mini-presets)

For DSP408 V0104 captures, the classic catalog labels validated recall and
preset-name requests. The FIR408 V0113P catalog has separate slot and directory
evidence from original-editor and bench captures. Select the catalog for the
observed identity. [Classic catalog](../DspLib-408.json) · [FIR408 catalog audit](FIR408-LIBRARY-AUDIT.md)

For the `8x8Matrix V010` prefix accepted by the Matrix v1.0 editor, a
59-byte meter reply shows eight inputs, eight outputs and the effect
channel. The report labels this as the editor format and shows the raw
compressor activity for outputs and effect. The editor LIMIT indicator
also uses the physical output ratio or the effect enable word from a
matched configuration read. Without that setting, an active raw bit
leaves editor LIMIT unknown. Physical CLIP is unknown. The Matrix decoder
is based on the original Windows editor.

When decoding a capture with a FIR408 V0113P catalog, the crossover write
decoder recognizes output selectors and reports the Q byte. The historical
short form can change the stored Q, even if the DSP acknowledges the write.
The same catalog identifies same-direction channel copy requests (`0x2A`)
and individual link mask writes (`0x3B`). A snapshot supplies the readback
needed to validate the resulting groups.
With `--lib DspLib-408.json`, an observed DSP204 or DSP206 V0104/V0104P
identity selects the compact format for crossover, gain, mute and delay
requests at that device address. Selector 2 is Out1. Values beyond the
physical channel range or the editor's parameter ranges are reported as
unknown.

`dump` uses the recognized device identity to select the configuration range.
DSP408 V0104 reads through `0x1C` with 48 data bytes in the last block.
FIR408 V0113P and V0115P read through `0x1F` with six data bytes in the last block.
Both use 50 data bytes per preceding block. For `plan` and `apply`, the
[parameter guide](PARAMETERS.md) lists supported changes and the evidence
required for each profile.

For captures, an explicitly selected field library supplements raw frame and
identity-based analysis with catalog-specific command decoding.

```bash
java -jar target/dsp-raider.jar decode \
  --in frames.json --lib DspLib-408-fir.json --out capture-report.md
```

`--lib` does not enable automatic device detection or modify the library.
The [change preview](CHANGE-PREVIEW.md) describes change request format,
rounding and evidence status.

## Execute a checked script or apply changes

```bash
java -jar target/dsp-raider.jar run --in examples/offline-run.dspd
java -jar target/dsp-raider.jar run --in examples/offline-parameters.dspd
```

`run` compiles the entire source before creating its runtime. Any compile error
prevents script functions; a later runtime failure retains its source position
but does not undo previous effects. `run` prints script output to stdout and
accepts no `--out` or `--format`. The two examples above are offline; other
scripts can perform real device operations, file writes and waits.
`examples/offline-check.dspd` contains `connect` and is intended for `check`,
not as an offline execution example.

With your own fresh baseline/request and a running proxy, explicit `apply` is:

```bash
java -jar target/dsp-raider.jar apply \
  --in before.json --changes changes.json --format json --out application.json
```

It rejects any blocked field before creating a CLI session, checks fresh firmware
and every requested baseline value, then validates ACK and full-snapshot readback
for each write. It stops at the first failure and retains partial results.
Direct USB application on Linux supports **Out8 gain on FIR408 V0113P** and
checks the entire request before opening the USB device. See the
[USB example](EXECUTION.md#apply-a-change-request).
UNCHANGED entries write nothing; an empty request succeeds without live reads
or writes. Firmware/value checks do not identify a unique physical device, and
snapshots are not atomic against other writers. There is no retry or rollback.
See [Execution](EXECUTION.md) for the result schema, statuses, failure effects
and the equivalent checked DSPD `applyChanges` function.

## Read the device and record the stream

The following commands use a running proxy by default. `connect` establishes or
reuses a ready session. `identify` and `dump` read the handshake, identity and system
information; they do not reset an existing session or write parameters or
presets.

```bash
java -jar target/dsp-raider.jar connect
java -jar target/dsp-raider.jar identify
java -jar target/dsp-raider.jar dump --out snapshot.json
java -jar target/dsp-raider.jar capture --out frames.json --duration-ms 5000
```

| Detected model | Default `dump` range |
| --- | --- |
| DSP204 V0104 / V0104P | 0x00..0x0E |
| DSP206 V0104 / V0104P | 0x00..0x12 |
| DSP408 | 0x00..0x1C |
| FIR408 | 0x00..0x1F |
| 4x4MINI V010 / 4x4MINIPRO V010 | 0x00..0x09 |
| unknown | explicit `--end-block` required |

`--end-block` always reads from block 0 and allows 0..31 inclusive. Model
detection for a dump and exact firmware approval for a parameter catalog are
separate decisions. A readable model does not by itself have confirmed
gain/mute/delay mappings. A DSP408 V0104 configuration contains 28 blocks of
50 data bytes and 48 data bytes in block `0x1C`. The DSP204 and DSP206 V0104/V0104P
final blocks contain 24 and 28 data bytes respectively. Decode, plan and apply
validate the size and index of each supplied block for these models. Decode
and plan can work with partial snapshots. Checked DSP204/206 application
requires a full baseline. An explicit dump range can still collect additional
addresses for raw inspection.

The FIR408 reference dump contains 31 blocks of 50 data bytes and a final
block of 6 data bytes.

Snapshots are validated against their wire bytes: checksum, payload, command,
block index and any metadata must agree. A JSON flag `checksum_ok: true` does
not replace this validation. A failed online dump outputs its partial state
with `ok: false`; exit code 1 is retained. Such error documents are not valid
successful offline inputs.

`capture` sends no DSP commands and opens no control channel. Duration defaults
to 5000 ms, with 1..60000 ms allowed. An empty capture is valid when the stream
stays open but has no traffic. A premature disconnect or invalid frame is an
error. See [Workflows](WORKFLOWS.md) for GUI setup details.

## Output and exit codes

Without `--out`, the report appears on stdout. With `--out`, a new UTF-8 file is
written, missing parent directories are created and stdout reports its location.
Existing files are not replaced. This applies to common CLI report output;
`run` has no `--out`, and older tools or DSPD save functions retain their own
file behavior.

For `apply`, a failure to save after device work preserves the complete report
on stdout and returns 1. Cleanup failures preserve the original application
reason as well as the cleanup error. See [Execution](EXECUTION.md#results-and-partial-failures).

| Exit code | Meaning |
| --- | --- |
| 0 | command succeeded; for `plan`, even with BLOCKED entries |
| 1 | execution/file/connection failure, static DSPD error, or failed/blocked `apply` |
| 2 | invalid CLI options or invalid `plan`/`apply` parameter request |

An invalid script can still save a `check` report with exit code 1. A failed
`dump` can also save partial state. Automation must therefore consider both
the exit code and report contents. Failed applications can also save their
partial result; `write_attempted: true` may indicate effects even when FAILED.
`check`, `plan` and `apply` offer `--format text|json`; `dump`/`identify`
produce JSON, `decode`/`diff` produce text, `capture` produces JSON and `run`
prints script output.

## Existing separate tools

Maven produces six executable Raider JARs in `target/`:

| JAR | Entry point / behavior |
| --- | --- |
| `dsp-raider.jar` | common CLI documented here |
| `tracks-dsp-reader-all.jar` | existing reader; resets the session, default range 0x00..0x1C |
| `tracks-dsp-writer-all.jar` | active writer; can send DSP commands |
| `tracks-dsp-script-all.jar` | existing DSPD interpreter; `--file` executes the script |
| `tracks-dsp-emulator-all.jar` | separate meter emulator |
| `tracks-dsp-gui-write-decode-all.jar` | continuous passive GUI write decoder |

Help for these separate tools explains their own options:

```bash
java -jar target/tracks-dsp-reader-all.jar --help
java -jar target/tracks-dsp-writer-all.jar --help
java -jar target/tracks-dsp-script-all.jar --help
java -jar target/tracks-dsp-gui-write-decode-all.jar --help
java -cp target/dsp-raider.jar de.drremote.dsp408.raw.DspRawWriteTool --help
```

The raw writer has no separate shaded JAR entry point and speaks binary TCP
directly. `ReadTool` and `WriteTool` remain compatibility facades for Java
callers. New offline workflows start with the common CLI.

The common CLI provides checked `run` and explicit `apply`; there is no
`compile` subcommand or general bytecode compiler. The separate interpreter
performs no automatic compiler check, and existing writers use no automatic
`plan`/`apply` workflow.
