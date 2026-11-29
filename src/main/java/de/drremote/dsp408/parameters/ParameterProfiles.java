package de.drremote.dsp408.parameters;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Version-specific catalog, normalized from preserved protocol evidence. */
public final class ParameterProfiles {
    private static final String BASE="tracks-dsp-raider/DspLib-408.json#/parameters/";
    private static final String FIR="tracks-dsp-raider/DspLib-408-fir.json#/parameters/";
    private static final ParameterProfile DSP_PROFILE=build(false);
    private static final ParameterProfile FIR_PROFILE=build(true);
    private static final ParameterProfile DSP204_PROFILE = buildCompact("DSP204 V0104", 4);
    private static final ParameterProfile DSP206_PROFILE = buildCompact("DSP206 V0104", 6);
    private static final ParameterProfile DSP204_P_PROFILE = buildCompact("DSP204 V0104P", 4);
    private static final ParameterProfile DSP206_P_PROFILE = buildCompact("DSP206 V0104P", 6);
    private ParameterProfiles() { }

    public static Optional<ParameterProfile> forVersion(String version) {
        if(version==null)return Optional.empty();
        return switch(version.strip().toUpperCase(Locale.ROOT)) {
            case "DSP408 V0104" -> Optional.of(DSP_PROFILE);
            case "DSP204 V0104" -> Optional.of(DSP204_PROFILE);
            case "DSP206 V0104" -> Optional.of(DSP206_PROFILE);
            case "DSP204 V0104P" -> Optional.of(DSP204_P_PROFILE);
            case "DSP206 V0104P" -> Optional.of(DSP206_P_PROFILE);
            case "FIR408 V0113P" -> Optional.of(FIR_PROFILE);
            default -> Optional.empty();
        };
    }

    /** Returns the stored link word six bytes after a compact channel's gain word. */
    public static ReadLocation compactLinkLocation(ReadLocation gain) {
        return wordAt(gain.block() * 50 + gain.dataOffset() + 6, 0);
    }

    private static ParameterProfile buildCompact(String version, int outputs) {
        String source = "docs/PARAMETERS.md#dsp204-and-dsp206";
        var read = new Evidence(Evidence.Level.CONFIRMED, source, "decoded_from_" + version.replace(' ', '_'));
        var write = new Evidence(Evidence.Level.CONFIRMED, source, "emulated_native_full_configuration_readback");
        var definitions = new ArrayList<ParameterDefinition>();
        int inputMute = 296 + 100 * outputs;
        for (int input = 0; input < 2; input++) {
            appendCompactChannel(definitions, input, 148 + 140 * input, inputMute, input, read, write);
        }
        for (int output = 0; output < outputs; output++) {
            appendCompactChannel(definitions, 4 + output, 388 + 100 * output, inputMute + 2, output, read, write);
        }
        return new ParameterProfile(version, definitions);
    }

    private static void appendCompactChannel(List<ParameterDefinition> definitions, int channel, int gain,
                                             int mute, int bit, Evidence read, Evidence write) {
        int wireSelector = channel < 4 ? channel : channel - 2;
        definitions.add(new ParameterDefinition(channel, ParameterKind.GAIN, wordAt(gain, 0), read, write, wireSelector));
        definitions.add(new ParameterDefinition(channel, ParameterKind.MUTE, wordAt(mute, 1 << bit), read, write, wireSelector));
        definitions.add(new ParameterDefinition(channel, ParameterKind.DELAY, wordAt(gain + 4, 0), read, write, wireSelector));
    }

    private static ReadLocation wordAt(int address, int mask) {
        return new ReadLocation(address / 50, address % 50, 2, mask);
    }

    private static ParameterProfile build(boolean fir) {
        int[] gainBlocks=fir ? new int[]{2,5,8,11,13,15,17,19,22,24,26,28} : new int[]{2,5,8,11,13,15,17,19,21,23,25,28};
        int[] gainOffsets=fir ? new int[]{46,34,22,10,18,26,34,42,0,8,16,24} : new int[]{48,38,28,18,22,26,30,34,38,42,46,0};
        int[] delayBlocks=fir ? new int[]{3,5,8,11,13,15,17,19,22,24,26,28} : new int[]{3,5,8,11,13,15,17,19,21,23,26,28};
        int[] delayOffsets=fir ? new int[]{0,38,26,14,22,30,38,46,4,12,20,28} : new int[]{2,42,32,22,26,30,34,38,42,46,0,4};
        List<ParameterDefinition> definitions=new ArrayList<>();
        String source=fir ? FIR : BASE;
        for(int channel=0;channel<12;channel++) {
            String name=channel<4 ? "In"+(char)('A'+channel) : "Out"+(channel-3);
            String group=channel<4 ? "inputs" : "outputs";
            for(ParameterKind kind:ParameterKind.values()) {
                ReadLocation location;
                Evidence read;
                if(kind==ParameterKind.GAIN) {
                    location=new ReadLocation(gainBlocks[channel],gainOffsets[channel],2,0);
                    read=evidence(true,source+"gain/read/"+(channel<4?"input_locations/":"output_locations/")+(channel<4?channel:channel-4),
                            fir?"verified_live_fir408_2026_07_16":"observed");
                } else if(kind==ParameterKind.DELAY) {
                    location=new ReadLocation(delayBlocks[channel],delayOffsets[channel],2,0);
                    boolean confirmed=fir || (channel!=1 && channel!=2);
                    read=evidence(confirmed,source+"delay/read/full_channel_read_map/channels/"+name,confirmed?"observed":"predicted_strong");
                } else {
                    int mask=1<<(channel<4?channel:channel-4);
                    location=new ReadLocation(28,fir?(channel<4?32:34):(channel<4?8:10),fir?1:2,mask);
                    boolean confirmed=fir || channel<8;
                    read=evidence(confirmed,source+"mute/read/"+group,
                            fir?"observed_live_fir408_all_channels_2026_11_26"
                                    :(confirmed?"observed":"inferred_from_bitmask"));
                }
                definitions.add(new ParameterDefinition(channel,kind,location,read,
                        evidence(true,source+kind.name().toLowerCase(Locale.ROOT)+"/write","observed_payload_layout")));
            }
        }
        return new ParameterProfile(fir?"FIR408 V0113P":"DSP408 V0104",definitions);
    }

    private static Evidence evidence(boolean confirmed,String source,String status) {
        return new Evidence(confirmed?Evidence.Level.CONFIRMED:Evidence.Level.INFERRED,source,status);
    }
}
