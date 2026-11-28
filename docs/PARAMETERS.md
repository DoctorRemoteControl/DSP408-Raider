# Channel parameters and evidence

[Overview](README.md) · [CLI](CLI.md) · [Change preview](CHANGE-PREVIEW.md)

`de.drremote.dsp408.parameters` contains shared gain, mute and delay definitions
for InA–InD and Out1–Out8. Snapshot analysis, the detailed FIR report, passive
write decoder, checked DSPD parameter functions and explicit application use
this model. It has no device connection or dependency
on CLI, Jackson or OSGi. The controller continues to use its existing parameter
classes for now.

| Parameter | Range | Raw value | Encoding | Write command |
| --- | --- | --- | --- | --- |
| Gain | −60 to +12 dB | 0 to 400 | u16 little endian, piecewise scale | 0x34 |
| Mute | OFF / ON | 0 / 1 when writing | one bit in a read mask | 0x35 |
| Delay | 0 to 680 ms | 0 to 65280 | u16 little endian, 96 steps/ms | 0x38 |

Gain is calculated as `raw / 2 − 60` up to raw value 80 and `raw / 10 − 28`
above that. The planner rounds gain and FIR408 V0113P delay to the nearest
representable raw value. For DSP204/206/408 V0104 delay it truncates `ms × 96` to an
integer, so 1.007 ms encodes as 96 ticks, or 1.000 ms. Explicit application
uses the same planned value. Invalid values, NaN and infinity are rejected.
`writePayload` creates bytes without opening a session.

## Confirmation and firmware

Read positions apply to `DSP204 V0104`, `DSP206 V0104`, `DSP408 V0104` and `FIR408 V0113P`. Other
firmware receives no inherited values presented as confirmed. The detailed
older FIR memory decoder also applies only to V0113P.

| Status | Meaning |
| --- | --- |
| CONFIRMED | mapping proven by preserved protocol evidence |
| INFERRED | unconfirmed mapping; candidate raw value visible, parameter value unknown |
| UNKNOWN | read position or required block data missing |
| INVALID | known mapping, raw value outside the proven range |

Confirmed evidence comes from existing sources. It does not mean a fresh
measurement or comparison with the Windows interface in this session. Write
format and read position have separate evidence: a known write command does
not confirm a position in read memory.

For FIR408 V0113P, Raider uses confirmed gain, delay and mute positions on all
twelve channels. The November 26 mute bench verified the four input bits at
data offset 32 and eight output bits at data offset 34 in block 0x1C. For DSP408,
delay InB/InC and mute Out5–Out8 remain unconfirmed.
All positions use data offsets **excluding** the five-byte response header.

### DSP204 and DSP206 V0104

Both editors use two input records starting at byte 16 with a stride of
140, followed by output records starting at byte 296 with a stride of 100.
Gain is a little-endian word at record offset 132 for inputs and 92 for
outputs. The delay word follows four bytes later. Mute words follow the
output records and store independent input and output masks.

| Model | Inputs | Outputs | Last block | Final data bytes | Input/output mute addresses |
| --- | ---: | ---: | ---: | ---: | --- |
| DSP204 V0104 | 2 | 4 | 0x0E | 24 | 696 / 698 |
| DSP206 V0104 | 2 | 6 | 0x12 | 28 | 896 / 898 |

The original editors stop their configuration scans at the stated blocks.
The manufacturer firmware block builders at DSP204 `0xA9BC` and DSP206
`0xAA04` establish the final lengths. The DSP204 firmware gain setter
`0x83FC` and DSP206 editor getter `0x4139B0` identify the channel words.

Input selectors are 0 and 1. Output selectors are 2–5 on DSP204 and 2–7 on
DSP206. Firmware emulation verified writes and restores for gain, mute, delay
and polarity on every physical channel. In both firmwares, the first
out-of-range selector returned the standard ACK and affected the last output.
Raider's checked writer offers gain, mute and delay and validates the
channel against the identified model. Each mute word holds the complete mask
with one assigned bit per physical channel.

The link word sits six bytes after each gain word. Input and output groups
use separate bit ranges, starting with bit zero at InA and Out1. A channel
uses its own word when its bit is set. Otherwise it inherits the first earlier
word containing its bit. Planning requires a consistent group and verified
starting values for all its members. A write can affect every member of the
group. Emulation verified writes to Out2 with Out1 as the link owner on both
models and to InB with InA as the owner on DSP206.

For typed millisecond delay, the DSP204 v1.05 editor multiplies by 96 at
`0x421222` and converts toward zero in `0x75351C`. The DSP206 v1.05 editor
does the same at `0x421236` and `0x752EB8`. For example, 1.01 ms is encoded
as 96 ticks. Saved dumps must use one unit address throughout.

## Sources

The DSP408 and FIR408 definitions in `ParameterProfiles` reference JSON
pointers relative to the DSP408 workspace. Regression tests check historical positions against
the preserved extract from the original import and check every FIR408 mute
position against the newer channel marker readbacks. The
[self-contained test evidence](../src/test/resources/parameters/channel-locations.json)
contains the original JSON pointers, selected source nodes and SHA-256 hashes
of the complete sources. The extract's integrity is also checked by hash.
This lets the test work in a standalone Raider checkout with any directory
name, without a neighboring controller project.

- [DSP408 library](../DspLib-408.json): DSP408 V0104, gain/delay/mute.
- [Raider FIR library](../DspLib-408-fir.json): gain evidence for all channels
  from 2026-07-16, plus delay readback for all channels at 0/680 ms and
  additional 20 ms evidence for both bytes. The
  [synthetic mute fixture](../src/test/resources/fixtures/fir408-mute-blocks.hex)
  covers all twelve channels for the catalog and runtime profile.
- [Historical Controller FIR source excerpt](../src/test/resources/parameters/channel-locations.json)
  preserves the earlier mute observations for InD and Out8.
- [Synthetic reference snapshot](../src/test/resources/fixtures/fir408-example-snapshot.json)
  has 32 blocks and 1,556 data bytes. Its twelve gain values exercise the
  confirmed read locations. Changes in diff tests are also synthetic.

SHA-256 hashes of the three libraries when imported:

```text
d76a78486dd4a726c753e2c2fe99356d4cec95f1e9d83e283d1cc21054979a68  DspLib-408.json
d84e6696908a4f479a8851252b95289c3f19e206c097c2da139ba6b12e9585be  DspLib-408-fir.json (Raider)
86d92ea1a8c15fbd434a447ba16dc2ee556bbbaacf860f44712300e8331c584e  DspLib-408-fir.json (Controller)
```

## Offline analysis

Run commands from `tracks-dsp-raider` after building. Filenames refer to your
own saved snapshots; supplied offline examples are in the
[workflows](WORKFLOWS.md#1-start-without-hardware).

```bash
java -jar target/dsp-raider.jar decode --in snapshot.json --out decoded.md
java -jar target/dsp-raider.jar diff --before snapshot.json --after later.json
```

`decode` shows value, status, raw value, read position, supported write command
and read evidence for the available channel parameters. For mute, the raw value is the entire
stored mask, one byte on FIR408 V0113P and a little-endian 16-bit word on
the V0104 profiles. The older detailed FIR table uses the same gain, mute and delay
definitions.

`diff` first shows parameter changes, such as
`Out2 Gain: -6.0 dB -> -3.0 dB`. Next come unmapped changes with bit masks,
followed by all raw changes, including added, removed or shortened blocks.
The bit mask prevents a known mute bit from hiding other changes in the same
byte. “Unmapped” refers to the three parameter families in this model; other
historical decoders may know additional fields. Unknown or different firmware
profiles receive no semantic comparison.

Passive capture analysis still requires an explicit `--lib` file. The three
write commands check channel, length and raw range and report invalid values
as `[UNKNOWN]` without turning them into plausible values. The explicit [application workflow](EXECUTION.md) uses these same codecs and
separate read/write evidence; adding execution does not confirm any additional
read positions. Further parameter families require their own evidence.
