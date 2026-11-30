package de.drremote.dsp408.capture;

import de.drremote.dsp408.model.DspUnitAddress;
import de.drremote.dsp408.dump.DumpByteReaders;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Interprets validated capture payloads using evidence at each DSP address. */
public final class CaptureMeterReport {
    private static final int CONFIG_BLOCK_DATA_SIZE = 50;
    private static final int CONFIG_BLOCK_REPLY_SIZE = 5 + CONFIG_BLOCK_DATA_SIZE;
    private static final int FIRST_OUTPUT_SLOT = 4;
    private static final int MINI_USER_SLOTS = 30;
    private static final int MINI_PRESET_NAME_BYTES = 14;
    // The wire omits the low byte of the full Float32 clip boundaries.
    private static final int INPUT_CLIP_BUCKET = 0x3F353B00;
    private static final int OUTPUT_CLIP_BUCKET = 0x3FB4CE00;

    private final Map<Integer, Unit> units = new HashMap<>();
    private final Set<Integer> lastObservedMiniAddresses = new HashSet<>();
    private final boolean miniOnly;

    CaptureMeterReport() {
        this(false);
    }

    private CaptureMeterReport(boolean miniOnly) {
        this.miniOnly = miniOnly;
    }

    public static CaptureMeterReport forUsb() {
        return new CaptureMeterReport(true);
    }

    public void clearContext() {
        units.clear();
    }

    public boolean suppressLibraryPresetRequest(byte[] request) {
        int command = request[3] & 0xFF;
        return (command == 0x20 || command == 0x21 || command == 0x26)
                && lastObservedMiniAddresses.contains(DspUnitAddress.from(request, false));
    }

    int compactOutputsForRequest(byte[] payload) {
        Unit unit = units.get(DspUnitAddress.from(payload, false));
        if (unit != null && (unit.profile == Profile.DSP204 || unit.profile == Profile.DSP206)) {
            return unit.profile.outputs;
        }
        return 0;
    }

    /** Accepts the payload of a complete, checksum-valid DSP frame. */
    public void observe(boolean reply, byte[] payload, boolean contextUsable, StringBuilder report) {
        int command = payload[3] & 0xFF;
        int address = DspUnitAddress.from(payload, reply);
        if (address < 0) return;
        if (reply && command == 0x13) {
            String name = new String(payload, 4, payload.length - 4, StandardCharsets.US_ASCII).stripTrailing();
            Profile profile = Profile.forIdentity(name);
            // Unverified identity evidence can exclude a generic interpretation.
            // Re-enabling it requires a verified identity.
            if (profile == Profile.MINI) {
                lastObservedMiniAddresses.add(address);
            } else if (contextUsable && !name.isEmpty()) {
                lastObservedMiniAddresses.remove(address);
            }
            if (!contextUsable) return;
            units.remove(address);
            if (profile != null && (!miniOnly || profile == Profile.MINI)) {
                units.put(address, new Unit(profile));
            }
            return;
        }
        if (!contextUsable) return;
        if (command == 0x10 || command == 0x11 || (reply && command == 0xBE)) {
            units.remove(address);
        } else {
            Unit unit = units.get(address);
            if (reply && command == 0x40) {
                if (unit != null && payload.length == unit.profile.replySize) {
                    unit.renderMeter(report, payload);
                } else if (!miniOnly || unit != null) {
                    report.append("  [UNKNOWN] 0x40  Meter profile or reply length is unverified\n");
                }
            } else if (unit != null) {
                if (unit.profile == Profile.MINI) appendMiniPreset(report, reply, command, payload);
                if (reply && command == 0x24) {
                    unit.readSettings(payload);
                } else if (!reply) {
                    unit.observeRequest(command, payload);
                }
            }
        }
    }

    private static void appendMiniPreset(StringBuilder report, boolean reply, int command, byte[] payload) {
        if (!reply && command == 0x26 && hasMiniPresetName(payload)) {
            String name = DumpByteReaders.ascii(payload, 4, MINI_PRESET_NAME_BYTES, true).stripTrailing();
            report.append("  Mini preset name request: \"").append(name).append("\"\n");
            return;
        }
        if (payload.length != 5) return;
        int slot = payload[4] & 0xFF;
        if (slot > MINI_USER_SLOTS) return;
        String label;
        if (!reply && command == 0x20) {
            label = "Mini preset recall request";
        } else if (!reply && command == 0x21 && slot > 0) {
            label = "Mini preset store request";
        } else if (reply && command == 0x14) {
            label = "Mini active preset slot";
        } else {
            return;
        }
        String name = slot == 0 ? "F00" : String.format(Locale.ROOT, "U%02d", slot);
        report.append("  ").append(label).append(": ").append(name).append('\n');
    }

    private static boolean hasMiniPresetName(byte[] payload) {
        return payload.length == 4 + MINI_PRESET_NAME_BYTES;
    }

    private enum Profile {
        DSP204(2, 4, 42), DSP206(2, 6, 42), DSP408(4, 8, 42),
        MINI(4, 4, 31), MATRIX(8, 8, 59);

        private final int inputs;
        private final int outputs;
        private final int replySize;

        Profile(int inputs, int outputs, int replySize) {
            this.inputs = inputs;
            this.outputs = outputs;
            this.replySize = replySize;
        }

        static Profile forIdentity(String identity) {
            // The Matrix v1.0 editor selects its decoder from this firmware prefix.
            if (identity.startsWith("8x8Matrix V010")) {
                return MATRIX;
            }
            return switch (identity) {
                case "DSP204 V0104", "DSP204 V0104P" -> DSP204;
                case "DSP206 V0104", "DSP206 V0104P" -> DSP206;
                case "DSP408 V0104", "DSP408 V0104P" -> DSP408;
                case "4x4MINI V010", "4x4MINIPRO V010" -> MINI;
                default -> null;
            };
        }

        boolean classic() {
            return this == DSP204 || this == DSP206 || this == DSP408;
        }

        int settingCount() {
            return outputs + (this == MATRIX ? 1 : 0);
        }

        int outputForSettingsBlock(int block) {
            if (!classic()) {
                for (int output = 0; output < settingCount(); output++) {
                    if (gateAddress(output) / CONFIG_BLOCK_DATA_SIZE == block) {
                        return output;
                    }
                }
                return -1;
            }
            int index = block - (this == DSP408 ? 13 : 7);
            return index >= 0 && index % 2 == 0 && index / 2 < outputs ? index / 2 : -1;
        }

        int ratioPayloadOffset(int output) {
            if (!classic()) {
                return 5 + gateAddress(output) % CONFIG_BLOCK_DATA_SIZE;
            }
            return 5 + (this == DSP408 ? 4 + 4 * output : 20);
        }

        private int gateAddress(int output) {
            if (this == MINI) {
                return 0xAA + 74 * output;
            }
            // The effect enable word precedes the physical Matrix output records.
            return output == outputs ? 596 : 666 + 76 * output;
        }
    }

    private record Settings(boolean compressorEnabled, boolean limiterEnabled) { }

    private static final class Unit {
        private final Profile profile;
        private final Settings[] settings;
        private int requestedBlock = -1;

        Unit(Profile profile) {
            this.profile = profile;
            settings = new Settings[profile.settingCount()];
        }

        void observeRequest(int command, byte[] payload) {
            if (command == 0x27 && payload.length == 5) {
                requestedBlock = payload[4] & 0xFF;
            } else if (!keepsObservedDynamics(command, payload, profile)) {
                invalidateSettings();
            }
        }

        private static boolean keepsObservedDynamics(int command, byte[] payload, Profile profile) {
            int length = payload.length;
            return switch (command) {
                case 0x12, 0x13, 0x2C, 0x40 -> length == 4;
                case 0x14, 0x22 -> length == 4 && (profile.classic() || profile == Profile.MINI);
                case 0x21 -> profile == Profile.MINI && length == 5
                        && (payload[4] & 0xFF) >= 1 && (payload[4] & 0xFF) <= MINI_USER_SLOTS;
                case 0x26 -> profile == Profile.MINI && hasMiniPresetName(payload);
                case 0x29 -> length == 5
                        && (profile.classic() || (profile == Profile.MINI && (payload[4] & 0xFF) < MINI_USER_SLOTS));
                default -> false;
            };
        }

        private void invalidateSettings() {
            requestedBlock = -1;
            Arrays.fill(settings, null);
        }

        void readSettings(byte[] payload) {
            if (payload.length < 5 || (payload[4] & 0xFF) != requestedBlock) {
                invalidateSettings();
                return;
            }
            int output = profile.outputForSettingsBlock(requestedBlock);
            requestedBlock = -1;
            if (output >= 0) {
                int ratio = profile.ratioPayloadOffset(output);
                if (payload.length != CONFIG_BLOCK_REPLY_SIZE) {
                    settings[output] = null;
                } else if (profile == Profile.MINI) {
                    settings[output] = new Settings(payload[ratio] != 0, false);
                } else if (profile == Profile.MATRIX) {
                    settings[output] = new Settings(word(payload, ratio, ratio + 1) != 0, false);
                } else {
                    int threshold = ratio + 16;
                    settings[output] = new Settings(word(payload, ratio, ratio + 1) != 0,
                            word(payload, threshold, threshold + 1) != 0x00DC);
                }
            }
        }

        void renderMeter(StringBuilder report, byte[] payload) {
            if (profile == Profile.MINI) {
                renderMini(report, payload, settings);
                return;
            }
            if (profile == Profile.MATRIX) {
                renderMatrix(report, payload, settings);
                return;
            }
            for (int input = 0; input < profile.inputs; input++) {
                report.append("  In").append((char) ('A' + input)).append(": ");
                renderLevel(report, payload, input, INPUT_CLIP_BUCKET);
                report.append('\n');
            }
            for (int output = 0; output < profile.outputs; output++) {
                report.append("  Out").append(output + 1).append(": ");
                renderLevel(report, payload, FIRST_OUTPUT_SLOT + output, OUTPUT_CLIP_BUCKET);
                int bit = 1 << output;
                boolean compressor = (payload[40] & bit) != 0;
                boolean limiter = (payload[41] & bit) != 0;
                report.append(", compressor_raw=").append(onOff(compressor))
                        .append(", limiter_raw=").append(onOff(limiter))
                        .append(", LIMIT=").append(panelLimit(compressor, limiter, settings[output])).append('\n');
            }
        }
    }

    private static void renderMini(StringBuilder report, byte[] payload, Settings[] settings) {
        for (int channel = 0; channel < 8; channel++) {
            appendChannel(report, channel, 4);
            int packed = packedWord(payload, channel);
            long raw = packed == 0xFFFFFF00 ? 0 : Integer.toUnsignedLong(packed);
            renderSample(report, 20.0 * Math.log10((raw + 1e-6) / (1 << 27)), "unknown");
            if (channel >= 4) {
                int output = channel - 4;
                renderEditorDynamics(report, (payload[28] & (1 << output)) != 0, settings[output]);
            }
            report.append('\n');
        }
        report.append("  Inputs (combined): signal=").append(binaryFlag(payload[29]))
                .append(", CLIP=").append(binaryFlag(payload[30])).append('\n');
    }

    private static void renderMatrix(StringBuilder report, byte[] payload, Settings[] settings) {
        report.append("  8x8 Matrix v1.0 editor meter format\n");
        for (int channel = 0; channel < 17; channel++) {
            if (channel == 16) {
                report.append("  Effect: ");
            } else {
                appendChannel(report, channel, 8);
            }
            int packed = packedWord(payload, channel);
            renderSample(report, floatLevel(packed == 0xFFFFFF00 ? 0 : packed), "unknown");
            if (channel >= 8) {
                boolean compressor = channel == 16 ? (payload[58] & 1) != 0
                        : (payload[55] & (1 << (channel - 8))) != 0;
                renderEditorDynamics(report, compressor, settings[channel - 8]);
            }
            report.append('\n');
        }
    }

    private static void appendChannel(StringBuilder report, int channel, int inputs) {
        if (channel < inputs) {
            report.append("  In").append((char) ('A' + channel)).append(": ");
        } else {
            report.append("  Out").append(channel - inputs + 1).append(": ");
        }
    }

    private static void renderEditorDynamics(StringBuilder report, boolean compressor, Settings settings) {
        String limit = !compressor ? "off" : settings == null ? "unknown" : onOff(settings.compressorEnabled());
        report.append(", compressor_raw=").append(onOff(compressor))
                .append(", editor_LIMIT=").append(limit);
    }

    private static String binaryFlag(byte value) {
        return value == 0 || value == 1 ? onOff(value == 1) : "unknown";
    }

    private static void renderLevel(StringBuilder report, byte[] payload, int slot, int clipBucket) {
        int bits = packedWord(payload, slot);
        double level = floatLevel(bits);
        String clip = !Double.isFinite(level) || bits == clipBucket ? "unknown" : onOff(bits > clipBucket);
        renderSample(report, level, clip);
    }

    private static int packedWord(byte[] payload, int slot) {
        int offset = 4 + slot * 3;
        return word(payload, offset, offset + 1) << 16 | (payload[offset + 2] & 0xFF) << 8;
    }

    private static double floatLevel(int bits) {
        float amplitude = Float.intBitsToFloat(bits);
        if (!Float.isFinite(amplitude) || amplitude < 0.0f) {
            return Double.NaN;
        }
        return 20.0 * Math.log10(amplitude == 0.0f ? 1e-7 : amplitude);
    }

    private static void renderSample(StringBuilder report, double level, String clip) {
        report.append("level=");
        if (Double.isFinite(level)) {
            report.append(String.format(Locale.ROOT, "%.2f dB", level));
        } else {
            report.append("unknown");
        }
        report.append(", CLIP=").append(clip);
    }

    private static String panelLimit(boolean compressor, boolean limiter, Settings settings) {
        if (!compressor && !limiter) {
            return "off";
        }
        if (settings == null) {
            return "unknown";
        }
        return onOff((compressor && settings.compressorEnabled()) || (limiter && settings.limiterEnabled()));
    }

    private static String onOff(boolean active) {
        return active ? "on" : "off";
    }

    private static int word(byte[] payload, int low, int high) {
        return (payload[low] & 0xFF) | (payload[high] & 0xFF) << 8;
    }
}
