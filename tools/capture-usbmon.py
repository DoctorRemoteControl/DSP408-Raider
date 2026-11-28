#!/usr/bin/env python3
"""Passive Linux usbmon read(2) -> native-endian classic PCAP, LINKTYPE_USB_LINUX.

The binary read API supplies a 48-byte header followed by len_cap bytes, with
partial reads allowed. Text usbmon can truncate a 64-byte HID report to 32 bytes.
Format reference: https://docs.kernel.org/usb/usbmon.html (binary API).
This module never opens a USB/HID device or submits USB requests.
"""

import argparse
import errno
import fcntl
import grp
import json
import os
from pathlib import Path
import pwd
import select
import stat
import struct
import sys
import time

MAX_BYTES = 64 * 1024 * 1024
MAX_RECORDS = 100000
MAX_PACKET = 1024 * 1024
HEADER = struct.Struct("=QBBBBHBBqiiII8s")
PCAP_HEADER = struct.Struct("=IHHIIII")
PCAP_RECORD = struct.Struct("=IIII")
MON_IOCG_STATS = 0x80089203

REASONS = {
    "duration": "The requested capture interval finished.",
    "eof": "The monitor closed before the deadline; check monitor availability and retry with a new output file.",
    "partial_event": "The monitor closed during an event; the incomplete event was omitted.",
    "deadline_partial": "The deadline interrupted an event; the incomplete event was omitted. Repeat with a new file if needed.",
    "byte_limit": "The output byte limit was reached; continue into a new capture file.",
    "record_limit": "The record limit was reached; continue into a new capture file.",
    "packet_limit": "The monitor announced a payload above the packet limit; the event was not allocated or written.",
    "invalid_header": "The selected event has a timestamp or original length that classic PCAP cannot represent.",
    "read_error": "The monitor could not be read; check monitor availability and access.",
    "output_error": "The output could not be written; check free disk space and filesystem health.",
    "interrupted": "Capture was interrupted; only complete packets were retained.",
    "dropped": "The kernel dropped monitor events; repeat into a new file with less unrelated bus traffic.",
    "truncated": "Selected payloads were already truncated by usbmon; this recording does not contain their missing bytes.",
    "stats_unavailable": "Kernel drop statistics are unavailable; recording completeness cannot be verified.",
}


def _bounded_integer(name, value, minimum, maximum):
    if isinstance(value, bool) or not isinstance(value, int) or not minimum <= value <= maximum:
        raise ValueError(f"{name} must be an integer between {minimum} and {maximum}.")


def _drop_stats(fd):
    """Read/reset only this monitor reader's statistics; never touch USB hardware."""
    value = bytearray(8)
    try:
        fcntl.ioctl(fd, MON_IOCG_STATS, value, True)
    except OSError:
        return None
    return struct.unpack("=II", value)


def _write_all(output, data):
    pending = memoryview(data)
    while pending:
        count = output.write(pending)
        if count is None or count <= 0:
            raise OSError(errno.EIO, "Output write made no progress.")
        pending = pending[count:]


def _rollback(output, position):
    """Retain the last valid PCAP prefix after a short/failed regular-file write."""
    try:
        output.seek(position)
        output.truncate(position)
    except (OSError, ValueError, AttributeError):
        return False
    return True


def capture(fd, output, bus, device, duration_ms=5000, *, max_bytes=MAX_BYTES,
            max_records=MAX_RECORDS, max_packet=MAX_PACKET, stats_reader=None, source="provided-fd"):
    """Capture from a caller-owned fd to an empty seekable binary output stream.

    No hardware/root is needed: a pipe carrying binary usbmon events is valid.
    The fd stays open, and its original blocking mode is restored on return.
    Selected complete packets are retained even when the result is incomplete.
    Unknown drop statistics are explicit and never produce complete=True.
    """
    _bounded_integer("bus", bus, 1, 65535)
    _bounded_integer("device", device, 1, 127)
    _bounded_integer("duration_ms", duration_ms, 1, 60000)
    _bounded_integer("max_bytes", max_bytes, 24, MAX_BYTES)
    _bounded_integer("max_records", max_records, 1, MAX_RECORDS)
    _bounded_integer("max_packet", max_packet, 48, MAX_PACKET)
    if not output.seekable() or output.tell() != 0:
        raise ValueError("Output must be an empty seekable binary stream.")
    output.seek(0, os.SEEK_END)
    if output.tell() != 0:
        raise ValueError("Output must be empty; existing content is never overwritten.")
    output.seek(0)
    stats_reader = _drop_stats if stats_reader is None else stats_reader
    started = time.monotonic_ns()
    deadline = started + duration_ms * 1000000
    result = {"format": "pcap-usb-linux", "linktype": 189, "source": source,
              "target": {"bus": bus, "device": device}, "duration_ms": duration_ms,
              "complete": False, "reason": "duration", "records": 0, "truncated": 0,
              "dropped": None, "bytes": 0, "warnings": []}
    old_flags = None
    statistics = []
    raw_header = bytearray()
    fields = None
    payload = bytearray()
    consumed = 0
    selected = False
    reason = "duration"
    try:
        old_flags = fcntl.fcntl(fd, fcntl.F_GETFL)
        if not old_flags & os.O_NONBLOCK:
            fcntl.fcntl(fd, fcntl.F_SETFL, old_flags | os.O_NONBLOCK)
        statistics.append(stats_reader(fd))
        try:
            _write_all(output, PCAP_HEADER.pack(0xA1B2C3D4, 2, 4, 0, 0, max_packet, 189))
        except OSError:
            reason = "output_error"
            raise
        result["bytes"] = 24
        poller = select.poll()
        poller.register(fd, select.POLLIN | select.POLLHUP | select.POLLERR | select.POLLNVAL)
        while True:
            # Preserve an event whose final byte was already read before checking
            # whether another read is permitted by the absolute deadline.
            if fields is not None and consumed == fields[12]:
                if selected:
                    captured = 48 + fields[12]
                    original = 48 + max(fields[12], fields[11] if fields[7] == 0 else 0)
                    if result["bytes"] + 16 + captured > max_bytes:
                        reason = "byte_limit"
                        break
                    packet = PCAP_RECORD.pack(fields[8], fields[9], captured, original) + raw_header + payload
                    try:
                        _write_all(output, packet)
                    except OSError:
                        reason = "output_error"
                        raise
                    result["bytes"] += len(packet)
                    result["records"] += 1
                    if original > captured:
                        result["truncated"] += 1
                    if result["records"] >= max_records:
                        reason = "record_limit"
                        break
                    if result["bytes"] >= max_bytes:
                        reason = "byte_limit"
                        break
                raw_header.clear()
                payload.clear()
                fields = None
                consumed = 0
                selected = False
                continue
            remaining = deadline - time.monotonic_ns()
            if remaining <= 0:
                reason = "deadline_partial" if raw_header else "duration"
                break
            try:
                ready = poller.poll(max(1, (remaining + 999999) // 1000000))
            except InterruptedError:
                continue
            if not ready:
                continue
            needed = 48 - len(raw_header) if fields is None else fields[12] - consumed
            try:
                chunk = os.read(fd, min(needed, 65536))
            except (BlockingIOError, InterruptedError):
                continue
            if not chunk:
                reason = "partial_event" if raw_header else "eof"
                break
            if fields is None:
                raw_header.extend(chunk)
                if len(raw_header) == 48:
                    fields = HEADER.unpack(raw_header)
                    if 48 + fields[12] > max_packet:
                        reason = "packet_limit"
                        break
                    selected = fields[5] == bus and fields[4] == device
                    original = 48 + max(fields[12], fields[11] if fields[7] == 0 else 0)
                    if selected and (not 0 <= fields[8] <= 0xFFFFFFFF or not 0 <= fields[9] < 1000000
                                     or original > 0xFFFFFFFF):
                        reason = "invalid_header"
                        break
            else:
                consumed += len(chunk)
                if selected:
                    payload.extend(chunk)
    except KeyboardInterrupt:
        reason = "interrupted"
    except OSError as failure:
        if reason != "output_error":
            reason = "read_error"
        result["error_errno"] = failure.errno
        if not _rollback(output, result["bytes"]):
            result["warnings"].append("The output prefix could not be repaired after an I/O error.")
    finally:
        try:
            statistics.append(stats_reader(fd))
        except OSError:
            statistics.append(None)
        if old_flags is not None:
            try:
                fcntl.fcntl(fd, fcntl.F_SETFL, old_flags)
            except OSError:
                result["warnings"].append("The caller-owned descriptor's original blocking mode could not be restored.")
                if reason == "duration":
                    reason = "read_error"
    if statistics and all(sample is not None for sample in statistics):
        result["dropped"] = sum(sample[1] for sample in statistics)
    if reason == "duration":
        if result["dropped"] is None:
            reason = "stats_unavailable"
        elif result["dropped"]:
            reason = "dropped"
        elif result["truncated"]:
            reason = "truncated"
    result["complete"] = reason == "duration" and not result["truncated"] and result["dropped"] == 0
    result["reason"] = reason
    result["message"] = REASONS[reason]
    result["elapsed_ms"] = (time.monotonic_ns() - started) / 1000000
    return result


def _caller():
    if os.geteuid() != 0:
        return None
    try:
        values = [os.environ.get(name, "") for name in ("SUDO_UID", "SUDO_GID")]
        if any(not value.isascii() or not value.isdecimal() or len(value) > 10 for value in values):
            raise ValueError()
        uid, gid = (int(value) for value in values)
        if not 0 < uid < 0xFFFFFFFF or not 0 < gid < 0xFFFFFFFF:
            raise ValueError()
        pwd.getpwuid(uid)
        grp.getgrgid(gid)
        return uid, gid
    except (ValueError, KeyError, OverflowError):
        raise PermissionError("Direct root capture is refused. Run from a normal account; use sudo only with valid positive SUDO_UID and SUDO_GID.") from None


def _drop_privileges(caller):
    if caller is None:
        if os.geteuid() == 0:
            raise PermissionError("A normal caller is required before creating capture output.")
        return
    uid, gid = caller
    os.setgroups([])
    os.setgid(gid)
    os.setuid(uid)
    if (os.getuid() != uid or os.geteuid() != uid or os.getgid() != gid or os.getegid() != gid
            or os.getgroups() or os.getresuid() != (uid, uid, uid) or os.getresgid() != (gid, gid, gid)):
        raise PermissionError("The normal caller's identity could not be established; no output will be created.")


def _hex_id(value):
    if len(value) != 4 or any(character not in "0123456789abcdefABCDEF" for character in value):
        raise ValueError("USB vendor and product IDs must have exactly four hexadecimal digits.")
    return value.lower()


def _sysfs_value(path):
    with path.open("r", encoding="ascii") as stream:
        value = stream.read(65)
    if len(value) > 64:
        raise ValueError("The USB sysfs identity field is too long.")
    return value.strip()


def _verify_target(bus, device, vid, pid, sysfs_root=Path("/sys/bus/usb/devices")):
    _bounded_integer("bus", bus, 1, 65535)
    _bounded_integer("device", device, 1, 127)
    vid, pid = _hex_id(vid), _hex_id(pid)
    matches = []
    for path in sysfs_root.iterdir():
        try:
            actual_bus = int(_sysfs_value(path / "busnum"), 10)
            actual_device = int(_sysfs_value(path / "devnum"), 10)
        except (OSError, ValueError, UnicodeError):
            continue
        if actual_bus != bus or actual_device != device:
            continue
        actual_vid = _hex_id(_sysfs_value(path / "idVendor"))
        actual_pid = _hex_id(_sysfs_value(path / "idProduct"))
        if (actual_vid, actual_pid) != (vid, pid):
            raise ValueError(f"Bus {bus} device {device} is {actual_vid}:{actual_pid}, not the requested {vid}:{pid}; recheck the current USB address.")
        matches.append({"bus": bus, "device": device, "vid": actual_vid,
                        "pid": actual_pid, "sysfs_path": str(path)})
    if len(matches) != 1:
        raise ValueError(f"Expected one current USB device {vid}:{pid} at bus {bus} device {device}; recheck sysfs and the current address.")
    return matches[0]


def _open_monitor(bus):
    _bounded_integer("bus", bus, 1, 65535)
    fd = os.open(f"/dev/usbmon{bus}", os.O_RDONLY | os.O_NONBLOCK | os.O_NOFOLLOW | os.O_CLOEXEC)
    try:
        if not stat.S_ISCHR(os.fstat(fd).st_mode):
            raise OSError(errno.ENODEV, "The fixed usbmon path is not a character device.")
    except BaseException:
        os.close(fd)
        raise
    return fd


def _create_outputs(path):
    path = Path(path)
    sidecar = Path(str(path) + ".json")
    # Preflight gives a clean failure for either existing artifact; O_EXCL is
    # still authoritative against races. Already-created files are never deleted.
    for candidate in (path, sidecar):
        if os.path.lexists(candidate):
            raise FileExistsError(errno.EEXIST, "Output or metadata already exists; choose a new filename.", str(candidate))
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC
    output = os.fdopen(os.open(path, flags, 0o600), "wb", buffering=0)
    try:
        metadata = os.fdopen(os.open(sidecar, flags, 0o600), "wb", buffering=0)
    except BaseException:
        output.close()
        raise
    return output, metadata


def _check_monitor(bus):
    source = f"/dev/usbmon{bus}"
    try:
        mode = os.stat(source, follow_symlinks=False).st_mode
    except OSError:
        return {"readable": False, "character_device": False}
    character = stat.S_ISCHR(mode)
    return {"readable": character and os.access(source, os.R_OK, effective_ids=True), "character_device": character}


def _write_metadata(stream, metadata):
    serialized = (json.dumps(metadata, indent=2, sort_keys=True) + "\n").encode("utf-8")
    stream.seek(0)
    _write_all(stream, serialized)
    stream.truncate()
    stream.flush()
    os.fsync(stream.fileno())


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--bus", type=int, required=True, help="Current USB bus number; /dev/usbmonN only.")
    parser.add_argument("--device", type=int, required=True, help="Current USB device address, not a HID index.")
    parser.add_argument("--out", type=Path, help="New PCAP file; FILE.json is also created once with mode 0600.")
    parser.add_argument("--duration-ms", type=int, default=5000, help="One absolute deadline, 1..60000 ms (default: 5000).")
    parser.add_argument("--vid", default="0168", help="Expected vendor ID (default: 0168).")
    parser.add_argument("--pid", default="0821", help="Expected product ID (default: 0821).")
    parser.add_argument("--check", action="store_true", help="Check sysfs metadata and monitor access only; no monitor open or output files.")
    args = parser.parse_args(argv)
    if args.out is None and not args.check:
        parser.error("--out is required unless --check is used.")
    monitor = None
    output = metadata = None
    try:
        _bounded_integer("bus", args.bus, 1, 65535)
        _bounded_integer("device", args.device, 1, 127)
        _bounded_integer("duration_ms", args.duration_ms, 1, 60000)
        caller = _caller()
        target = _verify_target(args.bus, args.device, args.vid, args.pid)
        source = f"/dev/usbmon{args.bus}"
        if args.check:
            _drop_privileges(caller)
            access = _check_monitor(args.bus)
            print(json.dumps({"target": target, "source": source, **access}, sort_keys=True))
            if not access["readable"]:
                print("Monitor access is unavailable. No permissions were changed. If the existing character device is present, run capture with sudo from your normal account.", file=sys.stderr)
                return 1
            return 0
        monitor = _open_monitor(args.bus)
        _drop_privileges(caller)
        # Recheck identity after the privileged open and irreversible drop.
        target = _verify_target(args.bus, args.device, args.vid, args.pid)
        output, metadata = _create_outputs(args.out)
        _write_metadata(metadata, {"complete": False, "reason": "capture_in_progress", "records": 0,
                                   "truncated": 0, "dropped": None, "target": target, "source": source})
        result = capture(monitor, output, args.bus, args.device, args.duration_ms, source=source)
        result["target"] = target
        try:
            _verify_target(args.bus, args.device, args.vid, args.pid)
            result["target_end_verified"] = True
        except (OSError, ValueError):
            result["target_end_verified"] = False
            result["complete"] = False
            result["reason"] = "target_changed"
            result["message"] = "The selected USB identity changed or disappeared; recheck its current bus and device address."
        output.flush()
        os.fsync(output.fileno())
        _write_metadata(metadata, result)
        print(json.dumps(result, sort_keys=True))
        if not result["complete"]:
            print("Capture incomplete: " + result["message"], file=sys.stderr)
        for warning in result["warnings"]:
            print("Warning: " + warning, file=sys.stderr)
        return 0 if result["complete"] else 1
    except KeyboardInterrupt:
        print("Capture interrupted; any created sidecar remains incomplete.", file=sys.stderr)
        return 1
    except (OSError, ValueError) as failure:
        print(f"Capture failed: {failure}", file=sys.stderr)
        return 1
    finally:
        for stream in (output, metadata):
            if stream is not None:
                try:
                    stream.close()
                except OSError:
                    print("An output file could not be closed; check filesystem health.", file=sys.stderr)
        if monitor is not None:
            os.close(monitor)


if __name__ == "__main__":
    sys.exit(main())
