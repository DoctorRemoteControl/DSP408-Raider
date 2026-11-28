package de.drremote.dsp408.model;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/** A recognized memory profile; unknown firmware names never silently become DSP408. */
public record DeviceIdentity(String profile, String version, int lastBlock) {
    private static final Map<String, CompactModel> COMPACT_V0104_MODELS = Map.of(
            "DSP204 V0104", new CompactModel("DSP204", 0x0E, 24),
            "DSP206 V0104", new CompactModel("DSP206", 0x12, 28));

    public static DeviceIdentity fromPayload(byte[] payload) {
        String version = payload.length <= 4 ? "" :
                new String(payload, 4, payload.length - 4, StandardCharsets.US_ASCII).replace("\0", "").strip();
        String upper = version.toUpperCase(Locale.ROOT);
        CompactModel compact = COMPACT_V0104_MODELS.get(upper);
        if (compact != null) return new DeviceIdentity(compact.profile(), version, compact.lastBlock());
        if (upper.startsWith("FIR408")) return new DeviceIdentity("FIR408", version, 0x1f);
        if (upper.startsWith("DSP408") || upper.startsWith("DSP 408")) return new DeviceIdentity("DSP408", version, 0x1c);
        return new DeviceIdentity("UNKNOWN", version, -1);
    }

    public static boolean isCompactV0104(String version) {
        return COMPACT_V0104_MODELS.containsKey(version.strip().toUpperCase(Locale.ROOT));
    }

    /** The final configuration block size for the two verified compact profiles. */
    public int compactFinalBlockSize() {
        CompactModel compact = COMPACT_V0104_MODELS.get(version.strip().toUpperCase(Locale.ROOT));
        return compact != null ? compact.finalBlockSize() : -1;
    }

    private record CompactModel(String profile, int lastBlock, int finalBlockSize) { }
}
