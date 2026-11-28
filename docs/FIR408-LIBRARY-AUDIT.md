# FIR408 V0113P catalog audit

[Maintained catalog](../DspLib-408-fir.json) · [Expanded evidence catalog](../DspLib-408-fir.full.json)

The audit reconciles the FIR408 catalog with device traffic, complete parameter
dumps and the original Windows editor v1.12. The catalog records distinct
evidence for writes, reads, editor behavior and positions derived from record
spacing. Exact hardware behavior applies to the observed FIR408 V0113P.

The investigated editor executable has SHA-256
`50598b8cf1c0cecefa59af65f88c0b4eef627e3a5e9187bbb5814d3baa3124fb`.
Its reconstructed functions and x86 addresses are indexed in
`Archiv/DSP408/fir408-editor-v112-static-analysis-20261127/`. Device records below
are references to the private research archive.

| Catalog entries | Verified evidence and remaining coverage |
| --- | --- |
| `device`, `protocol`, `channels`, `config_dump`, `dump_layout` | One original-editor recording confirms the identity, frame layout and all 32 configuration blocks. The seven arguments of the `0x2C` response contain the PTS switch and two big-endian PTS words, followed by the operator password and Lock Mode Setup flags. The captured response gives PTS Time 9999 and Now 0. The 1,556-byte dump contains shared channel flags between the output records and the FIR filename table. |
| `preset_management`, `preset_names` | `0x14` returns active slot 0–19. The original capture reports F00 and a separate bench capture reports U19. `0x29` reads the 19 directory names with selectors 0–18. The current name comes from the active configuration dump. A store sends `0x26`, `0x21` and `0x12` in order. The editor uses separate bank operations with `0x28` to read blocks and `0x25` to write them. The complete bank exchange still needs a device capture. |
| `channel_names`, `gain`, `mute`, `delay`, `phase` | The configuration confirms twelve eight-byte names and the corresponding input/output record starts. Channel marker captures confirm all twelve gain, mute, delay and phase locations. The editor's twelve gain sliders use raw 0–400 and confirm the two gain step sizes. Delay uses 96 raw steps per ms, 0.3435 m per ms and 3.2808 ft per m. The editor displays 680 ms as 766.329 ft and truncates typed values before clamping them. Its global delay-unit word starts at byte 1560, beyond the 1,556-byte V0113P dump. The mute fixture comes from `Archiv/DSP408/fir408-v0113p-channel-readback-20261126/mute.jsonl`. |
| `peq_input`, `peq_output` | Complete before/after dumps in `out/write/bypass-all-input-output-peqs-verify/` cover all 104 bypass bits. The editor confirms all 128 input PEQ value locations and the separate input bypass words. InB/InC field-by-field change and restore captures remain open. The localized editor labels confirm the type indexes. Raider estimates displayed Q from the selector curve and retains the exact raw selector for readback. The frequency law uses the editor's binary64 base `1.023373891996775` and 1,000 Hz at raw 170. Regression tests cover both models over their full index ranges. |
| `geq_input`, `crossover` | The inherited GEQ and input IIR maps are historical. Input IIR support on V0113P remains unverified. [Output IIR crossover evidence](#output-iir-crossover-evidence) |
| `gate`, `limiter`, `compressor`, `input_compressor` | The editor reads gate records at a 138-byte stride. The device archive confirms attack on InB/InC and all four gate fields on InA/InD. Typed Threshold truncates the signed half-decibel position before adding 180 for the wire value. A typed −60.3 dB produces raw 60. Limiter and input compressor Ratio and Knee each occupy two little-endian bytes. The archived Out6 Ratio word spans payload offsets 53–54 in block `0x17`. Attack starts at offset 5 in `0x18`. The editor preserves input compressor record byte 12 during writes. Its meaning remains open. The separate inherited output compressor map is historical. |
| `matrix_routing`, `matrix_crosspoint_gain` | The editor reads a route word and four gain words per output. The route uses the low four bits. Eight-output dump diffs cover all route and gain positions. Two captured fader sweeps cover every raw step from 279 to 0, with raw 280 in a separate capture. The editor normalizes typed Matrix gain toward zero on the 0.5 dB steps below −20 dB. A typed −20.9 dB produces raw 79 and displays −20.5 dB. |
| `test_tone_generator`, `meters` | The original form confirms the 31 test-tone frequencies and their selector order. The editor sends the current frequency selector with every `0x39` write. An archived same-value analog write received a generic ACK. The final configuration block contains six data bytes. The editor expects two test-tone words immediately after those bytes and has no dedicated test-tone reply handler. The earlier guessed locations belong to PEQ masks. The editor establishes the packed Float32 level, exact bar steps, display channel order, input dynamics and output limiter indicator rules, and the DSP utilization display from bytes 42 through 45. The controller uses a separate relative level fit and measured CLIP bounds for all twelve channels on V0113P. Absolute calibration, exact CLIP transitions and byte 40 bits 4 through 7 remain open. |
| `device_password`, `device_id`, `network_ip`, `linking`, `copy_channel` | Reply source ID, the Ethernet `0xB8` announcement and all twelve unlinked masks are captured. The editor's Setting ID/IP dialog updates its connection target. Its initial address is `192.168.1.101`. The bench used a private LAN address. The Link dialog calls channel copy for new members before updating masks and checks a projected 4,096-tap limit. The Copy dialog starts a refresh after a positive reply. A locked-unit exchange, DSP address changes, and firmware link and copy effects need dedicated device captures. |
| `fir_processing_mode`, `fir_generator`, `fir_filter_type`, `fir_window_function`, `fir_tap_count`, `fir_highpass_frequency`, `fir_lowpass_frequency`, `fir_ok_apply` | All eight output mode positions are covered. The v1.12 form resources establish the window labels, frequency control ranges and enabling rules. The editor reads the generator at a 108-byte output record stride. The catalog records GUI ranges and observed wire values separately. Generator write and readback coverage remains limited to the individually tested channels and settings. |
| `external_fir_upload`, `fir_file_names`, `fir_chunk_read` | The editor sets the filename first, sends ascending chunks, and sets input FIR bypass to zero. Its tables cover all twelve `0x56` start positions. The editor selects 0 for current configuration coefficients and 1–19 for saved user slots in a bank backup. The direct nonzero-selector probes returned FF. Populated bank backup replies and effective audio-path state still need device evidence. The separate InB capture matches all 512 words, including tap 255 at window 177, slot 2. |

The archived center-impulse and small-ramp scripts both sent the short
`0x4E` chunk `0x2A` first and wrote the filename last. All 45 commands in
each upload received a positive ACK. The small-ramp readback matched the
preceding center upload for taps 0–503 and the current upload for taps
504–511. The first strong-ramp sweep then returned the small-ramp prefix in
all 208 preserved words. The full coefficient words also show that the center
sweep had 39 complete windows, one partial window and 21 empty windows.
The firmware mechanism and the effective InA audio filter in these runs
remain unverified.

## Front-panel CLIP and test tone

The vendor updater contains a separate **FIR408 V0115P** image with SHA-256
`64b9a816606de3b6a92ef9c81a4f46dd59e19ae45e5886d4940f5e6012d79e31`.
Offline emulation of its front-panel routine `0x26BC` and meter reply
builder `0xC082` shows that CLIP is calculated from a complete Float32
amplitude. The `0x40` reply sends the upper 24 bits of the amplitude.
Two adjacent values that switch CLIP can therefore produce the same
complete meter reply.

| LED in V0115P | First on, Float32 word | Estimated level | Ambiguous three-byte meter slot |
| --- | --- | --- | --- |
| Input CLIP | `0x3F353BF0` | −3 dB | `35 3F 3B` |
| Output CLIP | `0x3FB4CE08` | +3 dB | `B4 3F CE` |

V0115P uses the separate output status bit for its LIMIT lamp when the
limiter ratio is nonzero and the threshold differs from +20 dB. Above the
CLIP threshold both lamps can light simultaneously. The v1.12 Windows
editor uses the meter amplitude for its red bar segment, at −3 dB on
inputs and +1 dB on outputs. These thresholds use the original amplitude
scale. The emulated input threshold falls within the four measured V0113P
input intervals. The camera sweep captured both CLIP states on InA–InD
while bytes 40 and 41 remained `00 64`. The Java Controller reports each
input's CLIP state from the measured packed Float32 bounds when the device
identifies as `FIR408 V0113P`. Between the inclusive bounds, CLIP is unknown.
Input CLIP camera and meter frames (private evidence)

On V0113P Out8, the webcam
captured CLIP off at +2.78 dB and on at +3.37 dB with bytes 40 and 41 both
zero. Lowering the limiter threshold independently lit only the LIMIT
row and set byte 41 to `0x80`. A second V0113P camera and meter capture
bounds the CLIP transition on Out1 through Out7. Bytes 40 and 41 were zero
in both CLIP states. The catalog records the inclusive OFF and ON samples
for all eight outputs. Output CLIP stays unknown between those samples.
Out1–Out7 camera and meter frames (private evidence)

The V0115P `0x39` handler at `0x9330` confirms the four source codes
and all 31 frequency selectors. The source and selector are stored as
16-bit words at configuration offsets 1556 and 1558. Normal startup
clears both words. The final block of both `0x27` and `0x28` contains six
data bytes, so these requests end just before the two words. A V0113P
bench trace confirms that a 1 kHz sine request raises the meter values on
all twelve channels. Switching back to analog returns them to idle.
Emulation and device frames (private evidence)

## Output IIR crossover evidence

High-pass writes use `0x32` and low-pass writes use `0x31`. The captured inner
payload is `00 01 06 <command> <selector> <frequency_lo> <frequency_hi> <mode> <q_raw>`.
The v1.12 high-pass writer `0x47C7C8` calls constructor `0x47C8E8`, and the
low-pass writer `0x47CA6C` calls constructor `0x47CB8C`. Mode `0x00` bypasses the
filter. Modes `0x01`–`0x14` select slopes in editor order. The editor keeps the
selected slope when refreshing a bypassed filter and forwards its stored Q byte
when changing frequency or mode. The IIR sliders use raw 0–300 and the read-only
display follows `1000 × 1.023373891996775^(raw − 170)` Hz. Editor function index (private evidence) · [Catalog](../DspLib-408-fir.json)

The editor accessor `0x47B3F8` and both writers confirm all 48 locations. The
eight 108-byte output records start at absolute configuration offset 568. The
HP and LP frequency words are at record offsets 20 and 22, the mode bytes at
24 and 25, and the Q bytes at 26 and 27. The table gives hexadecimal
`block:payload offset` coordinates, counting the five-byte `0x24` reply header.

| Output | Selector | HP frequency | LP frequency | HP mode | LP mode | HP Q | LP Q |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Out1 | `04` | `0B:2B` | `0B:2D` | `0B:2F` | `0B:30` | `0B:31` | `0B:32` |
| Out2 | `05` | `0D:33` | `0D:35` | `0E:05` | `0E:06` | `0E:07` | `0E:08` |
| Out3 | `06` | `10:09` | `10:0B` | `10:0D` | `10:0E` | `10:0F` | `10:10` |
| Out4 | `07` | `12:11` | `12:13` | `12:15` | `12:16` | `12:17` | `12:18` |
| Out5 | `08` | `14:19` | `14:1B` | `14:1D` | `14:1E` | `14:1F` | `14:20` |
| Out6 | `09` | `16:21` | `16:23` | `16:25` | `16:26` | `16:27` | `16:28` |
| Out7 | `0A` | `18:29` | `18:2B` | `18:2D` | `18:2E` | `18:2F` | `18:30` |
| Out8 | `0B` | `1A:31` | `1A:33` | `1A:35` | `1A:36` | `1B:05` | `1B:06` |

Out2's mode and Q bytes start in the block after its frequency words. Out8's Q
bytes start in the block after its mode bytes.

Controlled full-format writes identify frequency and mode on Out1 and Out8.
Short writes received a positive ACK and changed both Q bytes from `0x0A` to
`0x10` (0.71 to 1.00). On Out5 they also changed both frequencies and activated
both filters. On Out8 the filters stayed bypassed. A physical snapshot contains
stored frequencies and nonzero modes for all eight outputs. Out2, Out3, Out4, Out6
and Out7 still lack controlled IIR field changes. Archived dumps show Q positions
10 and 16. The hidden editor controls cover positions 0–36, and the firmware's
accepted Q range and audio response remain unmeasured. Out1 markers (private evidence) · Out8 markers (private evidence) · [Short-write evidence](../src/test/resources/fixtures/fir408-filter-evidence.json) · [Physical snapshot](../src/test/resources/fixtures/fir408-example-snapshot.json)

## Runtime follow-up

- In the archived session comparison, all eight attempts before a device
  power cycle failed and all eight after it succeeded. Two attempts replaying
  the startup with different timeouts received 18 and 15 of the 32 expected
  blocks. After recovery, the device closed TCP after `0x11` in all twelve
  notice sessions. All twelve sessions using TCP close alone also succeeded.
- Raider and the Java Controller use the verified mute masks for all twelve
  channels on FIR408 V0113P. The Java Controller checks the reported firmware
  and catalog evidence before exposing the full set for readback and verified
  writes. The archive records a single-bit change and two matching restoration
  dumps per channel.
- The Java Controller and OpenWrt preserve the stored Q byte when writing
  FIR408 output crossovers. Both compare the complete high-pass and low-pass
  record after ACK. The Java Controller retains the five-byte DSP408 format.
- The Java Controller follows the editor upload sequence. After the ACKs it
  verifies the filename, tap count and stored input bypass or output filter type.
  Java and the tested OpenWrt replay also compare all 512 stored coefficient
  words for InA, InB and Out8. Checks on Out1 and other tap counts cover the
  metadata. The older external-file probes skipped Out1's first window, 630.
  The historical post-`0x4B` report describes an all-`FF` window at 630.
  Its reused output directory retains a later probe with data at InA and InB.
  The original startup fixture preserves twelve empty `0x56` replies.
- The Java Controller accepts all eleven original editor window labels.
  It displays Bartlett (`0x01`) and Hanning (`0x02`) by name, and preserves
  the prior enum constants and command aliases for existing callers.
- On an established FIR408 connection, the Java Controller matches the
  operator login to its addressed `0x2D` result. Result `0` reports rejection
  and leaves the connection open. Result `1` confirms acceptance. Offline
  tests use editor-derived frames. An end-to-end trace of the startup and
  login on a locked FIR408 is still missing.
- The Java Controller and OpenWrt treat the editor's `0xFF` high-byte
  marker as silence at −60 dB and clear the derived input clip indicator.
  The empirical calibration applies to ordinary meter words. The raw
  level bytes and independent limiter bits remain available in Java.

The catalog regression tests use preserved wire frames and before/after dump
excerpts. The startup test checks the editor's twelve meter slots against 25
archived replies. InA's first idle slot, `A0 36 A7`, decodes to about −106.4 dB
on the editor's scale. The PowerShell export reproduces the maintained compact
catalog from FIR408 evidence. The three Controller JSON copies carry the same
catalog.
