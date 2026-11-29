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
representable raw value. On DSP204 and DSP206 V0104 or V0104P and DSP408 V0104,
delay conversion truncates `ms × 96` to an
integer, so 1.007 ms encodes as 96 ticks, or 1.000 ms. Explicit application
uses the same planned value. Invalid values, NaN and infinity are rejected.
`writePayload` creates bytes without opening a session.

## Confirmation and firmware

Read positions apply to DSP204 and DSP206 V0104 or V0104P,
`DSP408 V0104` and `FIR408 V0113P`. Other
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

<a name="dsp204-and-dsp206-v0104"></a>

### DSP204 and DSP206

Both editors use two input records starting at byte 16 with a stride of
140, followed by output records starting at byte 296 with a stride of 100.
Gain is a little-endian word at record offset 132 for inputs and 92 for
outputs. The delay word follows four bytes later. Mute words follow the
output records and store independent input and output masks.

| Model | Inputs | Outputs | Last block | Final data bytes | Input/output mute addresses |
| --- | ---: | ---: | ---: | ---: | --- |
| DSP204 V0104 and V0104P | 2 | 4 | 0x0E | 24 | 696 / 698 |
| DSP206 V0104 and V0104P | 2 | 6 | 0x12 | 28 | 896 / 898 |

The original editors stop their configuration scans at the stated blocks.
The manufacturer firmware block builders at DSP204 `0xA9BC` and DSP206
`0xAA04` establish the final lengths. The DSP204 firmware gain setter
`0x83FC` and DSP206 editor getter `0x4139B0` identify the channel words.

Input selectors are 0 and 1. Output selectors are 2–5 on DSP204 and 2–7 on
DSP206. Firmware emulation verified writes and restores for gain, mute, delay
and polarity on every physical channel on both firmware variants. On V0104,
the first out-of-range selector returned the standard ACK and affected the last output.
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

Each PEQ band stores gain and frequency as u16le words followed by one byte
each for Q and type. Input bands start at data byte 94 with a channel stride
of 140. Output bands start at data byte 316 with a channel stride of 100.
Eight input bands and nine output bands occupy six bytes each. Some records
span two response blocks. The 16-bit band bypass words begin at byte 700
for DSP204 and byte 900 for DSP206 in dense selector order. Separate input
and output global PEQ bypass words are at 718/720 and 922/924 respectively.

The editors send band edits with command `0x33` and channel-wide bypass
with `0x3C`. Typed band gain uses `trunc(dB × 10) + 120`.
For example, +3.19 dB is stored as +3.1 dB and −3.19 dB as −3.1 dB.
Firmware emulation confirmed the two settings propagate independently
to linked channels. It also confirmed that out-of-range band
numbers can return ACK and overwrite other settings. Raider validates the
model's physical channels and band count before interpreting captured writes.

The compact routing row begins at data byte `304 + 100 × outputIndex`, where
the first output index is zero. The three u16le words are the full route
mask, InA gain and InB gain. Routes use bits 0–1. Gain uses the same
editor scale as DSP408 V0104, with raw values 0–280. A stored mix gain
remains visible when its route is off. The firmware sets the audio
coefficient to zero for an unassigned input or gain raw 0.

Command `0x3A` replaces the entire route word using a mask byte. Command
`0x41` changes one mix-gain word using an input index of 0 or 1. Both use a
dense output selector starting at 2 and affect only that output, including
linked outputs. Invalid inputs can receive ACK and change the adjoining
crossover fields. Snapshot reports keep all stored route bits and mark gain
words outside the editor range invalid.

The input gate stores attack, release, hold and threshold as four u16le
words at `24 + 140 × inputIndex`. The output compressor stores ratio,
attack, release, knee and threshold at `370 + 100 × outputIndex`. The
four limiter words at `380 + 100 × outputIndex` contain attack, release,
knee and threshold. DSP firmware uses a fixed limiter ratio. Gate threshold
raw 0, compressor ratio raw 0 and limiter threshold raw 220 select bypass.

Writes use `0x3E` for gate, `0x30` for output compressor and `0x3F` for
limiter. All three propagate to the selected channel's link group in the
firmware. Selector validation is essential. On these models a compressor
request with an input selector can return an ordinary ACK and alter an
output compressor. Raider decodes the compact forms with the observed
firmware identity and the classic catalog.

DSP204 and DSP206 V0104 and V0104P expose the global test-tone source and
stored sine selector in two little-endian words in the final block.
DSP204 uses `0x0E` data offsets 12 and 14. DSP206 uses `0x12` offsets 16
and 18. Source values 0–3 select analog input, pink noise, white noise or
sine. The 31 sine selectors run from 20 Hz to 20 kHz. Command `0x39` carries
both values as bytes. Raider labels the snapshot settings and decodes
observed writes. [Classic field library](../DspLib-408.json)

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
