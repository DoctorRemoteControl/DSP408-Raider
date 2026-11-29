package de.drremote.dsp408.model;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/** A recognized memory profile; unknown firmware names never silently become DSP408. */
public record DeviceIdentity(String profile, String version, int lastBlock) {
    private static final Model DSP204 = new Model("DSP204", 0x0E, 24, 4);
    private static final Model DSP206 = new Model("DSP206", 0x12, 28, 6);
    private static final Map<String, Model> FIXED_GEOMETRIES = Map.of(
            "DSP204 V0104", DSP204, "DSP204 V0104P", DSP204,
            "DSP206 V0104", DSP206, "DSP206 V0104P", DSP206,
            "4X4MINI V010", new Model("4x4MINI", 0x09, 30, 0),
            "4X4MINIPRO V010", new Model("4x4MINIPRO", 0x09, 30, 0));

    public static DeviceIdentity fromPayload(byte[] payload) {
        String version = payload.length <= 4 ? "" :
                new String(payload, 4, payload.length - 4, StandardCharsets.US_ASCII).replace("\0", "").strip();
        String upper = version.toUpperCase(Locale.ROOT);
        Model model = FIXED_GEOMETRIES.get(upper);
        if (model != null) return new DeviceIdentity(model.profile(), version, model.lastBlock());
        if (upper.startsWith("FIR408")) return new DeviceIdentity("FIR408", version, 0x1f);
        if (upper.startsWith("DSP408") || upper.startsWith("DSP 408")) return new DeviceIdentity("DSP408", version, 0x1c);
        return new DeviceIdentity("UNKNOWN", version, -1);
    }

    public static boolean isCompactClassic(String version) {
        Model model = fixedGeometry(version);
        return model != null && model.compactOutputCount() > 0;
    }

    /** The final configuration block size for the two verified compact profiles. */
    public int compactFinalBlockSize() {
        Model model = fixedGeometry(version);
        return model != null && model.compactOutputCount() > 0 ? model.finalBlockSize() : -1;
    }

    /** The final block size for an exact compact or Mini configuration profile. */
    public int fixedFinalBlockSize() {
        Model model = fixedGeometry(version);
        return model != null ? model.finalBlockSize() : -1;
    }

    public int compactOutputCount() {
        Model model = fixedGeometry(version);
        return model != null ? model.compactOutputCount() : 0;
    }

    private static Model fixedGeometry(String version) {
        return FIXED_GEOMETRIES.get(version.strip().toUpperCase(Locale.ROOT));
    }

    private record Model(String profile, int lastBlock, int finalBlockSize, int compactOutputCount) { }
}
