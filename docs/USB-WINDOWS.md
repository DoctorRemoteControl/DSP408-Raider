# Read and investigate DSP USB on Windows

Raider can establish a direct HID session on Windows for identification and
configuration reads. Use the original t.racks editor and USBPcap when
recording the vendor protocol. Raider's `usb-decode` command analyzes the
saved recording with Java 21 or later on Windows or Linux.

## Build the JAR in PowerShell

Use JDK 21, Maven and Git. Run these commands from a directory for both
source checkouts.

```powershell
git clone https://github.com/DoctorRemoteControl/dsp408-protocol.git
git clone https://github.com/DoctorRemoteControl/DSP408-Raider.git
Set-Location .\DSP408-Raider
$protocolRevision = (Get-Content .\ci\protocol-revision -Raw).Trim()
$protocolSource = (Resolve-Path ..\dsp408-protocol).Path
git -C $protocolSource checkout --detach $protocolRevision
if ($LASTEXITCODE -ne 0) { throw "The pinned protocol commit is unavailable" }
mvn -B -ntp -f (Join-Path $protocolSource 'pom.xml') install
if ($LASTEXITCODE -ne 0) { throw "Protocol build failed" }
mvn -B -ntp -f (Join-Path $protocolSource 'dsp408-usb-hid\pom.xml') install
if ($LASTEXITCODE -ne 0) { throw "USB HID build failed" }
mvn -B -ntp verify
if ($LASTEXITCODE -ne 0) { throw "Raider verification failed" }
$raider = (Resolve-Path .\target\dsp-raider.jar).Path
```

The build installs the protocol and USB HID artifacts from the revision
specified by Raider. That commit must be available in the protocol checkout.
Maven resolves third-party dependencies on the first build. Verification uses
saved or simulated data. If you already have a current built JAR, set `$raider`
to its path.

## Read the device with Raider

Connect the DSP over USB and use one active application session per device.
Use Raider's device list to locate the HID interface:

```powershell
java -jar $raider usb-devices
java -jar $raider connect --transport usb
java -jar $raider identify --transport usb
java -jar $raider dump --transport usb --out .\before.json
```

With multiple interfaces, use the same `selector` from the list for each
command:

```powershell
$selector = Read-Host "Paste the HID selector"
java -jar $raider identify --transport usb --usb-device $selector
```

The selector is a local `hid:` token followed by 64 lowercase hexadecimal
characters. Run discovery again after changing the USB setup. Raider checks
the 64-byte report layout when opening a listed interface. For recording
and decoding, use the bus and device address from the capture. Windows direct
USB support covers session setup and reads. Configuration writes over USB
are limited to the verified Linux Out8 gain command on FIR408 V0113P.
Automated tests cover simulated Windows HID behavior. The protocol workflow
also invokes native enumeration on Windows. Verification with a physical DSP
under Windows remains open.

`dump --transport usb` reads the ten configuration blocks of `4x4MINI V010`
and `4x4MINIPRO V010`. Blocks 0–8 contain 50 data bytes each and block 9
contains 30, for a total of 480 bytes. Feed the saved snapshot to `decode`
to see gain, mute and polarity for the four inputs and four outputs, plus
output delay in milliseconds. The report also lists the stored channel names
and which physical inputs feed each output. Names preserve ASCII spaces, end
at the first NUL byte and display unsupported bytes as `?`. Channel link groups
use four stored masks per bank. The first channel in a group holds the member
mask, and each follower stores zero. The report retains the available raw
words when missing or inconsistent masks leave a bank's groups unknown.
The four outputs have high-pass and low-pass crossover settings. The report
retains stored frequencies in bypass and shows the active slope for modes
1–10. It retains raw values when a frequency or mode falls outside the verified
range and marks the corresponding field unknown. Each output has seven
parametric EQ bands. The report shows their stored gain, frequency, filter type,
per-band bypass, and the original editor's nominal Q. The stored output-wide PEQ
bypass appears in a separate table. The original editor's menu calls raw type 3
`Low Cut` and raw type 4 `High Cut`. The report uses `lp12` and `hp12`,
respectively, following the editor graph and DSP coefficients. The dynamics
table shows the four input gates and four output compressors, including their
stored disabled states. `Limit` is the highest compressor ratio setting.
The test-tone section shows the stored source and sine frequency. The
frequency remains visible when an analog or noise source is selected. In sine
mode, the selector sets the oscillator frequency. The preset section shows the
active configuration name stored in the first block. The name ends at the first
NUL byte and trailing spaces are trimmed. The selected slot and preset directory
are separate queries. Firmware replay and synthetic USB tests cover the
configuration layout and decoded fields.

## Capture evidence

Passive USB import, raw payload reporting, checksum checks and bounded frame
reassembly are implemented. The connected Linux device was observed as
`Musicrown Dsp Process`, VID `0168`, PID `0821`, with 64-byte HID reports and
interrupt endpoints IN `0x81` / OUT `0x02`. The hardware bench confirmed
identification and configuration reads on FIR408 V0113P over Linux USB.
Windows bus/device addresses for trace decoding come from the recording.

No real original-editor USB recording has been analyzed yet. Existing USB
fixtures are synthetic, including those containing saved Ethernet frame bytes.
The maintainer's [USB investigation suggestion](https://github.com/Aeternitaas/dsp-408-ui/issues/1#issuecomment-6841469789)
is a lead for examining the original editor, not a published USB protocol.

## Prepare the Windows machine

1. Use a writable working directory for captures. Run `java -version`
   to check that Java 21 or later is available for Raider.
2. Install the original t.racks editor for the DSP model under investigation.
   The FIR408 recording workflow uses the editor and its USB connection.
3. Install [Wireshark for Windows](https://www.wireshark.org/download.html) and
   [USBPcap](https://desowin.org/usbpcap/). USBPcap is the USB capture component;
   Npcap alone captures network traffic. USBPcap's installation instructions
   require restarting Windows. Keep the existing DSP HID/vendor driver.
4. Connect the DSP directly to Windows over USB. If using a Windows VM, pass
   the device through to that VM. In Device Manager, inspect its hardware IDs
   and compare them with `USB\VID_0168&PID_0821`.

The JAR runs as a normal user. Install/capture access follows the Windows
USBPcap setup and may require administrator rights.

## Record the original editor

1. In Wireshark, select the USBPcap interface for the root hub containing the
   DSP. Use its capture options and attached-device list to identify the hub;
   see the [USBPcap extcap instructions](https://desowin.org/usbpcap/tour.html).
   Capture one interface, retaining full packets rather than a shortened
   snapshot. If USBPcap interfaces are absent, check the extcap integration
   described there.
2. Start capture before opening/connecting the editor. Reconnecting the DSP
   after capture starts can also preserve USB enumeration and descriptors.
   In the editor, select its USB connection to this device.
3. Record connection/initial loading, then about ten seconds of idle metering.
   No parameter change or firmware operation is needed for this first trace.
   Stop capture and save a new `editor-usb.pcapng` in the handoff folder.
4. In a packet's USB details, note the DSP's `usb.bus_id` and
   `usb.device_address`. A display filter such as
   `usb.bus_id == 1 && usb.device_address == 3` uses example values only.
   A display filter does not remove other devices from the saved original.
   See [Wireshark's USB field reference](https://www.wireshark.org/docs/dfref/u/usb.html).
5. Keep the complete original capture. Record the editor version, DSP model
   and firmware shown by the editor, Windows version, bus/device values and
   the actions performed. A local handoff may include `session-notes.txt`
   as a template.

## Decode on Windows

In PowerShell in the capture directory, replace the example bus/device values
with those from the recording:

```powershell
java -jar $raider usb-decode --in .\editor-usb.pcapng --bus 1 --device 3 --out .\editor-usb-report.txt
```

Use a new output filename for each run; an existing report is not overwritten.
Keep the capture and notes when moving back to Linux. Analysis there uses the
same command with the appropriate paths; the hardware can stay on Windows.

The report includes raw interrupt/bulk payloads even when no DSP frames are
recognized. A zero-frame report is useful evidence and does not mean that no
USB traffic occurred. Control and isochronous transfers are currently warned
and skipped; keep them in the original capture for later analysis. Capture
warnings, drop counts and multiple interfaces/sections conservatively disable
cross-transfer frame joining. See [capture formats and limits](USB-CAPTURE.md).

## Reuse a local capture handoff

The original capture handoff was a separate local package for offline trace
analysis. If you received that package, its `manifest.json` records the
source revisions and SHA-256 values. Its `vendor` directory may hold the
original FIR408 Editor V1.12 setup archive, and its `source` directory may
hold the Git bundles. Use the build above for current direct USB access.

To reproduce the historical analysis from the bundles, clone them into two
sibling folders:

```powershell
git clone --branch main .\source\dsp408-protocol.bundle .\dsp408-protocol
git clone --branch main .\source\tracks-dsp-raider.bundle .\tracks-dsp-raider
```

Follow the build instructions for the revisions in the manifest. The clones
use the local bundles as their origins. If the package includes a separate
`windows-guide.patch`, inspect it against the bundled Raider revision before
applying it.

For static reverse engineering, inspect the installed editor executable and
its DLLs, rather than assuming the setup executable contains readable USB
methods. First determine whether each file is managed .NET or native code.
Correlate candidate encoding routines with the saved evidence before adding
USB operations.
