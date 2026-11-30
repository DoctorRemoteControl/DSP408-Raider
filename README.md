# DSP Raider

[![Verify](https://github.com/DoctorRemoteControl/DSP408-Raider/actions/workflows/verify.yml/badge.svg)](https://github.com/DoctorRemoteControl/DSP408-Raider/actions/workflows/verify.yml)

Java CLI for reading t.racks DSP configuration, decoding recorded traffic and
comparing snapshots. Raider also checks and runs DSPD scripts and can plan or
apply confirmed gain, mute and delay changes. Decoding depends on the model and
firmware identified in the snapshot or capture. [Firmware and evidence](docs/CLI.md#check-analyze-and-plan-offline)

**Mini and Mini Pro over USB.** For `4x4MINI V010` and `4x4MINIPRO V010`,
start with [direct USB reads](#read-or-capture-a-live-device). Raider can save
all ten configuration blocks and decode the settings, preset name and link
groups. It can also label observed preset requests and replies in
[saved traffic](docs/USB-CAPTURE.md#mini-presets). Raider's checked USB `apply`
covers FIR408 V0113P Out8 gain on Linux. [Checked application](docs/EXECUTION.md#apply-a-change-request)

## Quick start without a DSP

Use JDK 21, Maven, Git and Bash for the standalone build. A Maven repository
must provide the third-party dependencies on the first build. From a directory
for both source checkouts, run the following commands. The protocol commit
in [`ci/protocol-revision`](ci/protocol-revision) must be available in that
checkout. Windows users can follow the [PowerShell build](docs/USB-WINDOWS.md#build-the-jar-in-powershell).

```bash
git clone https://github.com/DoctorRemoteControl/dsp408-protocol.git
git clone https://github.com/DoctorRemoteControl/DSP408-Raider.git
cd DSP408-Raider
git -C ../dsp408-protocol checkout --detach "$(cat ci/protocol-revision)"
bash ci/verify.sh
```

The script installs the pinned `dsp408-protocol` and `dsp408-usb-hid` modules
in the local Maven repository before building Raider. For an existing
multi-project workspace, see [Development](docs/DEVELOPMENT.md#building).

Run these examples from the Raider checkout after building.

```bash
java -jar target/dsp-raider.jar --help
java -jar target/dsp-raider.jar check --in examples/offline-run.dspd
java -jar target/dsp-raider.jar run --in examples/offline-run.dspd
java -jar target/dsp-raider.jar run --in examples/offline-parameters.dspd
java -jar target/dsp-raider.jar decode --in src/test/resources/fixtures/fir408-example-snapshot.json
java -jar target/dsp-raider.jar plan \
  --in src/test/resources/fixtures/fir408-example-snapshot.json \
  --changes examples/change-preview.json
```

The example snapshot contains synthetic FIR408 V0113P blocks. All these
examples run offline. The `plan` command previews changes to that snapshot.

## Read or capture a live device

For a DSP connected directly over USB on Linux or Windows, start with discovery
and identity, then save and decode a configuration snapshot.

```sh
java -jar target/dsp-raider.jar usb-devices
java -jar target/dsp-raider.jar identify --transport usb
java -jar target/dsp-raider.jar dump --transport usb --out snapshot.json
java -jar target/dsp-raider.jar decode --in snapshot.json
```

With multiple devices, pass the Linux HID path or Windows `selector` from
`usb-devices` as `--usb-device`. Linux hardware tests verified configuration
reads on DSP408 V0104 and FIR408 V0113P. Windows CI verifies native library
loading and HID enumeration. A physical DSP exchange on Windows remains
unverified. Firmware replay and synthetic USB tests cover the Mini and Mini Pro
dump layout and decoded fields. [USB guide and Mini readback](docs/USB-WINDOWS.md#read-the-device-with-raider)

For a networked DSP, start the proxy with both JSON listeners enabled. Raider's
default addresses are `127.0.0.1:19081` for stream and `127.0.0.1:19082` for
control. With this setup, run `identify` or `dump` without `--transport usb`.
[Proxy startup](https://github.com/DoctorRemoteControl/dsp408-proxy#start-for-raider)

Use `capture` to record the proxy event stream while another client generates
traffic. To record raw USB transfers, use Linux usbmon or Windows USBPcap and
analyze the saved file with `usb-decode`. [Capture workflows](docs/WORKFLOWS.md#3-record-traffic-passively) · [Passive USB capture](docs/USB-CAPTURE.md)

## Which command should I use?

| Command | Purpose | Device access |
| --- | --- | --- |
| `check` | Statically check a complete DSPD script | offline; no execution |
| `run` | Compile completely, then execute the checked AST | depends on script; can read/write device or files |
| `apply` | Explicitly apply gain, mute or delay with fresh-state, ACK and readback checks | Proxy for confirmed channels on DSP204 and DSP206 V0104 or V0104P, DSP408 V0104, and FIR408 V0113P. Direct Linux USB for FIR408 V0113P Out8 gain. [Exact scope](docs/EXECUTION.md#apply-a-change-request) |
| `decode` | Analyze a snapshot or capture | offline |
| `diff` | Compare two snapshots as parameters and raw bytes | offline |
| `plan` | Prepare gain/mute/delay changes with rounding and evidence status | offline; no transmission |
| `connect` | Check/establish readiness of the device session | proxy or USB on Linux and Windows |
| `identify` | Read identity and system information | proxy or USB on Linux and Windows |
| `dump` | Read the detected model's configuration | proxy or USB on Linux and Windows |
| `capture` | Record a bounded section of the proxy event stream | passive proxy stream |
| `usb-devices` | List matching local HID devices | Linux sysfs or Windows HID enumeration |
| `usb-decode` | Analyze saved USB captures and retain unknown bytes | offline |

The [CLI reference](docs/CLI.md) lists options, output formats and exit codes.

## Checking and running DSPD

```bash
java -jar target/dsp-raider.jar check --in examples/offline-run.dspd --format json
```

`check` uses a lexer, parser, immutable syntax tree and conservative static
analysis. Messages retain real lines and columns. `run --in script.dspd` uses
that same compiler before executing the checked AST. Any compile error prevents
all script functions, including connection, file writes and waits. Runtime errors
retain source positions; script output goes to stdout. The new
[parameter functions](DSPD-SYNTAX.md#parameters-and-explicit-application) read
saved snapshots, inspect evidence and prepare or explicitly apply changes.

The existing runner remains a separate execution path:

```bash
java -jar target/tracks-dsp-script-all.jar --help
```

Its `--file` option actually executes script functions. A successful check does
not execute the script, and the runner does not yet require it automatically.
The [syntax reference](DSPD-SYNTAX.md) describes modern and legacy forms;
[DSPD check](docs/DSPD-CHECK.md) explains static limits and the distributed
examples and known limits.

## Parameters and change planning

Gain, mute and delay share definitions for the physical channels. The documented
profiles are **DSP204 and DSP206 V0104 and V0104P**, **DSP408 V0104** and
**FIR408 V0113P**. DSP204 and DSP206 support configuration dumps and checked
gain, mute and delay changes through the proxy. Their write layouts and linked
channel effects were verified offline against all four manufacturer images. Known
write formats and confirmed read positions have separate evidence. Unconfirmed,
missing and invalid values remain explicitly marked.

For DSP204 and DSP206 V0104 and V0104P, `dump` and `decode` read both
crossover filters, eight input PEQ bands and nine output PEQ bands on every
physical channel. Output rows show the two input assignments and mix gains.
The compact dynamics report includes each input gate and each output
compressor and limiter, with the stored bypass selections. The report shows each band's bypass and the channel-wide
PEQ bypass separately. Snapshot decoding shows stored masks, owners and peers
for the input and output link banks. Capture decoding uses the compact selectors after
observing the device identity. The `plan` and `apply` workflows cover gain,
mute and delay changes on the supported firmware listed above.

For **DSP408 V0104P**, `dump` and `decode` report both crossover filters
for all twelve channels, the four input gates, and the eight output compressors
and limiters. Snapshot decoding also reports the channel link banks, the stored
test-tone source and the sine frequency.
The read-only profile checks all 29 block sizes, including the 48-byte final
block. The original ARM firmware confirmed the field locations
for every channel in emulation.

Saved `8x8Matrix V010` configuration files report all eight input and eight
output link words using the original Matrix v1.0 editor's layout. Incomplete
banks show raw words with unknown membership. This decoding uses editor
evidence and is available in `decode` for saved snapshots.

DSP408 V0104 test-tone captures use a six-byte request payload with command
`0x39`, source and sine selector. The original firmware returned the standard
ACK and both stored words for all 124 combinations in emulation. Its catalog
records the addressed readback from block `0x1C`.

For FIR408 V0113P, gain, mute and delay positions are confirmed on all twelve
channels. `plan` produces no payload for blocked or already unchanged fields.

- [Parameters, ranges and sources](docs/PARAMETERS.md)
- [Change file, preview and JSON schema](docs/CHANGE-PREVIEW.md)

Use explicit [`apply`](docs/EXECUTION.md#apply-a-change-request) to transmit a
request against a saved baseline. It rechecks firmware and all requested values
against fresh state, then validates ACK and readback for each change. A failed
write may already have effects; reports retain partial results and there is no
retry or rollback. Existing writer tools and raw DSPD `write` keep their own
behavior and do not automatically use this workflow.

### Presets and link groups

For `4x4MINI V010` and `4x4MINIPRO V010`, a snapshot shows the active
configuration name and both channel link banks. Decoding a capture with a
matching identity can label recall, name and store requests and the active slot
reply. The slot reply supplies separate readback evidence. [Mini preset traffic](docs/USB-CAPTURE.md#mini-presets)

Snapshot link reports include the stored masks and, in each complete and valid
bank, the mask owner and linked peers. Profiles include DSP204 and DSP206
V0104/V0104P, DSP408 V0104/V0104P, FIR408 V0113P/V0115P, the two Mini profiles,
and saved Matrix v1.0 snapshots. [Link evidence](docs/CLI.md#check-analyze-and-plan-offline)

## Documentation

| Topic | Document |
| --- | --- |
| Getting started and reading order | [Documentation overview](docs/README.md) |
| Common CLI, older tools, output and exit codes | [CLI](docs/CLI.md) |
| Reading, capture and protocol investigation | [Workflows](docs/WORKFLOWS.md) |
| Passive USB capture, formats and limitations | [USB capture](docs/USB-CAPTURE.md) |
| Original editor recording and source handoff on Windows | [Windows USB investigation](docs/USB-WINDOWS.md) |
| Build, packages, tests and extensions | [Development](docs/DEVELOPMENT.md) |
| System boundaries and shared library | [Architecture](docs/ARCHITECTURE.md) |
| Checked scripts, explicit apply and partial results | [Execution](docs/EXECUTION.md) |
| Implemented features, open work, next stages | [Roadmap](docs/ROADMAP.md) |
| Contribution, source dependencies and verification | [Contributing](CONTRIBUTING.md) |

[DSP408 protocol notes](DSPINFO.md) describe earlier observations. The
[offline examples](examples/) exercise the public CLI and DSPD.

## Source and evidence

This source export includes the firmware catalogs and selected test cases.
The [synthetic snapshot](src/test/resources/fixtures/fir408-example-snapshot.json)
models 32 FIR408 V0113P blocks with 1,556 data bytes. Other fixtures cover
startup framing, FIR transfer payloads, mute bits and selected filter evidence.
The startup excerpt retains protocol observations and replaces preset names,
FIR coefficient data and most configuration data. Its framing checksums have
been regenerated. The private research archive holds the original captures,
legacy script corpus and historical binaries.

PEQ Q displays for DSP408 V0104 and FIR408 V0113P are estimates based on the
selector curve. Reports retain the raw Q selector, and device-bound commands
continue to use the same raw values. FIR408 IIR crossover Q uses the same
display estimate.

The tool supports protocol development. Direct value comparison with Windows
Editor V1.12 remains open. The supplied firmware updater was not run during
this work. Raider is licensed under the [MIT License](LICENSE). The runnable JARs include
the [libffi notice](src/main/resources/META-INF/licenses/libffi.txt) from the
[JNA 5.17.0 source](https://github.com/java-native-access/jna/blob/5.17.0/native/libffi/LICENSE).
The [GitHub Actions workflow](.github/workflows/verify.yml)
builds from pinned protocol source; published results are available in
[GitHub Actions](https://github.com/DoctorRemoteControl/DSP408-Raider/actions/workflows/verify.yml).
[Contributing](CONTRIBUTING.md#automated-verification) describes the
workflow, local verification script and required protocol source checkout.

[Live validation](docs/LIVE-VALIDATION.md) records successful checked reads of
all 32 FIR408 V0113P blocks and an Out8 gain change/restoration with verified
ACKs, readback and an unchanged final configuration.

## Multiple named proxy targets

Use a separate named proxy instance for each processor. Pass its device ID
with the matching stream and control ports when using `connect`, `identify`,
`dump`, `apply` or `run`. This example selects a processor named `monitor`.

```sh
java -jar target/dsp-raider.jar identify --device-id monitor --stream-port 19181 --control-port 19182
```

A named connection verifies that the stream and control ports belong to the
same instance. For passive `capture`, pass the device ID and stream port.
The capture includes the verified device ID. Direct USB uses the explicit HID
selector from `usb-devices`.
