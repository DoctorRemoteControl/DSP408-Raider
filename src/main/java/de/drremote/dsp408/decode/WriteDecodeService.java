package de.drremote.dsp408.decode;

import de.drremote.dsp408.model.DspUnitAddress;
import de.drremote.dsp408.dump.DumpByteReaders;
import de.drremote.dsp408.model.SniffedFrame;
import de.drremote.dsp408.parameters.CompactDynamics;
import de.drremote.dsp408.parameters.FilterCatalog;
import de.drremote.dsp408.parameters.MatrixGain;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.TestToneCatalog;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

public final class WriteDecodeService {
    private static final double PEQ_GAIN_MIN_DB = -12.0;
    private static final double PEQ_GAIN_STEP_DB = 0.1;
    private static final double FILTER_FREQ_MIN_HZ = 19.7;
    private static final double FILTER_FREQ_MAX_HZ = 20_160.0;
    private static final double PEQ_Q_MIN = 0.40;
    private static final double PEQ_Q_MAX = 128.0;
    private static final int PEQ_Q_RAW_MAX = 100;

    private final DspLibLookup lib;

    public WriteDecodeService(DspLibLookup lib) {
        this.lib = lib;
    }

    public WriteDecodeResult decode(SniffedFrame frame) {
        return decode(frame, 0);
    }

    public WriteDecodeResult decode(SniffedFrame frame, int compactOutputs) {
        if (frame == null) {
            return unknown("null", "frame is null");
        }
        if (!frame.isWrite()) {
            return unknown(frame.commandHex(), "not a write");
        }

        byte[] payload = frame.payload();
        Integer command = frame.command();
        if (command == null) {
            return unknown("null", "no command");
        }

        if (DspUnitAddress.from(payload, false) < 0 || !frame.checksumOk()
                || u8(payload, 2) != payload.length - 3 || u8(payload, 3) != command) {
            return unknown(frame.commandHex(), "invalid editor request; payload=" + frame.payloadHex());
        }

        boolean firCommand = switch (command) {
            case 0x4B, 0x4C, 0x4E, 0x4F, 0x5B -> true;
            default -> false;
        };
        if (firCommand && (lib.fir408Filters() == null || compactOutputs > 0)) {
            return unknown(frame.commandHex(), "command requires the FIR408 field library");
        }

        ParameterKind scalar=switch(command) {
            case 0x34 -> ParameterKind.GAIN;
            case 0x35 -> ParameterKind.MUTE;
            case 0x38 -> ParameterKind.DELAY;
            default -> null;
        };
        if (scalar != null) {
            return decodeScalar(frame, payload, scalar, compactOutputs);
        }

        var dynamics = CompactDynamics.forCommand(command);
        if (compactOutputs > 0 && dynamics != null) {
            return decodeCompactDynamics(frame, payload, compactOutputs, dynamics);
        }

        return switch (command) {
            case 0x15, 0x29, 0x49 -> decodeV0104EditorRequest(frame, payload, command);
            case 0x2A, 0x3B -> decodeChannelGroupRequest(frame, payload, command, compactOutputs);
            case 0x3C -> compactOutputs > 0 ? decodeCompactPeqBypass(frame, payload, compactOutputs)
                    : decodeV0104EditorRequest(frame, payload, command);
            case 0x20 -> decodeRecallPreset(payload, frame);
            case 0x21 -> decodeStorePresetSlot(payload, frame);
            case 0x26 -> decodeStorePresetName(payload, frame);
            case 0x30 -> decodeCompressor(payload, frame);
            case 0x31, 0x32 -> decodeCrossoverRawView(payload, frame, command, compactOutputs);
            case 0x33 -> decodePeqRawView(payload, frame, compactOutputs);
            case 0x36 -> decodePhase(payload, frame);
            case 0x39 -> decodeTestTone(payload, frame, compactOutputs);
            case 0x3A -> decodeMatrixRouting(payload, frame, compactOutputs);
            case 0x3D -> decodeChannelName(payload, frame);
            case 0x3E -> decodeGate(payload, frame.commandHex());
            case 0x3F -> decodeLimiter(payload, frame);
            case 0x41 -> decodeMatrixGain(payload, frame, compactOutputs);
            case 0x48 -> decodeGeqInput(payload, frame.commandHex());
            case 0x4B -> decodeFirGenerator(payload, frame.commandHex());
            case 0x4C -> decodeFirProcessingMode(payload, frame.commandHex());
            case 0x4E -> decodeExternalFirChunk(payload, frame.commandHex());
            case 0x4F -> decodeInputFirBypass(payload, frame);
            case 0x5B -> decodeExternalFirName(payload, frame.commandHex());
            default -> unknown(frame.commandHex(), "payload=" + frame.payloadHex());
        };
    }

    private WriteDecodeResult decodeScalar(SniffedFrame frame, byte[] payload, ParameterKind kind, int compactOutputs) {
        String command = frame.commandHex();
        boolean compact = compactOutputs == 4 || compactOutputs == 6;
        int expectedLength = 5 + kind.width();
        if (payload.length != expectedLength || u8(payload, 2) != expectedLength - 3) {
            return unknown(command, "invalid " + kind.label() + " payload length; payload=" + frame.payloadHex());
        }
        if (compact && !isDsp408V0104()) {
            return unknown(command, "compact scalar decoding requires the DSP408 V0104 field library");
        }
        if (isDsp408V0104() && !validRequest(frame, payload, expectedLength)) {
            return unknown(command, "invalid V0104 " + kind.label() + " request; payload=" + frame.payloadHex());
        }
        int selector = u8(payload, 4);
        int raw = kind.width() == 1 ? u8(payload, 5) : u16le(payload, 5);
        if (selector > (compact ? compactOutputs + 1 : 11) || raw > kind.rawMaximum()) {
            return unknown(command, "invalid " + kind.label() + " channel=" + selector + " raw=" + raw);
        }
        String channel = lib.channelName(compact && selector >= 2 ? selector + 2 : selector);
        String field = kind.name().toLowerCase(Locale.ROOT);
        String path = compact ? "$.parameters.compact_channel_settings.write." + field : "$.parameters." + field + ".write";
        return switch (kind) {
            case GAIN -> decodeGain(command, path, channel, raw);
            case MUTE -> decodeMute(command, path, channel, raw);
            case DELAY -> decodeDelay(command, path, channel, raw);
        };
    }

    private WriteDecodeResult decodeV0104EditorRequest(SniffedFrame frame, byte[] payload, int command) {
        String commandHex = frame.commandHex();
        if (!isDsp408V0104()) {
            return unknown(commandHex, "editor request layout requires the DSP408 V0104 library");
        }
        int expectedLength = command == 0x15 || command == 0x29 ? 5 : 6;
        if (!validRequest(frame, payload, expectedLength)) {
            return unknown(commandHex, "invalid V0104 editor request; payload=" + frame.payloadHex());
        }
        int selector = u8(payload, 4);
        return switch (command) {
            case 0x15 -> decodeDelayDisplayUnit(commandHex, selector);
            case 0x29 -> decodePresetDirectoryRequest(commandHex, selector);
            case 0x3C, 0x49 -> decodeGlobalBypass(commandHex, selector, u8(payload, 5), command == 0x49);
            default -> unknown(commandHex, "unsupported V0104 editor request");
        };
    }

    private WriteDecodeResult decodeChannelGroupRequest(SniffedFrame frame, byte[] payload, int command, int compactOutputs) {
        String commandHex = frame.commandHex();
        String version = lib.root().at("/device/protocol_version_observed").asText();
        boolean fir = compactOutputs == 0 && ("FIR408 V0113P".equals(version) || "FIR408 V0115P".equals(version));
        if (!isDsp408V0104() && !fir) {
            return unknown(commandHex, "channel copy and link requests require a DSP408 V0104 or FIR408 field library");
        }
        if (!validRequest(frame, payload, 6)) {
            return unknown(commandHex, "invalid channel copy or link request; payload=" + frame.payloadHex());
        }
        int channel = u8(payload, 4);
        int value = u8(payload, 5);
        return command == 0x2A ? decodeCopyChannel(commandHex, channel, value) : decodeLinkMask(commandHex, channel, value);
    }

    private WriteDecodeResult decodeDelayDisplayUnit(String commandHex, int selector) {
        String path = "$.parameters.delay.write.unit_selector";
        String unit = selectorLabel(path, "value_mapping", selector);
        if (unit == null) {
            return unknown(commandHex, "invalid delay display unit selector=" + selector);
        }
        return match(commandHex, path, "Delay display unit",
                List.of("unit    = " + unit, "raw     = " + selector));
    }

    private WriteDecodeResult decodePresetDirectoryRequest(String commandHex, int index) {
        String path = "$.parameters.preset_management.read.read_name_command";
        var descriptor = lib.root().at(pointerOf(path));
        var range = descriptor.path("preset_range");
        if (index < range.path(0).asInt(0) || index > range.path(1).asInt(19)) {
            return unknown(commandHex, "invalid preset directory index=" + index);
        }
        int indexBase = descriptor.path("user_slot_index_base").asInt(0);
        return match(commandHex, path, "Read preset directory name",
                List.of("slot     = " + userPresetName(index, indexBase),
                        "slot_raw = 0x%02X".formatted(index)));
    }

    private WriteDecodeResult decodeCopyChannel(String commandHex, int source, int target) {
        if (source > 11 || target > 11 || source == target || (source < 4) != (target < 4)) {
            return unknown(commandHex, "unsupported copy source=" + source + " target=" + target);
        }
        String from = lib.channelName(source);
        String to = lib.channelName(target);
        return match(commandHex, "$.parameters.copy_channel.write",
                "Copy channel " + from + " -> " + to,
                List.of("source = " + from, "target = " + to));
    }

    private WriteDecodeResult decodeLinkMask(String commandHex, int channel, int mask) {
        boolean input = channel < 4;
        int groupStart = input ? 0 : 4;
        int groupSize = input ? 4 : 8;
        if (channel > 11 || (mask >>> groupSize) != 0) {
            return unknown(commandHex, "invalid link channel=" + channel + " mask=0x%02X".formatted(mask));
        }
        List<String> linked = new ArrayList<>();
        for (int bit = 0; bit < groupSize; bit++) {
            if ((mask & (1 << bit)) != 0) {
                linked.add(lib.channelName(groupStart + bit));
            }
        }

        String name = lib.channelName(channel);
        return match(commandHex, "$.parameters.linking.write", "Link mask " + name,
                List.of("channel = " + name,
                        "mask    = 0x%02X".formatted(mask),
                        "linked = " + (linked.isEmpty() ? "none" : String.join(" + ", linked))));
    }

    private WriteDecodeResult decodeGlobalBypass(String commandHex, int channel, int raw, boolean geq) {
        String path;
        if (geq) {
            path = "$.parameters.geq_input.write.bypass";
        } else if (channel < 4) {
            path = "$.parameters.peq_input.write.global_bypass";
        } else {
            path = "$.parameters.peq_output.write.global_bypass";
        }
        var range = lib.root().at(pointerOf(path)).path("channel_index_range");
        int lastChannel = geq || channel < 4 ? 3 : 11;
        String state = selectorLabel(path, "state_mapping", raw);
        if (channel < range.path(0).asInt(0) || channel > Math.min(lastChannel, range.path(1).asInt(lastChannel))
                || state == null) {
            return unknown(commandHex, "invalid global bypass channel=" + channel + " raw=" + raw);
        }
        String name = lib.channelName(channel);
        return match(commandHex, path, "Global " + (geq ? "GEQ" : "PEQ") + " bypass " + name,
                List.of("channel = " + name, "state   = " + state, "raw     = " + raw));
    }

    private boolean isDsp408V0104() {
        return "DSP408 V0104".equals(lib.root().at("/device/protocol_version_observed").asText());
    }

    private static boolean validRequest(SniffedFrame frame, byte[] payload, int expectedLength) {
        return frame.checksumOk() && payload.length == expectedLength && u8(payload, 0) == 0
                && u8(payload, 2) == expectedLength - 3 && u8(payload, 3) == frame.command();
    }

    private String selectorLabel(String path, String mapping, int selector) {
        return lib.root().at(pointerOf(path)).path(mapping).path("0x%02X".formatted(selector)).asText(null);
    }

    private static String userPresetName(int index, int indexBase) {
        return String.format(Locale.ROOT, "U%02d", index - indexBase + 1);
    }

    private WriteDecodeResult decodeRecallPreset(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        if (payload.length != 5) return unknown(commandHex, "invalid recall preset length");
        int slot = u8(payload, 4);
        if (!lib.hasPresetSlot(slot)) return unknown(commandHex, "invalid preset recall selector=" + slot);

        return match(commandHex, "$.parameters.preset_management.write.load",
                "Recall preset",
                List.of(
                        "slot     = " + lib.presetSlot(slot),
                        "slot_raw = 0x%02X".formatted(slot)
                ));
    }

    private WriteDecodeResult decodeStorePresetSlot(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        if (payload.length != 5) return unknown(commandHex, "invalid store preset slot length");
        int slot = u8(payload, 4);
        if (slot == 0 || !lib.hasPresetSlot(slot)) return unknown(commandHex, "invalid preset store selector=" + slot);
        String path = "$.parameters.preset_management.write.store_slot";
        String name = lib.presetSlot(slot);
        return match(commandHex, path, "Store preset slot",
                List.of("slot     = " + name, "slot_raw = 0x%02X".formatted(slot)));
    }

    private WriteDecodeResult decodeStorePresetName(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        if (isDsp408V0104() && !validRequest(frame, payload, 18)) {
            return unknown(commandHex, "invalid V0104 preset name write; payload=" + frame.payloadHex());
        }
        if (payload.length != 18) return unknown(commandHex, "invalid store preset name length");
        String name = asciiZeroTrim(payload, 4, 14).stripTrailing();

        return match(commandHex, "$.parameters.preset_management.write.store_name",
                "Store preset name",
                List.of(
                        "name = " + name
                ));
    }

    private WriteDecodeResult decodeFirGenerator(byte[] payload, String commandHex) {
        if (payload.length != 13) return unknown(commandHex, "invalid FIR generator length");
        int channel = u8(payload, 4);
        int typeRaw = u8(payload, 5);
        int windowRaw = u8(payload, 6);
        int highPassRaw = u16le(payload, 7);
        int lowPassRaw = u16le(payload, 9);
        int tapsRaw = u16le(payload, 11);
        if (channel < 4 || channel > 11 || typeRaw > 4 || windowRaw > 10
                || highPassRaw > 300 || lowPassRaw > 300 || tapsRaw > 24) {
            return unknown(commandHex, "FIR generator field outside editor range");
        }
        int taps = 256 + (tapsRaw * 32);

        return match(commandHex, "$.parameters.fir_generator.write",
                "FIR generator " + lib.channelName(channel),
                List.of(
                        "channel      = " + lib.channelName(channel),
                        "type_raw     = 0x%02X -> %s".formatted(typeRaw, firTypeName(typeRaw)),
                        "window_raw   = 0x%02X -> %s".formatted(windowRaw, firWindowName(windowRaw)),
                        "highpass     = " + filterFrequencyText(highPassRaw, false) + " (raw " + highPassRaw + ")",
                        "lowpass      = " + filterFrequencyText(lowPassRaw, false) + " (raw " + lowPassRaw + ")",
                        "taps         = " + taps + " (raw " + tapsRaw + ")"
                ));
    }

    private WriteDecodeResult decodeExternalFirChunk(byte[] payload, String commandHex) {
        if (payload.length < 8) return unknown(commandHex, "invalid External FIR chunk length");
        int selector = u8(payload, 4);
        int chunkIndex = u8(payload, 5);
        int tapCount = u16le(payload, 6);
        int dataBytes = payload.length - 8;
        int remaining = tapCount - chunkIndex * 12;
        if (selector > 11 || tapCount > 1024 || remaining <= 0 || dataBytes != 4 * Math.min(12, remaining)) {
            return unknown(commandHex, "invalid FIR coefficient selector, total or fragment");
        }
        String firstFloat = formatFloat(f32be(payload, 8));

        return match(commandHex, "$.parameters.external_fir_upload.write",
                "External FIR chunk",
                List.of(
                        "selector    = " + selector,
                        "chunk_index = " + chunkIndex,
                        "tap_count   = " + tapCount,
                        "data_bytes  = " + dataBytes,
                        "first_f32be = " + firstFloat,
                        "data_prefix = " + hexBytes(payload, 8, Math.min(16, dataBytes))
                ));
    }

    private WriteDecodeResult decodeInputFirBypass(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        if (!frame.checksumOk() || payload.length != 6 || u8(payload, 2) != 3) {
            return unknown(commandHex, "invalid FIR input bypass frame");
        }
        int selector = u8(payload, 4);
        int value = u8(payload, 5);
        String path = "$.parameters.external_fir_upload.input_state.write";
        var state = lib.root().at(pointerOf(path) + "/bypass_values").path(Integer.toString(value));
        if (selector > 3 || value > 1 || !state.isTextual()) {
            return unknown(commandHex, "invalid FIR input bypass selector=" + selector + " raw=" + value);
        }
        return match(commandHex, path, "FIR input bypass " + lib.inputName(selector),
                List.of("state    = " + state.asText() + " (raw " + value + ")"));
    }

    private WriteDecodeResult decodeExternalFirName(byte[] payload, String commandHex) {
        if (payload.length != 13) return unknown(commandHex, "invalid External FIR name length");
        int selector = u8(payload, 4);
        if (selector > 11) return unknown(commandHex, "invalid FIR name selector");
        String name = asciiZeroTrim(payload, 5, 8);

        return match(commandHex, "$.parameters.external_fir_upload.write",
                "External FIR name",
                List.of(
                        "selector = " + selector,
                        "name     = " + name
                ));
    }

    private WriteDecodeResult decodeFirProcessingMode(byte[] payload, String commandHex) {
        if (payload.length != 6) return unknown(commandHex, "invalid FIR processing mode length");
        int channel = u8(payload, 4);
        int mode = u8(payload, 5);
        if (channel < 4 || channel > 11 || mode > 1) return unknown(commandHex, "invalid FIR mode or output");
        String modeName = mode == 0 ? "IIR" : "FIR";

        return match(commandHex, "$.parameters.fir_processing_mode.write",
                "FIR mode " + lib.channelName(channel),
                List.of(
                        "channel = " + lib.channelName(channel),
                        "mode    = " + modeName,
                        "raw     = " + mode
                ));
    }

    private WriteDecodeResult decodeMute(String commandHex, String path, String channel, int state) {
        return match(commandHex, path, "Mute " + channel,
                List.of(
                        "channel = " + channel,
                        "state   = " + (state == 0 ? "unmute" : "mute"),
                        "raw     = " + state
                ));
    }

    private WriteDecodeResult decodePhase(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        boolean ordinary = isDsp408V0104();
        if (ordinary && !validRequest(frame, payload, 6)) {
            return unknown(commandHex, "invalid V0104 phase request; payload=" + frame.payloadHex());
        }
        if (payload.length != 6) return unknown(commandHex, "invalid phase length");
        int channel = u8(payload, 4);
        int state = u8(payload, 5);
        if (ordinary && (channel > 11 || state > 1)) {
            return unknown(commandHex, "invalid V0104 phase channel=" + channel + " raw=" + state
                    + "; payload=" + frame.payloadHex());
        }
        return match(commandHex, "$.parameters.phase.write",
                "Phase " + lib.channelName(channel),
                List.of(
                        "channel = " + lib.channelName(channel),
                        "state   = " + (state == 0 ? "0" : "180"),
                        "raw     = " + state
                ));
    }

    private WriteDecodeResult decodeDelay(String commandHex, String path, String channel, int raw) {
        double ms = ParameterKind.DELAY.rawToValue(raw);

        return match(commandHex, path, "Delay " + channel,
                List.of(
                        "channel = " + channel,
                        "raw     = " + raw,
                        "ms      = " + format1(ms)
                ));
    }

    private WriteDecodeResult decodeTestTone(byte[] payload, SniffedFrame frame, int compactOutputs) {
        String commandHex = frame.commandHex();
        boolean compact = compactOutputs == 4 || compactOutputs == 6;
        if (compact && !isDsp408V0104()) {
            return unknown(commandHex, "compact test-tone decoding requires the ordinary DSP field library");
        }
        if (payload.length < 6) {
            return unknown(commandHex, "invalid test tone payload length; payload=" + frame.payloadHex());
        }
        int source = u8(payload, 4);
        int frequency = u8(payload, 5);
        if (isDsp408V0104() && (!validRequest(frame, payload, 6)
                || source > TestToneCatalog.SOURCE_MAX || frequency > TestToneCatalog.SINE_SELECTOR_MAX)) {
            return unknown(commandHex, "invalid V0104 test tone request; payload=" + frame.payloadHex());
        }

        return match(commandHex, compact ? "$.parameters.compact_classic_test_tone.write"
                : "$.parameters.test_tone_generator.write", "Test tone",
                List.of(
                        "source      = " + lib.testToneSource(source),
                        "source_raw  = " + source,
                        "freq_sel    = " + lib.testToneFrequency(frequency),
                        "freq_raw    = " + frequency
                ));
    }

    private WriteDecodeResult decodeChannelName(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        if (isDsp408V0104() && (!validRequest(frame, payload, 13) || u8(payload, 4) > 11)) {
            return unknown(commandHex, "invalid V0104 channel-name request; payload=" + frame.payloadHex());
        }
        if (payload.length != 13) return unknown(commandHex, "invalid channel name length");
        int channel = u8(payload, 4);
        String name = asciiZeroTrim(payload, 5, 8);

        return match(commandHex, "$.parameters.channel_names.write",
                "Channel name " + lib.channelName(channel),
                List.of(
                        "channel = " + lib.channelName(channel),
                        "name    = " + name
                ));
    }

    private WriteDecodeResult decodeMatrixRouting(byte[] payload, SniffedFrame frame, int compactOutputs) {
        String commandHex = frame.commandHex();
        boolean ordinary = isDsp408V0104();
        boolean compact = compactOutputs > 0;
        if (compact && !ordinary) {
            return unknown(commandHex, "compact matrix decoding requires the DSP408 V0104 field library");
        }
        if (ordinary && !validRequest(frame, payload, 6)) {
            return unknown(commandHex, "invalid V0104 matrix routing request; payload=" + frame.payloadHex());
        }
        // Preserve the historical zero-padded route variant accepted by this decoder.
        boolean padded = !ordinary && payload.length == 7 && payload[6] == 0;
        if (payload.length != 6 && !padded) return unknown(commandHex, "invalid matrix routing length");
        int output = u8(payload, 4);
        int mask = u8(payload, 5);
        if (mask > (compact ? 3 : 15) || !validMatrixOutput(output, compactOutputs)) {
            return unknown(commandHex, "invalid matrix routing output=" + output
                    + " mask=0x%02X; payload=".formatted(mask) + frame.payloadHex());
        }
        String inputs = lib.inputNamesFromMask(mask);
        String name = lib.outputName(compact ? output + 2 : output);
        String path = compact ? "$.parameters.compact_matrix.write.routing" : "$.parameters.matrix_routing.write";

        return match(commandHex, path,
                "Matrix routing " + name,
                List.of(
                        "output     = " + name,
                        "input_mask = 0x%02X".formatted(mask),
                        "inputs     = " + inputs
                ));
    }

    private WriteDecodeResult decodeGeqInput(byte[] payload, String commandHex) {
        if (payload.length != 8) return unknown(commandHex, "invalid geq length");
        int input = u8(payload, 4);
        int band = u8(payload, 5);
        int raw = u16le(payload, 6);
        double db = (raw / 10.0) - 12.0;

        return match(commandHex, "$.parameters.geq_input.write",
                "GEQ " + lib.inputName(input) + " / " + lib.geqBandName(band),
                List.of(
                        "channel = " + lib.inputName(input),
                        "band    = " + lib.geqBandName(band) + " (#" + band + ")",
                        "raw     = " + raw,
                        "db      = " + format1(db)
                ));
    }

    private WriteDecodeResult decodeCompactDynamics(SniffedFrame frame, byte[] payload, int outputs, CompactDynamics kind) {
        String command = frame.commandHex();
        String invalid = "invalid compact " + kind.label() + " request; payload=" + frame.payloadHex();
        if (!isDsp408V0104() || !validRequest(frame, payload, 5 + 2 * kind.fields().size())) {
            return unknown(command, invalid);
        }
        int selector = u8(payload, 4);
        if (selector < kind.firstSelector() || selector >= kind.firstSelector() + kind.count(outputs)) {
            return unknown(command, invalid);
        }
        String name = kind == CompactDynamics.GATE ? lib.inputName(selector) : lib.outputName(selector + 2);
        List<String> details = new ArrayList<>();
        details.add("channel       = " + name);
        var ratios = lib.root().at("/enums/compressor_ratios");
        int offset = 5;
        OptionalInt bypass = OptionalInt.empty();
        for (var field : kind.fields()) {
            int raw = u16le(payload, offset);
            if (!field.accepts(raw)) return unknown(command, invalid);
            details.add("%-13s = %d -> %s".formatted(field.label() + "_raw", raw, field.describe(raw, ratios)));
            if (field == kind.bypassField()) bypass = OptionalInt.of(raw);
            offset += 2;
        }
        details.add("bypass        = " + kind.bypass(bypass));
        return match(command, kind.catalogPath(), kind.label() + " " + name, details);
    }

    private WriteDecodeResult decodeGate(byte[] payload, String commandHex) {
        if (payload.length != 13) return unknown(commandHex, "invalid gate length");
        int input = u8(payload, 4);
        int attack = u16le(payload, 5);
        int release = u16le(payload, 7);
        int hold = u16le(payload, 9);
        int threshold = u16le(payload, 11);

        return match(commandHex, "$.parameters.gate.write",
                "Gate " + lib.inputName(input),
                List.of(
                        "channel       = " + lib.inputName(input),
                        "attack_raw    = " + attack + " -> " + (attack + 1) + " ms",
                        "release_raw   = " + release + " -> " + (release + 1) + " ms",
                        "hold_raw      = " + hold + " -> " + (hold + 1) + " ms",
                        "threshold_raw = " + threshold + " -> " + format1((threshold / 2.0) - 90.0) + " dB"
                ));
    }

    private WriteDecodeResult decodeCompressor(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        boolean ordinary = "DSP408 V0104".equals(lib.root().at("/device/protocol_version_observed").asText());
        if (!frame.checksumOk() || payload.length < 15 || (ordinary && payload.length != 15)
                || u8(payload, 0) != 0 || u8(payload, 2) != payload.length - 3) {
            return unknown(commandHex, "invalid compressor frame: " + frame.payloadHex());
        }

        int channel = u8(payload, 4);
        if (!ordinary && channel <= 0x03 && payload.length >= 19) {
            return decodeInputCompressor(payload, commandHex);
        }
        if (channel < 0x04 || channel > 0x0B) {
            return unknown(commandHex, "invalid compressor output selector=" + channel);
        }
        return decodeOutputCompressor(payload, commandHex, ordinary);
    }

    private WriteDecodeResult decodeOutputCompressor(byte[] payload, String commandHex, boolean ordinary) {
        int output = u8(payload, 4);
        int ratio = u16le(payload, 5);
        int attack = u16le(payload, 7);
        int release = u16le(payload, 9);
        int knee = u16le(payload, 11);
        int threshold = u16le(payload, 13);
        String kneeDisplay = ordinary && knee > 12 ? " (outside editor range)" : " -> " + knee + " dB";
        List<String> details = new ArrayList<>(List.of(
                "channel       = " + lib.outputName(output),
                "ratio_raw     = " + ratio + " -> " + lib.compressorRatio(ratio),
                "attack_raw    = " + attack + " -> " + (attack + 1) + " ms",
                "release_raw   = " + release + " -> " + (release + 1) + " ms",
                "knee_raw      = " + knee + kneeDisplay,
                "threshold_raw = " + threshold + " -> " + format1((threshold / 2.0) - 90.0) + " dB"
        ));
        if (payload.length > 15) {
            details.add("extra_tail    = " + hexBytes(payload, 15, payload.length - 15));
        }

        return match(commandHex, "$.parameters.compressor.write",
                "Compressor " + lib.outputName(output),
                details);
    }

    private WriteDecodeResult decodeInputCompressor(byte[] payload, String commandHex) {
        int input = u8(payload, 4);
        int ratio = u16le(payload, 5);
        int attack = u16le(payload, 7);
        int release = u16le(payload, 9);
        int knee = u16le(payload, 11);
        int threshold = u16le(payload, 13);
        int frequency = u16le(payload, 15);
        int typeContext = u8(payload, 17);
        int type = u8(payload, 18);

        return match(commandHex, "$.parameters.input_compressor.write",
                "Input compressor " + lib.inputName(input),
                List.of(
                        "channel       = " + lib.inputName(input),
                        "ratio_raw     = " + ratio + " -> " + lib.compressorRatio(ratio),
                        "attack_raw    = " + attack + " -> " + (attack + 1) + " ms",
                        "release_raw   = " + release + " -> " + (release + 1) + " ms",
                        "knee_raw      = " + knee + " -> " + knee + " dB",
                        "threshold_raw = " + threshold + " -> " + format1((threshold / 2.0) - 90.0) + " dB",
                        "frequency     = " + filterFrequencyText(frequency, false) + " (raw " + frequency + ")",
                        "type_raw      = " + type + " -> " + lib.inputCompressorType(type),
                        "type_context  = 0x%02X".formatted(typeContext)
                ));
    }

    private WriteDecodeResult decodeLimiter(byte[] payload, SniffedFrame frame) {
        String commandHex = frame.commandHex();
        boolean ordinary = "DSP408 V0104".equals(lib.root().at("/device/protocol_version_observed").asText());
        if (!frame.checksumOk() || (ordinary ? payload.length != 13 : payload.length < 15)
                || u8(payload, 2) != payload.length - 3) {
            return unknown(commandHex, "invalid limiter frame: " + frame.payloadHex());
        }
        int output = u8(payload, 4);
        if (ordinary && (output < 4 || output > 11)) {
            return unknown(commandHex, "invalid limiter output selector=" + output);
        }
        int attackOffset = ordinary ? 5 : 7;
        int attack = u16le(payload, attackOffset);
        int release = u16le(payload, attackOffset + 2);
        int knee = u16le(payload, attackOffset + 4);
        int threshold = u16le(payload, attackOffset + 6);
        String kneeDisplay = knee > 12 ? " (outside editor range)" : " -> " + knee + " dB";
        List<String> details = new ArrayList<>();
        details.add("channel       = " + lib.outputName(output));
        if (!ordinary) {
            int ratio = u16le(payload, 5);
            details.add("ratio_raw     = " + ratio + " -> " + lib.compressorRatio(ratio));
        }
        details.addAll(List.of(
                "attack_raw    = " + attack + " -> " + (attack + 1) + " ms",
                "release_raw   = " + release + " -> " + (release + 1) + " ms",
                "knee_raw      = " + knee + kneeDisplay,
                "threshold_raw = " + threshold + " -> " + format1((threshold / 2.0) - 90.0) + " dB"
        ));
        if (payload.length > 15) {
            details.add("extra_tail    = " + hexBytes(payload, 15, payload.length - 15));
        }

        return match(commandHex, "$.parameters.limiter.write",
                "Limiter " + lib.outputName(output),
                details);
    }

    private WriteDecodeResult decodeGain(String commandHex, String path, String channel, int raw) {
        double db = lib.gainDb(raw);

        return match(commandHex, path, "Gain " + channel,
                List.of(
                        "channel = " + channel,
                        "gain    = " + format1(db) + " dB (raw " + raw + ")",
                        "model   = piecewise gain mapping from DspLib anchors"
                ));
    }

    private WriteDecodeResult decodeMatrixGain(byte[] payload, SniffedFrame frame, int compactOutputs) {
        String commandHex = frame.commandHex();
        boolean ordinary = isDsp408V0104();
        boolean compact = compactOutputs > 0;
        if (compact && !ordinary) {
            return unknown(commandHex, "compact matrix decoding requires the DSP408 V0104 field library");
        }
        if (ordinary && !validRequest(frame, payload, 8)) {
            return unknown(commandHex, "invalid V0104 matrix gain request; payload=" + frame.payloadHex());
        }
        if (payload.length != 8) return unknown(commandHex, "invalid matrix gain length");
        int output = u8(payload, 4);
        int input = u8(payload, 5);
        int raw = u16le(payload, 6);
        if (!MatrixGain.validRaw(raw) || (ordinary && (!validMatrixOutput(output, compactOutputs)
                || input >= (compact ? 2 : 4)))) {
            return unknown(commandHex, "invalid matrix gain output=" + output + " input=" + input
                    + " raw=" + raw + "; payload=" + frame.payloadHex());
        }
        double db = lib.matrixCrosspointGainDb(raw);
        String name = lib.outputName(compact ? output + 2 : output);
        String path = compact ? "$.parameters.compact_matrix.write.gain" : "$.parameters.matrix_crosspoint_gain.write";

        return match(commandHex, path,
                "Matrix gain " + name + " <- " + lib.inputName(input),
                List.of(
                        "output  = " + name,
                        "input   = " + lib.inputName(input),
                        "gain    = " + format1(db) + " dB (raw " + raw + ")",
                        "model   = piecewise gain mapping from observed matrix anchors"
                ));
    }

    private static boolean validMatrixOutput(int selector, int compactOutputs) {
        return compactOutputs > 0 ? selector >= 2 && selector < compactOutputs + 2 : selector >= 4 && selector <= 11;
    }

    private WriteDecodeResult decodeCompactPeqBypass(SniffedFrame frame, byte[] payload, int outputs) {
        String command = frame.commandHex();
        if (!isDsp408V0104() || !validRequest(frame, payload, 6)
                || u8(payload, 4) > outputs + 1 || u8(payload, 5) > 1) {
            return unknown(command, "invalid compact global PEQ bypass request; payload=" + frame.payloadHex());
        }
        int selector = u8(payload, 4);
        int state = u8(payload, 5);
        String channel = lib.channelName(selector < 2 ? selector : selector + 2);
        return match(command, "$.parameters.compact_peq.write.global_bypass", "Global PEQ bypass " + channel,
                List.of("channel = " + channel, "state   = " + (state == 0 ? "enabled" : "bypassed"),
                        "raw     = " + state));
    }

    private WriteDecodeResult decodePeqRawView(byte[] payload, SniffedFrame frame, int compactOutputs) {
        String commandHex = frame.commandHex();
        boolean ordinary = isDsp408V0104();
        boolean compact = compactOutputs > 0;
        if (compact && !ordinary) {
            return unknown(commandHex, "compact PEQ decoding requires the DSP408 V0104 field library");
        }
        if (ordinary && !validRequest(frame, payload, 13)) {
            return unknown(commandHex, "invalid V0104 PEQ request; payload=" + frame.payloadHex());
        }
        if (payload.length != 13) return unknown(commandHex, "invalid peq length");
        int channel = u8(payload, 4);
        int band = u8(payload, 5);
        int gainRaw = u16le(payload, 6);
        int frequencyRaw = u16le(payload, 8);
        int qRaw = u8(payload, 10);
        int typeRaw = u8(payload, 11);
        int tailRaw = u8(payload, 12);
        boolean inputChannel = channel < (compact ? 2 : 4);
        int lastChannel = compact ? compactOutputs + 1 : 11;
        if (ordinary && (channel > lastChannel || band >= (inputChannel ? 8 : 9) || gainRaw > 240
                || frequencyRaw > FilterCatalog.FREQUENCY_RAW_MAX || qRaw > PEQ_Q_RAW_MAX || typeRaw > 8 || tailRaw > 1)) {
            return unknown(commandHex, "V0104 PEQ field outside editor range; payload=" + frame.payloadHex());
        }
        double gainDb = peqGainDb(gainRaw);
        var fir408Filters = lib.fir408Filters();
        boolean nominalQ = ordinary || (fir408Filters != null && fir408Filters.hasQModel());
        double qValue = nominalQ ? FilterCatalog.nominalPeqQ(qRaw)
                : expMap(qRaw, 0, PEQ_Q_RAW_MAX, PEQ_Q_MIN, PEQ_Q_MAX);

        String path = compact ? "$.parameters.compact_peq.write.band"
                : inputChannel ? "$.parameters.peq_input.write" : "$.parameters.peq_output.write";
        String who = compact ? lib.channelName(inputChannel ? channel : channel + 2)
                : inputChannel ? lib.inputName(channel) : lib.outputName(channel);

        return match(commandHex, path,
                "PEQ " + who + " / band " + (band + 1),
                List.of(
                        "channel   = " + who,
                        "band      = " + (band + 1),
                        "gain      = " + format1(gainDb) + " dB (raw " + gainRaw + ")",
                        "freq      = " + filterFrequencyText(frequencyRaw, ordinary) + " (raw " + frequencyRaw + ")",
                        qField(qValue, qRaw),
                        "type_raw  = " + typeRaw + " -> " + lib.peqType(typeRaw),
                        "bypass    = " + (tailRaw != 0 ? "on" : "off") + " (raw " + tailRaw + ")"
                ));
    }

    private WriteDecodeResult decodeCrossoverRawView(byte[] payload, SniffedFrame frame, int command, int compactOutputs) {
        String commandHex = frame.commandHex();
        boolean compact = compactOutputs == 4 || compactOutputs == 6;
        boolean ordinary = isDsp408V0104();
        if (compact && !ordinary) {
            return unknown(commandHex, "compact crossover decoding requires the DSP408 V0104 field library");
        }
        var fir408Filters = lib.fir408Filters();
        boolean fir = fir408Filters != null;
        boolean hasQ = payload.length == 9;
        if (ordinary) {
            if (!validRequest(frame, payload, 8)) {
                return unknown(commandHex, "invalid V0104 crossover request; payload=" + frame.payloadHex());
            }
        } else if ((payload.length != 8 && !hasQ) || u8(payload, 2) != payload.length - 3) {
            return unknown(commandHex, "invalid crossover length");
        } else if (fir && !validRequest(frame, payload, payload.length)) {
            return unknown(commandHex, "invalid FIR408 crossover request; payload=" + frame.payloadHex());
        }
        int channel = u8(payload, 4);
        int valueRaw = u16le(payload, 5);
        int modeRaw = u8(payload, 7);
        int qRaw = hasQ ? u8(payload, 8) : -1;
        int lastChannel = compact ? 1 + compactOutputs : 11;
        if ((ordinary || fir) && (channel > lastChannel || valueRaw > FilterCatalog.FREQUENCY_RAW_MAX
                || modeRaw > FilterCatalog.CROSSOVER_MODE_RAW_MAX || qRaw > PEQ_Q_RAW_MAX)) {
            return unknown(commandHex, "crossover field outside editor model; payload=" + frame.payloadHex());
        }
        boolean inputChannel = channel < (compact ? 2 : 4);
        if (fir && inputChannel) {
            return unknown(commandHex, "FIR408 crossover support is verified for outputs; payload=" + frame.payloadHex());
        }

        String which = command == 0x31 ? "LowPass" : "HighPass";
        String channelName = lib.channelName(compact && !inputChannel ? channel + 2 : channel);
        List<String> details = new ArrayList<>();
        details.add("channel   = " + channelName);
        details.add("freq      = " + filterFrequencyText(valueRaw, ordinary) + " (raw " + valueRaw + ")");
        details.addAll(decodeCrossoverMode(which, inputChannel, modeRaw));

        String path = "$.parameters.crossover.write";
        if (compact) {
            path = "$.parameters.crossover.compact_layout.write";
        } else if (ordinary || fir) {
            path += command == 0x31 ? ".low_pass" : ".high_pass";
        }
        if (fir) {
            if (hasQ) {
                details.add(qField(fir408Filters.q(qRaw), qRaw));
            } else {
                path += ".legacy_short_form_warning";
                details.add("warning   = short FIR408 write with missing Q context; can change stored Q");
            }
        }
        return match(commandHex, path, which + " " + channelName, details);
    }

    private WriteDecodeResult match(String commandHex, String path, String headline, List<String> details) {
        return new WriteDecodeResult(
                true,
                commandHex,
                path,
                lib.statusAt(pointerOf(path)),
                headline,
                details
        );
    }

    private WriteDecodeResult unknown(String commandHex, String text) {
        return new WriteDecodeResult(false, commandHex, null, null, text, List.of());
    }

    private static String pointerOf(String path) {
        return path.replace("$", "").replace(".", "/");
    }

    private static int u8(byte[] payload, int offset) {
        return DumpByteReaders.u8(payload, offset);
    }

    private static int u16le(byte[] payload, int offset) {
        return DumpByteReaders.u16le(payload, offset);
    }

    private static String asciiZeroTrim(byte[] payload, int offset, int len) {
        return DumpByteReaders.ascii(payload, offset, len, true);
    }

    private static String format1(double value) {
        return String.format(Locale.US, "%.1f", value);
    }

    private static String formatFloat(float value) {
        return String.format(Locale.US, "%.8f", value);
    }

    private static double peqGainDb(int raw) {
        return (raw * PEQ_GAIN_STEP_DB) + PEQ_GAIN_MIN_DB;
    }

    private static String qField(double value, int raw) {
        return "q         = " + formatQ(value) + " (raw " + raw + ")";
    }

    private String filterFrequencyText(int raw, boolean ordinary) {
        var fir408Filters = lib.fir408Filters();
        double hz;
        if (ordinary) {
            hz = lib.v0104FrequencyHz(raw);
        } else if (fir408Filters != null && fir408Filters.hasFrequencyModel()) {
            hz = fir408Filters.frequencyHz(raw);
        } else {
            hz = expMap(raw, 0, FilterCatalog.FREQUENCY_RAW_MAX, FILTER_FREQ_MIN_HZ, FILTER_FREQ_MAX_HZ);
        }
        return FilterCatalog.formatFrequency(hz);
    }

    private static double expMap(int raw, int rawMin, int rawMax, double valueMin, double valueMax) {
        int clamped = Math.max(rawMin, Math.min(rawMax, raw));
        if (rawMax <= rawMin || valueMin <= 0.0 || valueMax <= 0.0) {
            return valueMin;
        }

        double fraction = (clamped - rawMin) / (double) (rawMax - rawMin);
        double ratio = valueMax / valueMin;
        return valueMin * Math.pow(ratio, fraction);
    }

    private static String formatQ(double value) {
        return Double.isFinite(value) ? String.format(Locale.US, "%.2f", value) : "unknown";
    }

    private static String firTypeName(int raw) {
        return switch (raw) {
            case 0 -> "BYPASS";
            case 1 -> "LOW PASS";
            case 2 -> "HIGH PASS";
            case 3 -> "BAND PASS";
            case 4 -> "External FIR";
            default -> "type#" + raw;
        };
    }

    private static String firWindowName(int raw) {
        return switch (raw) {
            case 3 -> "HAMMING";
            case 4 -> "BLACKMAN";
            case 5 -> "SINE";
            case 6 -> "SINC";
            case 7 -> "NUTTALL";
            case 8 -> "KAISER";
            default -> "window#" + raw;
        };
    }

    private static float f32be(byte[] payload, int offset) {
        int bits = (u8(payload, offset) << 24)
                | (u8(payload, offset + 1) << 16)
                | (u8(payload, offset + 2) << 8)
                | u8(payload, offset + 3);
        return Float.intBitsToFloat(bits);
    }

    private static String hexBytes(byte[] payload, int offset, int len) {
        int safeOffset = Math.max(0, Math.min(offset, payload.length));
        int safeEnd = Math.max(safeOffset, Math.min(payload.length, safeOffset + Math.max(0, len)));
        List<String> out = new ArrayList<>();
        for (int i = safeOffset; i < safeEnd; i++) {
            out.add("%02X".formatted(u8(payload, i)));
        }
        return String.join(" ", out);
    }

    private List<String> decodeCrossoverMode(String which, boolean inputChannel, int modeRaw) {
        List<String> details = new ArrayList<>();
        details.add("mode_raw  = 0x%02X".formatted(modeRaw));

        if (modeRaw == 0x00) {
            details.add("bypass   = on");
            details.add("mode     = " + roleLabel(inputChannel) + " " + which + " bypass");
        } else {
            details.add("bypass   = off");
            details.add("slope    = " + lib.crossoverSlopeByRaw(modeRaw));
            details.add("mode     = " + roleLabel(inputChannel) + " " + which + " slope/family");
        }
        return details;
    }

    private static String roleLabel(boolean inputChannel) {
        return inputChannel ? "input" : "output";
    }
}
