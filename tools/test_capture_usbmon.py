"""Synthetic pipe fixtures only: these tests never open usbmon or USB devices."""

import errno
import importlib.util
import io
import contextlib
import json
import os
from pathlib import Path
import select
import struct
import tempfile
import threading
import time
import unittest
from unittest import mock

SPEC = importlib.util.spec_from_file_location("capture_usbmon", Path(__file__).with_name("capture-usbmon.py"))
CAPTURE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CAPTURE)

HEADER = struct.Struct("=QBBBBHBBqiiII8s")
PCAP = struct.Struct("=IHHIIII")
PACKET = struct.Struct("=IIII")


def event(payload=b"", *, bus=5, device=6, phase="S", endpoint=2,
          urb_length=None, data_flag=0, captured_length=None, seconds=1700000000, micros=123456):
    return HEADER.pack(17, ord(phase), 1, endpoint, device, bus, ord("-"), data_flag,
                       seconds, micros, 0, len(payload) if urb_length is None else urb_length,
                       len(payload) if captured_length is None else captured_length, b"12345678") + payload


def decode_pcap(test, content):
    test.assertGreaterEqual(len(content), 24, "A classic PCAP global header is required")
    test.assertEqual((0xA1B2C3D4, 2, 4, 0, 0, 1048576, 189), PCAP.unpack_from(content))
    packets = []
    offset = 24
    while offset < len(content):
        test.assertGreaterEqual(len(content) - offset, 16, "No partial PCAP record headers")
        seconds, micros, included, original = PACKET.unpack_from(content, offset)
        offset += 16
        test.assertLessEqual(included, len(content) - offset, "No partial PCAP packet bodies")
        packets.append((seconds, micros, included, original, content[offset:offset + included]))
        offset += included
    return packets


class PipeCaptureTests(unittest.TestCase):
    def run_pipe(self, chunks=(), *, keep_open=False, duration=60, output=None, stats_reader=None, **limits):
        reader, writer = os.pipe2(os.O_NONBLOCK | os.O_CLOEXEC)
        stopped = threading.Event()
        errors = []

        def feed():
            try:
                for chunk in chunks:
                    if stopped.is_set():
                        break
                    pending = memoryview(chunk)
                    while pending and not stopped.is_set():
                        try:
                            written = os.write(writer, pending)
                            pending = pending[written:]
                        except BlockingIOError:
                            select.select([], [writer], [], 0.005)
                    time.sleep(0.001)
            except (BrokenPipeError, OSError) as failure:
                if not stopped.is_set():
                    errors.append(failure)
            finally:
                if not keep_open:
                    try:
                        os.close(writer)
                    except OSError:
                        pass

        thread = threading.Thread(target=feed, daemon=True)
        thread.start()
        result_stream = output if output is not None else io.BytesIO()
        try:
            result = CAPTURE.capture(reader, result_stream, 5, 6, duration,
                                     stats_reader=stats_reader or (lambda fd: (0, 0)), **limits)
            self.assertGreaterEqual(os.fstat(reader).st_size, 0, "The caller retains ownership of the input fd")
            return result, result_stream.getvalue()
        finally:
            stopped.set()
            thread.join(1)
            os.close(reader)
            try:
                os.close(writer)
            except OSError:
                pass
            self.assertFalse(thread.is_alive())
            self.assertEqual([], errors)

    # Reading text usbmon, dropping bytes, or rewriting headers would fail this fixture.
    def test_preserves_all_64_hid_bytes_and_native_header(self):
        raw = event(bytes(range(64)))
        result, content = self.run_pipe([raw])
        self.assertEqual(1, result["records"])
        self.assertEqual([(1700000000, 123456, 112, 112, raw)], decode_pcap(self, content))

    def test_reassembles_partial_headers_and_payloads(self):
        raw = event(bytes(range(64)))
        chunks = [raw[:1], raw[1:17], raw[17:47], raw[47:49], raw[49:77], raw[77:]]
        result, content = self.run_pipe(chunks)
        self.assertEqual(1, result["records"])
        self.assertEqual(raw, decode_pcap(self, content)[0][-1])

    def test_filters_foreign_bus_and_address_before_persisting_all_phases(self):
        selected = [event(b"selected-" + phase.encode(), phase=phase) for phase in "SCE"]
        result, content = self.run_pipe([event(b"FOREIGN-KEYBOARD", device=7), selected[0],
                                         event(b"FOREIGN-BUS", bus=4), *selected[1:]])
        self.assertEqual(3, result["records"])
        self.assertEqual(selected, [packet[-1] for packet in decode_pcap(self, content)])
        self.assertNotIn(b"FOREIGN", content)

    def test_truncation_keeps_original_length_and_marks_incomplete(self):
        raw = event(b"captured", urb_length=64)
        result, content = self.run_pipe([raw], keep_open=True, duration=20)
        self.assertEqual(1, result["truncated"])
        self.assertFalse(result["complete"])
        self.assertEqual((56, 112, raw), decode_pcap(self, content)[0][2:])

    def test_data_suppression_is_not_fabricated_as_missing_payload(self):
        raws = [event(phase="S", endpoint=0x81, urb_length=64, data_flag=ord("<")),
                event(phase="C", endpoint=2, urb_length=64, data_flag=ord(">"))]
        result, content = self.run_pipe(raws, keep_open=True, duration=20)
        self.assertEqual(0, result["truncated"])
        self.assertTrue(result["complete"])
        self.assertEqual([48, 48], [packet[3] for packet in decode_pcap(self, content)])

    def test_byte_limit_preserves_complete_packet_prefix(self):
        result, content = self.run_pipe([event(b"A"), event(b"B")], max_bytes=89)
        self.assertEqual("byte_limit", result["reason"])
        self.assertFalse(result["complete"])
        self.assertEqual(1, result["records"])
        self.assertEqual(89, len(content))
        self.assertEqual(event(b"A"), decode_pcap(self, content)[0][-1])

    def test_event_limit_does_not_write_one_extra_event(self):
        result, content = self.run_pipe([event(b"A"), event(b"B")], max_records=1)
        self.assertEqual("record_limit", result["reason"])
        self.assertFalse(result["complete"])
        self.assertEqual([event(b"A")], [packet[-1] for packet in decode_pcap(self, content)])

    def test_oversized_announced_payload_is_rejected_before_allocation(self):
        result, content = self.run_pipe([event(captured_length=1048577)])
        self.assertEqual("packet_limit", result["reason"])
        self.assertFalse(result["complete"])
        self.assertEqual([], decode_pcap(self, content))

    def test_packet_limit_includes_the_usbmon_header(self):
        result, content = self.run_pipe([event(bytes(1024))], max_packet=1024)
        self.assertEqual("packet_limit", result["reason"])
        self.assertEqual(0, result["records"])
        self.assertEqual(24, len(content))

    def test_packet_at_the_total_size_boundary_is_preserved(self):
        raw = event(bytes(1024 - 48))
        result, content = self.run_pipe([raw], max_packet=1024)
        self.assertEqual(1, result["records"])
        self.assertEqual(1024, PCAP.unpack_from(content)[5])
        self.assertEqual(1024, PACKET.unpack_from(content, 24)[2])
        self.assertEqual(raw, content[40:])

    def test_invalid_timestamp_and_orig_length_cannot_corrupt_pcap(self):
        for raw in [event(seconds=-1), event(micros=1000000), event(urb_length=0xFFFFFFFF)]:
            with self.subTest(raw_header=raw[:8]):
                result, content = self.run_pipe([raw])
                self.assertEqual("invalid_header", result["reason"])
                self.assertEqual([], decode_pcap(self, content))

    def test_no_traffic_finishes_at_the_absolute_deadline(self):
        started = time.monotonic()
        result, content = self.run_pipe(keep_open=True, duration=25)
        self.assertLess(time.monotonic() - started, 0.5)
        self.assertGreaterEqual(time.monotonic() - started, 0.015)
        self.assertEqual("duration", result["reason"])
        self.assertTrue(result["complete"])
        self.assertEqual([], decode_pcap(self, content))

    def test_event_fully_read_before_deadline_is_retained_at_deadline_boundary(self):
        reader, writer = os.pipe2(os.O_NONBLOCK)
        raw = event()
        os.write(writer, raw)
        output = io.BytesIO()
        calls = 0

        def now():
            nonlocal calls
            calls += 1
            return 0 if calls <= 2 else 2000000

        try:
            with mock.patch.object(CAPTURE.time, "monotonic_ns", side_effect=now):
                result = CAPTURE.capture(reader, output, 5, 6, 1, stats_reader=lambda fd: (0, 0))
            self.assertEqual(1, result["records"])
            self.assertTrue(result["complete"])
            self.assertEqual(raw, decode_pcap(self, output.getvalue())[0][-1])
        finally:
            os.close(reader)
            os.close(writer)

    def test_foreign_traffic_does_not_reset_deadline(self):
        started = time.monotonic()
        result, content = self.run_pipe([event(b"foreign", device=7)] * 1000, keep_open=True, duration=25)
        self.assertLess(time.monotonic() - started, 0.5)
        self.assertIn(result["reason"], ("duration", "deadline_partial"))
        self.assertEqual([], decode_pcap(self, content))

    def test_eof_before_deadline_is_incomplete(self):
        result, _ = self.run_pipe()
        self.assertEqual("eof", result["reason"])
        self.assertFalse(result["complete"])

    def test_eof_mid_header_preserves_valid_prefix(self):
        result, content = self.run_pipe([event(b"A"), event(b"B")[:19]])
        self.assertEqual("partial_event", result["reason"])
        self.assertFalse(result["complete"])
        self.assertEqual([event(b"A")], [packet[-1] for packet in decode_pcap(self, content)])

    def test_deadline_mid_payload_preserves_valid_prefix(self):
        result, content = self.run_pipe([event(b"A"), event(b"INCOMPLETE")[:-1]], keep_open=True, duration=25)
        self.assertEqual("deadline_partial", result["reason"])
        self.assertFalse(result["complete"])
        self.assertEqual([event(b"A")], [packet[-1] for packet in decode_pcap(self, content)])

    def test_drop_counters_are_accumulated_and_mark_recording_incomplete(self):
        counts = iter([(0, 2), (0, 3)])
        result, _ = self.run_pipe(keep_open=True, duration=10, stats_reader=lambda fd: next(counts))
        self.assertEqual(5, result["dropped"])
        self.assertFalse(result["complete"])

    def test_unavailable_stats_are_explicit_and_cannot_claim_lossless_capture(self):
        result, _ = self.run_pipe(keep_open=True, duration=10, stats_reader=lambda fd: None)
        self.assertIsNone(result["dropped"])
        self.assertFalse(result["complete"])

    def test_partial_disk_write_rolls_back_to_last_valid_record(self):
        class DiskFull(io.BytesIO):
            def write(self, data):
                if self.tell() >= 89:
                    super().write(data[:5])
                    raise OSError(errno.ENOSPC, "synthetic disk full")
                return super().write(data)

        result, content = self.run_pipe([event(b"A"), event(b"B")], output=DiskFull())
        self.assertEqual("output_error", result["reason"])
        self.assertFalse(result["complete"])
        self.assertEqual([event(b"A")], [packet[-1] for packet in decode_pcap(self, content)])

    def test_invalid_limits_fail_before_writing_any_output(self):
        for options in [dict(duration_ms=0), dict(duration_ms=60001), dict(max_bytes=23),
                        dict(max_bytes=67108865), dict(max_records=100001), dict(max_packet=1048577)]:
            with self.subTest(options=options):
                output = io.BytesIO()
                with self.assertRaises(ValueError):
                    CAPTURE.capture(-1, output, 5, 6, **options)
                self.assertEqual(b"", output.getvalue())


class SecurityAndCliTests(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.output = self.root / "selected.pcap"
        self.metadata = self.root / "selected.pcap.json"
        self.target = {"bus": 5, "device": 6, "vid": "0168", "pid": "0821", "sysfs_path": "synthetic-sysfs"}

    def tearDown(self):
        self.directory.cleanup()

    def test_output_and_sidecar_are_created_once_with_private_permissions(self):
        opened = CAPTURE._create_outputs(self.output)
        self.assertTrue(self.output.is_file())
        self.assertTrue(self.metadata.is_file())
        for stream in opened:
            stream.close()
        self.assertEqual(0o600, self.output.stat().st_mode & 0o777)
        self.assertEqual(0o600, self.metadata.stat().st_mode & 0o777)
        self.output.write_bytes(b"original recording")
        with self.assertRaises(FileExistsError):
            CAPTURE._create_outputs(self.output)
        self.assertEqual(b"original recording", self.output.read_bytes())

    def test_existing_sidecar_and_final_symlinks_are_never_replaced(self):
        self.metadata.write_bytes(b"old metadata")
        with self.assertRaises(FileExistsError):
            CAPTURE._create_outputs(self.output)
        self.assertFalse(self.output.exists())
        self.assertEqual(b"old metadata", self.metadata.read_bytes())
        self.metadata.unlink()
        evidence = self.root / "evidence.pcap"
        evidence.write_bytes(b"keep")
        self.output.symlink_to(evidence)
        with self.assertRaises(FileExistsError):
            CAPTURE._create_outputs(self.output)
        self.assertTrue(self.output.is_symlink())
        self.assertEqual(b"keep", evidence.read_bytes())

    def test_target_is_verified_from_current_sysfs_identity(self):
        target = self.root / "5-2"
        target.mkdir()
        for name, value in {"busnum": "5\n", "devnum": "6\n", "idVendor": "0168\n", "idProduct": "0821\n"}.items():
            (target / name).write_text(value, encoding="ascii")
        found = CAPTURE._verify_target(5, 6, "0168", "0821", self.root)
        self.assertEqual(str(target), found.get("sysfs_path"))
        (target / "idProduct").write_text("0001\n", encoding="ascii")
        with self.assertRaises(ValueError):
            CAPTURE._verify_target(5, 6, "0168", "0821", self.root)

    def test_root_without_positive_sudo_caller_is_rejected(self):
        for environment in [{}, {"SUDO_UID": "0", "SUDO_GID": "1000"},
                            {"SUDO_UID": "1000", "SUDO_GID": "0"},
                            {"SUDO_UID": "-1", "SUDO_GID": "1000"},
                            {"SUDO_UID": "4294967295", "SUDO_GID": "1000"}]:
            with self.subTest(environment=environment), mock.patch.object(CAPTURE.os, "geteuid", return_value=0), mock.patch.dict(os.environ, environment, clear=True):
                with self.assertRaises(PermissionError):
                    CAPTURE._caller()

    def test_privilege_drop_clears_groups_then_gid_then_uid(self):
        calls = []
        with mock.patch.object(CAPTURE.os, "setgroups", side_effect=lambda groups: calls.append(("groups", groups))), \
                mock.patch.object(CAPTURE.os, "setgid", side_effect=lambda gid: calls.append(("gid", gid))), \
                mock.patch.object(CAPTURE.os, "setuid", side_effect=lambda uid: calls.append(("uid", uid))), \
                mock.patch.object(CAPTURE.os, "getuid", return_value=1000), \
                mock.patch.object(CAPTURE.os, "geteuid", return_value=1000), \
                mock.patch.object(CAPTURE.os, "getgid", return_value=1000), \
                mock.patch.object(CAPTURE.os, "getegid", return_value=1000), \
                mock.patch.object(CAPTURE.os, "getgroups", return_value=[]), \
                mock.patch.object(CAPTURE.os, "getresuid", return_value=(1000, 1000, 1000)), \
                mock.patch.object(CAPTURE.os, "getresgid", return_value=(1000, 1000, 1000)):
            CAPTURE._drop_privileges((1000, 1000))
        self.assertEqual([("groups", []), ("gid", 1000), ("uid", 1000)], calls)

    def test_monitor_is_fixed_readonly_nonblocking_nofollow_and_character_only(self):
        actual_open = os.open
        calls = []

        def open_character(path, flags, *args, **kwargs):
            calls.append((path, flags))
            return actual_open("/dev/null", flags)

        with mock.patch.object(CAPTURE.os, "open", side_effect=open_character):
            fd = CAPTURE._open_monitor(5)
        self.assertIsInstance(fd, int)
        os.close(fd)
        self.assertEqual("/dev/usbmon5", calls[0][0])
        self.assertEqual(os.O_RDONLY, calls[0][1] & os.O_ACCMODE)
        self.assertTrue(calls[0][1] & os.O_NONBLOCK)
        self.assertTrue(calls[0][1] & os.O_NOFOLLOW)
        ordinary = actual_open(self.root / "ordinary", os.O_RDWR | os.O_CREAT, 0o600)
        with mock.patch.object(CAPTURE.os, "open", return_value=ordinary):
            with self.assertRaises(OSError):
                CAPTURE._open_monitor(5)
        with self.assertRaises(OSError):
            os.fstat(ordinary)

    def run_main(self, reader, *arguments, **patches):
        stdout, stderr = io.StringIO(), io.StringIO()
        with mock.patch.object(CAPTURE, "_verify_target", return_value=self.target), \
                mock.patch.object(CAPTURE, "_open_monitor", return_value=reader), \
                mock.patch.object(CAPTURE, "_caller", return_value=None), \
                mock.patch.object(CAPTURE, "_drop_stats", return_value=(0, 0)), \
                contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            result = CAPTURE.main(["--bus", "5", "--device", "6", "--out", str(self.output), *arguments])
        return result, stdout.getvalue(), stderr.getvalue()

    def test_cli_writes_filtered_pcap_and_incomplete_sidecar_on_eof(self):
        reader, writer = os.pipe2(os.O_NONBLOCK)
        os.write(writer, event(b"secret foreign", device=8) + event(bytes(range(64))))
        os.close(writer)
        try:
            status, stdout, stderr = self.run_main(reader, "--duration-ms", "30")
            self.assertEqual(1, status)
            summary = json.loads(stdout)
            self.assertEqual(1, summary["records"])
            saved = json.loads(self.metadata.read_text())
            self.assertFalse(saved["complete"])
            self.assertEqual("eof", saved["reason"])
            self.assertEqual("/dev/usbmon5", saved["source"])
            self.assertEqual("0168", saved["target"]["vid"])
            self.assertIsNotNone(saved["dropped"])
            self.assertIn("incomplete", stderr.lower())
            self.assertNotIn(b"secret foreign", self.output.read_bytes())
            self.assertEqual(64, len(decode_pcap(self, self.output.read_bytes())[0][-1]) - 48)
        finally:
            try:
                os.close(reader)
            except OSError:
                pass

    def test_cli_no_traffic_has_an_explicit_successful_interval_summary(self):
        reader, writer = os.pipe2(os.O_NONBLOCK)
        try:
            status, stdout, stderr = self.run_main(reader, "--duration-ms", "10")
            self.assertEqual(0, status)
            self.assertTrue(self.metadata.exists())
            self.assertTrue(json.loads(stdout)["complete"])
            self.assertEqual("", stderr)
        finally:
            os.close(writer)
            try:
                os.close(reader)
            except OSError:
                pass

    def test_root_opens_monitor_then_drops_before_creating_either_output(self):
        reader, writer = os.pipe2(os.O_NONBLOCK)
        os.close(writer)
        ordering = []
        actual_create = CAPTURE._create_outputs

        def opened(bus):
            self.assertEqual(5, bus)
            ordering.append("monitor")
            return reader

        def dropped(caller):
            self.assertEqual((1000, 1000), caller)
            self.assertFalse(self.output.exists())
            self.assertFalse(self.metadata.exists())
            ordering.append("drop")

        def created(path):
            ordering.append("files")
            return actual_create(path)

        with mock.patch.object(CAPTURE, "_caller", return_value=(1000, 1000)), \
                mock.patch.object(CAPTURE, "_verify_target", return_value=self.target), \
                mock.patch.object(CAPTURE, "_open_monitor", side_effect=opened), \
                mock.patch.object(CAPTURE, "_drop_privileges", side_effect=dropped), \
                mock.patch.object(CAPTURE, "_create_outputs", side_effect=created), \
                contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            CAPTURE.main(["--bus", "5", "--device", "6", "--out", str(self.output), "--duration-ms", "1"])
        try:
            self.assertEqual(["monitor", "drop", "files"], ordering)
        finally:
            try:
                os.close(reader)
            except OSError:
                pass

    def test_failed_privilege_drop_cannot_create_outputs(self):
        reader, writer = os.pipe2(os.O_NONBLOCK)
        os.close(writer)
        with mock.patch.object(CAPTURE, "_caller", return_value=(1000, 1000)), \
                mock.patch.object(CAPTURE, "_verify_target", return_value=self.target), \
                mock.patch.object(CAPTURE, "_open_monitor", return_value=reader), \
                mock.patch.object(CAPTURE, "_drop_privileges", side_effect=PermissionError("Synthetic drop failure")), \
                contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
            status = CAPTURE.main(["--bus", "5", "--device", "6", "--out", str(self.output)])
        try:
            self.assertEqual(1, status)
            self.assertFalse(self.output.exists())
            self.assertFalse(self.metadata.exists())
            with self.assertRaises(OSError):
                os.fstat(reader)
        finally:
            try:
                os.close(reader)
            except OSError:
                pass

    def test_check_is_metadata_and_access_only_without_monitor_open_or_outputs(self):
        stdout, stderr = io.StringIO(), io.StringIO()
        with mock.patch.object(CAPTURE, "_caller", return_value=None), \
                mock.patch.object(CAPTURE, "_verify_target", return_value=self.target), \
                mock.patch.object(CAPTURE, "_check_monitor", return_value={"readable": False, "character_device": True}), \
                mock.patch.object(CAPTURE, "_open_monitor") as opened, \
                contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            status = CAPTURE.main(["--bus", "5", "--device", "6", "--check", "--out", str(self.output)])
        self.assertEqual(1, status)
        self.assertFalse(self.output.exists())
        self.assertFalse(self.metadata.exists())
        self.assertFalse(opened.called)
        self.assertEqual("0168", json.loads(stdout.getvalue())["target"]["vid"])


if __name__ == "__main__":
    unittest.main()
