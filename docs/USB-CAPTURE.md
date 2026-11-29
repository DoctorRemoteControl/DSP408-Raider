# Passive USB capture and decoding

Linux usbmon and Windows USBPcap record raw USB transfers while a client uses
the device. Raider's `usb-decode` analyzes that recording. For a current identity
or configuration snapshot, Raider opens its own HID session and sends the
corresponding read requests. [Direct USB reads](WORKFLOWS.md#directly-over-usb)

The FIR408 V0113P bench used `Musicrown Dsp Process`, VID/PID `0168:0821`, with
64-byte HID input/output reports. Confirm the firmware from the DSP identity
response before applying a parameter request. For direct USB commands and the
bench scope, see [Execution](EXECUTION.md#apply-a-change-request).

To record the original editor on Windows and continue there, see
[Windows USB investigation](USB-WINDOWS.md).

## Discover the current device

After building with `bash ci/verify.sh`, from the Raider checkout:

```sh
java -jar target/dsp-raider.jar usb-devices
```

On Linux, discovery reads `/sys/class/hidraw` and reports each matching node's
bus, address, path, report descriptor and access permissions. The default filter
is `--vid 0x0168 --pid 0x0821`. Addresses can change after reconnecting. Use the
current values when starting a Linux capture.

On Windows, discovery reports the name, VID/PID and local `selector` for the
compatible DSP HID interfaces. Use this selector for direct reads. Obtain bus
and device addresses from the capture itself when decoding Windows USB traces.
See the [Windows procedure](USB-WINDOWS.md).

## Capture only this DSP on Linux

The optional Python3 helper reads the kernel's binary USB monitor. The
[kernel usbmon documentation](https://docs.kernel.org/usb/usbmon.html) describes
this passive interface. Binary read supplies a 48-byte header and captured
payload; the text view can truncate a 64-byte HID report. No native Java USB
library or Python package is required.

Linux normally restricts monitor access. Load the monitor using your own local
administrator session when needed; this implementation does not load modules or
change permissions automatically:

```sh
sudo modprobe usbmon
```

For example, this records bus 5/address 6 for 15 seconds:

```sh
sudo python3 tools/capture-usbmon.py \
  --bus 5 --device 6 --duration-ms 15000 \
  --out ./dsp-usb.pcap
```

Use an existing writable output directory and a new filename. The helper opens
only `/dev/usbmon5` read-only, then drops sudo privileges before creating files.
Only the selected bus/device is written. The PCAP and `.pcap.json` metadata
sidecar are created once with owner-only permissions. An existing file or final
symlink is never overwritten. Direct root invocation without a normal sudo
caller is rejected.

During the capture, connect/read the DSP using the original Windows editor over
USB, for example in an existing Windows VM with USB passthrough. Ethernet traffic
does not create USB evidence. An idle device can correctly produce no payloads.
Raider does not launch the editor or issue commands to provoke traffic.

The absolute duration is limited to 1..60000 ms, output 64 MiB, 100000 records and
1 MiB per captured packet, including its 48-byte usbmon header. Metadata records completion/stop reason, selected
records and drop information. Early EOF, truncation, limits or capture errors
do not become a successful complete recording. Keep the PCAP and sidecar together.
Captures can contain configuration and protocol credentials; keep them private.

## Decode a saved capture

```sh
java -jar target/dsp-raider.jar usb-decode \
  --in ./dsp-usb.pcap \
  --bus 5 --device 6 \
  --out ./dsp-usb-report.txt
```

An existing USBPcap/Wireshark recording can also be used:

```sh
java -jar target/dsp-raider.jar usb-decode \
  --in editor-usb.pcapng --bus 1 --device 3
```

Bus/address refer to that capture's host, not the current Linux device. Supported
containers are classic PCAP with either endianness and micro/nanosecond
timestamps, and PCAPNG with per-interface timestamp settings. USB link types are
Linux 189, Linux memory-mapped 220 and USBPcap 249. Timestamp-free PCAPNG Simple
Packet Blocks, old usbmon text without a bus, control and isochronous records
produce explicit warnings and are skipped; this slice interprets interrupt/bulk
payloads. See the [USBPcap format](https://desowin.org/usbpcap/captureformat.html)
and [libpcap USB layouts](https://github.com/the-tcpdump-group/libpcap/blob/master/pcap/usb.h).

The report includes the exact input SHA256, selected target, raw payloads,
direction/phase/status and truncation. It attempts existing DSP framing on OUT
submissions and successful IN completions, with independent endpoint streams.
Only complete checksum-valid frames reach the existing decoder. Failed/truncated
records break reassembly; parser warnings or incomplete metadata disable joining
across transfers. Unknown data stays raw. OUT submissions describe requested
traffic, not confirmation that a setting changed.

PCAPNG packet drop counts and interface/OS drop statistics also disable joining.
An explicitly unknown legacy drop count is treated as unverified continuity.
Files containing multiple sections or interfaces conservatively disable joining
across all transfers, since identical USB bus/address/endpoint values can refer
to different capture sources. Prefer a single-interface capture for fragmented
frame analysis. See the [PCAPNG format draft](https://www.ietf.org/archive/id/draft-ietf-opsawg-pcapng-05.html).

If framing matches, an explicitly chosen field library can supplement analysis:

```sh
java -jar target/dsp-raider.jar usb-decode \
  --in editor-usb.pcapng --bus 1 --device 3 --lib DspLib-408-fir.json
```

Field library selection uses the confirmed model and firmware. VID/PID and
recognized framing alone provide device and framing metadata.

Input is bounded at 64 MiB/100000 records/1MiB captured packet including its USB
capture header, text lines 8192 bytes and 100 retained warnings. Optional field
libraries are limited to 4 MiB. Reports are bounded at 16 MiB of UTF-8. Original captures and existing
output reports are never replaced. Unsupported/corrupt containers fail clearly;
advertised original packet lengths never drive unbounded allocation.

### Mini presets

For `4x4MINI V010` and `4x4MINIPRO V010`, `decode` and `usb-decode` use the
observed identity at the DSP address. A valid `0x20` request identifies a
recall of `F00` or `U01` through `U30`. An addressed `0x14` reply reports the
active slot independently. After the recall ACK, the original editor requests
configuration blocks 0–8 and sends bare `0x12`. Raider's full configuration
dump reads blocks 0–9.

A `0x26` request carries a 14-byte live name. The firmware updates the name
in RAM and returns `0x01` with the current slot and the normalized name.
A following `0x21` request identifies a store to `U01` through `U30`. The
firmware updates the user slot and active selection and returns a bare
`0x01`. This store ACK leads the editor to send bare `0x12`. The editor
updates its lists locally and issues no slot or configuration readback in
that flow. Raider reports both requests as observed traffic and retains
the ACKs as raw frames. Name annotations end at the first NUL, trim trailing
spaces and display non-ASCII bytes as periods. The payload retains the
original bytes.

A recall request clears observed compressor settings for that address. Preset
reads, valid name and store requests, and the editor's bare `0x12` keep those
settings available for meter interpretation. The USB reader reassembles
split frames for the raw report. Mini
annotations require verified continuity and a USB transfer that starts without
buffered bytes from earlier transfers. A carried prefix, a failed or truncated
selected transfer, or an invalid DSP checksum clears the context until the
next whole Mini identity. A matching Mini identity also excludes generic
library recall, name and store labels for its address, including during gaps in
the Mini context.

## Verification

```sh
bash ci/verify.sh
python3 -m unittest discover -s tools -p 'test_capture_usbmon.py'
```

Java tests use manually specified USB capture fixtures and saved Ethernet frames
in explicitly synthetic USB envelopes. Python tests use pipes and filesystem
fixtures, without root or hardware. Real device discovery is a separate read-only
check. A successful offline test does not establish the connected device's USB
command format or substitute for an actual original-software capture.
