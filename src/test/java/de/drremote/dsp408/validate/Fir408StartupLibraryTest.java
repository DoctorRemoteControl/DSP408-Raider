package de.drremote.dsp408.validate;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.protocol.DspFrameCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Fir408StartupLibraryTest {
    private static final HexFormat HEX = HexFormat.ofDelimiter(" ").withUpperCase();

    @Test
    void expandedCatalogMatchesPrimaryProtocolAndParameterGroups() throws IOException {
        var mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        JsonNode primary = mapper.readTree(Path.of("DspLib-408-fir.json").toFile());
        JsonNode expanded = mapper.readTree(Path.of("DspLib-408-fir.full.json").toFile());
        assertEquals(primary.path("protocol"), expanded.path("protocol"));
        assertEquals(primary.path("evidence_policy"), expanded.path("evidence_policy"));
        assertFalse(primary.has("editor_evidence"), "The DSP408 v1.05 editor evidence belongs to the classic catalog");
        assertEquals(primary.path("value_models"), expanded.path("value_models"));
        primary.path("parameters").fields().forEachRemaining(entry ->
                assertEquals(entry.getValue(), expanded.path("parameters").path(entry.getKey()), entry.getKey()));
        JsonNode controls = expanded.at("/fir_specific_ui_controls/controls");
        assertEquals(primary.at("/parameters/fir_window_function/write/editor_labels/items"),
                controls.at("/window_function/visible_values"));
        JsonNode taps = controls.at("/tap_count/visible_values");
        assertEquals(25, taps.size());
        for (int raw = 0; raw < taps.size(); raw++) {
            assertEquals(256 + 32 * raw, taps.get(raw).asInt());
        }
        assertEquals(primary.at("/parameters/fir_ok_apply/status"), controls.at("/ok_apply/protocol_status"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void catalogMatchesTheRecordedFir408Startup(String library) throws IOException {
        var mapper = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
        JsonNode catalog = mapper.readTree(Path.of(library).toFile());
        JsonNode protocol = catalog.path("protocol");
        JsonNode session = protocol.path("session");
        List<byte[]> frames = capturedFrames();
        byte[] identityReply = payload(frames, 4);

        assertAll(
                () -> assertExchange(session.path("handshake_init"), frames, 1),
                () -> assertExchange(session.path("device_info"), frames, 3),
                () -> assertExchange(session.path("system_info"), frames, 5),
                () -> assertSystemInfoFields(session.path("system_info"), payload(frames, 6)),
                () -> assertExchange(session.path("startup_preset_flags"), frames, 7),
                () -> assertExchange(session.path("active_preset_slot"), frames, 9),
                () -> assertExchange(session.path("keepalive"), frames, 137),
                () -> assertEquals(HEX.formatHex(payload(frames, 138)), session.at("/ack/rx_payload_hex").asText()),
                () -> assertEquals(HEX.formatHex(payload(frames, 189)), session.at("/end_session/tx_payload_hex").asText()),
                () -> assertEquals("FIR408", catalog.at("/device/short_name").asText()),
                () -> assertEquals(new String(identityReply, 4, identityReply.length - 4, StandardCharsets.US_ASCII),
                        session.at("/device_info/ascii").asText()),
                () -> assertFirDisplayWindows(session.path("startup_fir_windows"), frames),
                () -> assertConfigurationDump(protocol.path("block_dump"), frames),
                () -> assertChannelNames(catalog.at("/parameters/channel_names/read"), frames),
                () -> assertLinkMasks(catalog.at("/parameters/linking/read"), frames),
                () -> assertLinkAndCopyEditorBehavior(catalog.path("parameters")),
                () -> assertPresetDirectory(catalog.at("/parameters/preset_management/read"), frames),
                () -> assertPresetBackupLayout(catalog.path("parameters")),
                () -> assertRuntimeMeters(catalog.at("/parameters/meters/read"), frames),
                () -> assertTestToneEvidence(catalog, payload(frames, 136)),
                () -> assertEditorConnectionTarget(catalog),
                () -> assertNoConflictingLibraryLocations(catalog)
        );
    }

    private static void assertEditorConnectionTarget(JsonNode catalog) {
        JsonNode models = catalog.path("value_models");
        JsonNode id = models.path("device_id");
        assertEquals(250, id.at("/gui_range/1").asInt());
        assertEquals(1, id.at("/editor_internal_target_range/0").asInt());
        assertEquals(254, id.at("/editor_internal_target_range/1").asInt());
        assertEquals("192.168.1.101", models.at("/network_ip/editor_initial_target_ip").asText());

        for (String parameter : new String[]{"device_id", "network_ip"}) {
            JsonNode entry = catalog.path("parameters").path(parameter);
            assertEquals("editor_connection_target", entry.at("/ui/scope").asText());
            assertFalse(entry.at("/write/editor_setup/device_write_packet_emitted").asBoolean(true));
        }
        byte[] announcement = HEX.parseHex(catalog.at("/parameters/network_ip/read/example_payload_hex").asText());
        assertEquals(0xB8, Byte.toUnsignedInt(announcement[3]));
        assertArrayEquals(new byte[]{(byte) 192, (byte) 168, 0, (byte) 166}, Arrays.copyOfRange(announcement, 4, 8));
    }

    private static void assertSystemInfoFields(JsonNode definition, byte[] reply) {
        JsonNode fields = definition.path("response_fields");
        assertEquals(7, reply.length - 4);
        assertEquals(4, fields.at("/pts_switch/payload_offset").asInt());
        assertEquals(9, fields.at("/operator_password_required/payload_offset").asInt());
        assertEquals(10, fields.at("/lock_mode_setup_available/payload_offset").asInt());
        assertEquals(0, reply[fields.at("/pts_switch/payload_offset").asInt()]);
        assertEquals(0, reply[fields.at("/operator_password_required/payload_offset").asInt()]);
        assertEquals(0, reply[fields.at("/lock_mode_setup_available/payload_offset").asInt()]);

        JsonNode time = fields.path("pts_time");
        JsonNode now = fields.path("pts_now");
        assertEquals(5, time.path("payload_offset").asInt());
        assertEquals(7, now.path("payload_offset").asInt());
        assertEquals("u16be", time.path("type").asText());
        assertEquals("u16be", now.path("type").asText());
        ByteBuffer words = ByteBuffer.wrap(reply).order(ByteOrder.BIG_ENDIAN);
        assertEquals(9999, Short.toUnsignedInt(words.getShort(time.path("payload_offset").asInt())));
        assertEquals(0, Short.toUnsignedInt(words.getShort(now.path("payload_offset").asInt())));
    }

    private static void assertTestToneEvidence(JsonNode catalog, byte[] finalBlock) {
        JsonNode tone = catalog.at("/parameters/test_tone_generator");
        JsonNode read = tone.path("read");
        JsonNode dumpFields = read.path("editor_expected_dump_fields");
        int dataEnd = 31 * 50 + finalBlock.length - 5;
        assertEquals(0x1F, Byte.toUnsignedInt(finalBlock[4]));
        assertEquals("unknown_fir408_readback", read.path("status").asText());
        assertEquals(dataEnd, dumpFields.path("observed_fir408_dump_size_bytes").asInt());
        assertEquals(dataEnd, dumpFields.path("source_absolute_offset").asInt());
        assertEquals(dataEnd + 2, dumpFields.path("sine_frequency_raw_absolute_offset").asInt());
        assertArrayEquals(finalBlock, HEX.parseHex(dumpFields.path("observed_final_block_payload_hex").asText()));
        assertFalse(read.at("/editor_dispatch/has_test_tone_reply_handler").asBoolean(true));

        JsonNode write = tone.path("write");
        assertEquals("current_combo_index", write.at("/editor_behavior/frequency_source").asText());
        JsonNode ack = write.path("same_value_ack_capture");
        assertEquals("00 01 03 39 00 00", ack.path("request_payload_hex").asText());
        assertEquals(catalog.at("/protocol/session/ack/rx_payload_hex").asText(),
                ack.path("reply_payload_hex").asText());

        JsonNode frequency = catalog.at("/value_models/test_tone_sine_frequency");
        assertEquals(0, frequency.at("/editor_selector_evidence/default_selector").asInt(-1));
        JsonNode mapping = frequency.path("selector_mapping");
        List<String> labels = List.of("20Hz", "25Hz", "31.5Hz", "40Hz", "50Hz", "63Hz", "80Hz", "100Hz",
                "125Hz", "160Hz", "200Hz", "250Hz", "315Hz", "400Hz", "500Hz", "630Hz", "800Hz", "1KHz",
                "1.25KHz", "1.6KHz", "2KHz", "2.5KHz", "3.15KHz", "4KHz", "5KHz", "6.3KHz", "8KHz",
                "10KHz", "12.5KHz", "16KHz", "20KHz");
        assertEquals(labels.size(), mapping.size());
        for (int selector = 0; selector < labels.size(); selector++) {
            assertEquals(selector, mapping.path(labels.get(selector)).asInt(-1));
        }
    }

    private static void assertRuntimeMeters(JsonNode read, List<byte[]> frames) {
        byte[] request = HEX.parseHex(read.path("request_payload_hex").asText());
        byte[] header = HEX.parseHex(read.at("/response_structure/header_bytes/observed_template_hex").asText());
        int replyLength = read.path("response_length_bytes_observed").asInt();
        JsonNode mapping = read.path("slot_mapping");
        JsonNode slots = mapping.path("slots");
        JsonNode status = read.path("input_runtime_status_byte");
        JsonNode limiter = read.path("limiter_indicator_runtime");
        assertEquals(40, status.path("payload_offset").asInt());
        assertEquals(41, limiter.path("payload_offset").asInt());
        assertEquals("confirmed_in_editor_v112_physical_mapping_partially_verified", mapping.path("status").asText());
        assertEquals(12, slots.size());
        List<String> channels = List.of("InA", "InB", "InC", "InD",
                "Out1", "Out2", "Out3", "Out4", "Out5", "Out6", "Out7", "Out8");
        for (int slot = 0; slot < slots.size(); slot++) {
            JsonNode definition = slots.get(slot);
            int start = header.length + 3 * slot;
            assertEquals(slot, definition.path("slot").asInt());
            assertEquals(start + ".." + (start + 2), definition.path("offset_range").asText());
            assertEquals(channels.get(slot), definition.path("channel").asText());
            assertEquals("confirmed_in_editor_v112", definition.path("status").asText());
            if (slot < 4) {
                assertEquals(channels.get(slot), status.at("/editor_evidence/bit_mapping/bit" + slot).asText());
            } else {
                assertEquals(channels.get(slot), limiter.at("/bit_mapping/bit" + (slot - 4)).asText());
            }
        }
        for (int frame = 139; frame < 189; frame += 2) {
            assertArrayEquals(request, payload(frames, frame));
            byte[] reply = payload(frames, frame + 1);
            assertArrayEquals(header, Arrays.copyOf(reply, header.length));
            assertEquals(replyLength, reply.length);
            assertEquals(0, reply[status.path("payload_offset").asInt()]);
            assertEquals(0, reply[limiter.path("payload_offset").asInt()]);
            for (int slot = 0; slot < slots.size(); slot++) {
                assertEquals(0x36, Byte.toUnsignedInt(reply[header.length + slot * 3 + 1]));
            }
        }

        byte[] idle = Arrays.copyOfRange(payload(frames, 140), header.length, header.length + 3);
        JsonNode floatModel = read.at("/value_encoding/original_editor_float_model");
        JsonNode idleEvidence = floatModel.path("idle_capture");
        assertArrayEquals(HEX.parseHex(idleEvidence.path("example_slot_hex").asText()), idle);
        JsonNode byteOrder = floatModel.path("float32_bytes_le_from_slot");
        assertTrue(byteOrder.get(0).isNull());
        byte[] floatBytes = {
            (byte) floatModel.path("null_byte_value").asInt(),
            idle[byteOrder.get(1).asInt()],
            idle[byteOrder.get(2).asInt()],
            idle[byteOrder.get(3).asInt()]
        };
        double idleAmplitude = ByteBuffer.wrap(floatBytes).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        assertEquals(idleEvidence.path("example_display_level_db").asDouble(), 20 * Math.log10(idleAmplitude), 0.01);

        JsonNode silence = read.at("/value_encoding/silence_sentinel");
        assertEquals(1, silence.path("offset_within_slot").asInt(-1));
        assertEquals("FF", silence.path("byte_hex").asText());
        assertEquals(0.0, silence.path("editor_amplitude").asDouble(-1.0));
        assertEquals(-140.0, 20 * Math.log10(floatModel.path("zero_amplitude_substitute").asDouble()), 1e-12);
        assertEquals(-60.0, silence.path("controller_level_db").asDouble());
        assertTrue(read.at("/value_encoding/physical_level_calibration/formula").asText().contains("slot[1] == 0xFF"));
        assertTrue(read.at("/clip_indicator_runtime/derivation").asText().contains("slot[1] != 0xFF"));
        byte[] silenceSlot = HEX.parseHex(silence.path("test_slot_hex").asText());
        int rawSilence = Short.toUnsignedInt(ByteBuffer.wrap(silenceSlot).order(ByteOrder.LITTLE_ENDIAN).getShort());
        assertTrue(rawSilence >= read.at("/clip_indicator_runtime/threshold_raw_precise").asDouble());
        assertEquals(0xFF, Byte.toUnsignedInt(silenceSlot[silence.path("offset_within_slot").asInt()]));

        JsonNode usage = read.path("dsp_utilization_runtime");
        int offset = usage.path("payload_offset").asInt();
        int width = usage.path("payload_width_bytes").asInt();
        assertEquals("i32le", usage.path("type").asText());
        assertEquals(4, width);
        assertEquals(replyLength, offset + width);
        byte[] example = Arrays.copyOfRange(payload(frames, 140), offset, offset + width);
        assertEquals(usage.path("example_bytes_hex").asText(), HEX.formatHex(example));
        int raw = ByteBuffer.wrap(example).order(ByteOrder.LITTLE_ENDIAN).getInt();
        assertEquals(usage.path("example_raw_value").asInt(), raw);
        assertEquals(usage.path("example_display_percent").asDouble(),
                Math.round((4809.0 - raw) * 1000.0 / 4809.0) / 10.0);
    }

    private static List<byte[]> capturedFrames() throws IOException {
        try (var capture = Fir408StartupLibraryTest.class.getResourceAsStream(
                "/fixtures/fir408-startup-frames.hex");
             var reader = new BufferedReader(new InputStreamReader(capture, StandardCharsets.US_ASCII))) {
            var frames = new ArrayList<byte[]>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.startsWith("#")) {
                    byte[] frame = HEX.parseHex(line);
                    assertTrue(DspFrameCodec.decode(frame).checksumValid(), "Frame " + (frames.size() + 1));
                    assertEquals(Byte.toUnsignedInt(frame[4]) + 8, frame.length);
                    frames.add(frame);
                }
            }
            assertEquals(189, frames.size());
            return frames;
        }
    }

    private static byte[] payload(List<byte[]> frames, int frameNumber) {
        return DspFrameCodec.decode(frames.get(frameNumber - 1)).payload();
    }

    private static void assertExchange(JsonNode definition, List<byte[]> frames, int firstFrame) {
        assertEquals(HEX.formatHex(frames.get(firstFrame - 1)), definition.path("tx_frame_hex").asText());
        assertEquals(HEX.formatHex(payload(frames, firstFrame)), definition.path("tx_payload_hex").asText());
        assertEquals(HEX.formatHex(payload(frames, firstFrame + 1)), definition.path("rx_payload_hex").asText());
    }

    private static void assertFirDisplayWindows(JsonNode windows, List<byte[]> frames) {
        JsonNode offsets = windows.path("offsets");
        assertEquals(12, offsets.size());
        assertEquals("little_endian", windows.path("request_offset_byte_order").asText());
        assertEquals("big_endian", windows.path("response_offset_byte_order").asText());
        for (int index = 0; index < offsets.size(); index++) {
            byte[] request = payload(frames, 49 + 2 * index);
            byte[] reply = payload(frames, 50 + 2 * index);
            int offset = offsets.get(index).asInt();
            byte low = (byte) offset;
            byte high = (byte) (offset >>> 8);
            assertArrayEquals(new byte[]{0, 1, 4, 0x56, (byte) windows.path("channel_selector").asInt(), low, high},
                    request);
            assertArrayEquals(new byte[]{1, 0, 0x38, 0x56, request[4], high, low},
                    Arrays.copyOf(reply, 7));
            assertEquals(windows.path("data_bytes").asInt(), reply.length - 7);
        }
    }

    private static void assertConfigurationDump(JsonNode dump, List<byte[]> frames) {
        assertEquals("0x27", dump.at("/read_command/command").asText());
        assertEquals("0x24", dump.at("/read_response/command").asText());
        JsonNode layout = dump.path("observed_layout");
        assertEquals(32, layout.path("block_count").asInt());
        assertEquals(32, dump.path("blocks_hex").size());
        int assembledBytes = 0;
        for (int block = 0; block < 32; block++) {
            byte[] request = payload(frames, 73 + 2 * block);
            byte[] reply = payload(frames, 74 + 2 * block);
            int size = layout.path(block == 31 ? "last_block_length" : "regular_block_length").asInt();
            assertEquals("%02X".formatted(block), dump.path("blocks_hex").get(block).asText());
            assertArrayEquals(new byte[]{0, 1, 2, 0x27, (byte) block}, request);
            assertArrayEquals(new byte[]{1, 0, (byte) (size + 2), 0x24, (byte) block},
                    Arrays.copyOf(reply, 5));
            assertEquals(size, reply.length - 5);
            assembledBytes += size;
        }
        assertEquals(assembledBytes, layout.path("assembled_data_bytes").asInt());
    }

    private static void assertChannelNames(JsonNode read, List<byte[]> frames) {
        JsonNode names = read.path("observed_ascii_locations");
        assertEquals(12, names.size());
        assertEquals(8, read.path("length_bytes").asInt());
        for (JsonNode name : names) {
            int block = Integer.parseInt(name.path("block_hex").asText(), 16);
            int dataOffset = Integer.parseInt(name.path("offset_hex").asText(), 16);
            byte[] reply = payload(frames, 74 + 2 * block);
            String text = new String(reply, 5 + dataOffset, 8, StandardCharsets.US_ASCII).trim();
            assertEquals(name.path("name").asText(), text);
        }
    }

    private static void assertPresetDirectory(JsonNode read, List<byte[]> frames) {
        JsonNode active = read.path("active_slot");
        assertEquals("0x14", active.path("command").asText());
        assertEquals(0, active.at("/slot_range/0").asInt(-1));
        assertEquals(19, active.at("/slot_range/1").asInt());
        assertEquals(4, active.path("slot_payload_offset").asInt());
        assertEquals(0, payload(frames, 10)[active.path("slot_payload_offset").asInt()]);
        assertEquals("01 00 02 14 13", active.at("/captured_examples/U19/reply_payload_hex").asText());

        JsonNode directory = read.path("read_name_command");
        JsonNode range = directory.path("preset_range");
        int userSlotBias = directory.path("selector_to_user_slot_addend").asInt();
        assertEquals(1, userSlotBias);
        int names = 0;
        for (int index = 11; index < 49; index += 2) {
            byte[] request = payload(frames, index);
            byte[] reply = payload(frames, index + 1);
            assertEquals(0x29, request[3]);
            assertEquals(request[3], reply[3]);
            assertEquals(request[4], reply[4]);
            assertEquals(14, reply.length - 5);
            assertEquals(range.get(0).asInt() + names, Byte.toUnsignedInt(reply[4]));
            assertEquals(names + 1, Byte.toUnsignedInt(reply[4]) + userSlotBias);
            names++;
        }
        assertEquals(range.get(1).asInt() - range.get(0).asInt() + 1, names);
        JsonNode flags = read.path("directory_flags");
        assertEquals(names, flags.path("flag_count").asInt());
        assertEquals(0xFF, flags.path("stored_flag_value").asInt());
        assertEquals(names, payload(frames, 8).length - 4);
    }

    private static void assertPresetBackupLayout(JsonNode parameters) {
        JsonNode backup = parameters.at("/preset_management/editor_bank_transfer/backup");
        assertEquals("00 <id> 04 19 00 00 14", backup.at("/metadata/request_payload_template").asText());
        assertEquals("0x28", backup.at("/configuration/request_command").asText());
        assertEquals("0x28", backup.at("/configuration/reply_command").asText());
        assertEquals(50, backup.at("/configuration/block_data_stride_bytes").asInt());
        JsonNode restore = parameters.at("/preset_management/editor_bank_transfer/restore/configuration");
        assertEquals("0x25", restore.path("command").asText());
        assertEquals(50, restore.path("regular_data_bytes").asInt());
        assertEquals(22, restore.path("final_data_bytes").asInt());

        JsonNode selector = parameters.at("/fir_chunk_read/selector_field/editor_selector_domains");
        assertEquals(0, selector.path("current_configuration").asInt(-1));
        assertEquals(1, selector.at("/user_preset_slots/0").asInt());
        assertEquals(19, selector.at("/user_preset_slots/1").asInt());
        assertEquals("unverified", selector.path("populated_preset_device_readback_status").asText());
    }

    private static void assertLinkMasks(JsonNode read, List<byte[]> frames) {
        JsonNode locations = read.path("channel_locations");
        assertEquals(12, locations.size());
        locations.fields().forEachRemaining(entry -> {
            JsonNode location = entry.getValue();
            int block = Integer.decode(location.path("block_hex").asText());
            int offset = location.path("payload_offset_dec").asInt();
            byte[] reply = payload(frames, 74 + 2 * block);
            int value = Byte.toUnsignedInt(reply[offset]) | (Byte.toUnsignedInt(reply[offset + 1]) << 8);
            assertEquals(Integer.decode(location.path("unlinked_mask_hex_observed").asText()), value, entry.getKey());
        });
    }

    private static void assertLinkAndCopyEditorBehavior(JsonNode parameters) {
        JsonNode link = parameters.at("/linking/write/editor_apply");
        assertEquals("0x2A", link.path("new_member_copy_command").asText());
        assertEquals("0x3B", link.path("changed_mask_command").asText());
        assertEquals("0x12", link.path("connected_completion_command").asText());
        assertEquals("0x22", link.path("after_completion_ack_command").asText());
        assertEquals(4096, link.path("max_projected_fir_taps").asInt());

        JsonNode copy = parameters.at("/copy_channel/write/editor_copy_flow");
        assertEquals("0x01", copy.at("/connected/expected_reply_command").asText());
        assertEquals("0x22", copy.at("/connected/after_positive_reply_command").asText());
        assertEquals(24, copy.at("/offline/input_record/first_absolute_offset").asInt());
        assertEquals(128, copy.at("/offline/input_record/copied_bytes").asInt());
        assertEquals(586, copy.at("/offline/output_record/first_absolute_offset").asInt());
        assertEquals(88, copy.at("/offline/output_record/copied_bytes").asInt());

        JsonNode locations = parameters.at("/linking/read/channel_locations");
        for (int index = 0; index < 12; index++) {
            boolean input = index < 4;
            int groupIndex = input ? index : index - 4;
            String channel = input ? "In" + (char) ('A' + groupIndex) : "Out" + (groupIndex + 1);
            int start = input ? 152 + 138 * groupIndex : 674 + 108 * groupIndex;
            assertEquals(start, locations.path(channel).path("absolute_data_offset").asInt());
        }
    }

    private static void assertNoConflictingLibraryLocations(JsonNode catalog) {
        var errors = new DspLibValidator().validate(catalog).stream()
                .filter(issue -> issue.severity() == ValidationSeverity.ERROR)
                .toList();
        assertTrue(errors.isEmpty(), errors::toString);
    }
}
