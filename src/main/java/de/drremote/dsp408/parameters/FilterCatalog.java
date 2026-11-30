package de.drremote.dsp408.parameters;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Locale;

/** Catalog-backed values shared by filter readback and passive write analysis. */
public final class FilterCatalog {
    public static final int FREQUENCY_RAW_MAX = 300;
    public static final int CROSSOVER_MODE_RAW_MAX = 20;
    public static final int PEQ_Q_RAW_MAX = 100;

    private final JsonNode crossoverSlopes;
    private final double referenceHz;
    private final int referenceRaw;
    private final double base;

    public FilterCatalog(JsonNode catalog) {
        crossoverSlopes = catalog.at("/enums/crossover_slopes");
        JsonNode frequency = catalog.at("/value_models/peq_frequency");
        referenceHz = frequency.path("reference_hz").asDouble(Double.NaN);
        referenceRaw = frequency.path("reference_raw").asInt(-1);
        base = frequency.path("exponential_base").asDouble(Double.NaN);
    }

    public double v0104FrequencyHz(int raw) {
        if (!(referenceHz > 0.0) || referenceRaw < 0 || !(base > 1.0)) {
            return Double.NaN;
        }
        return referenceHz * Math.pow(base, raw - referenceRaw);
    }

    public String crossoverSlopeByRaw(int raw) {
        JsonNode label = crossoverSlopes.path(raw - 1);
        return label.isTextual() ? label.asText() : "mode#0x%02X".formatted(raw);
    }

    /** Nominal editor Q for a full-size or Mini PEQ selector. */
    public static double nominalPeqQ(int raw) {
        if (raw < 0 || raw > PEQ_Q_RAW_MAX) {
            return Double.NaN;
        }
        int scale = raw <= 20 ? 100 : raw <= 61 ? 10 : 1;
        double q = Math.pow(2.0, (raw - 16) / 12.0);
        return Math.round(q * scale) / (double) scale;
    }

    public static String formatFrequency(double hz) {
        if (!Double.isFinite(hz)) {
            return "unknown";
        }
        return hz >= 1000.0 ? String.format(Locale.US, "%.2f kHz", hz / 1000.0)
                : String.format(Locale.US, "%.1f Hz", hz);
    }
}
