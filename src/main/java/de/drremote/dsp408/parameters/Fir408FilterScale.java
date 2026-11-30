package de.drremote.dsp408.parameters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.UncheckedIOException;

/** Frequency and Q readout for the FIR408 V0113P profile. */
public final class Fir408FilterScale {
    private final double referenceHz;
    private final int referenceRaw;
    private final double exponentBase;
    private final boolean qModel;

    public Fir408FilterScale(JsonNode catalog) {
        JsonNode frequency = catalog.at("/value_models/peq_frequency/editor_v112_formula");
        referenceHz = frequency.path("reference_hz").asDouble(Double.NaN);
        referenceRaw = frequency.path("reference_raw").asInt(-1);
        exponentBase = frequency.path("exponent_base").asDouble(Double.NaN);
        JsonNode q = catalog.at("/value_models/peq_q");
        qModel = "rounded_octave_steps".equals(q.at("/nominal_display/model").asText())
                || "inverse_selector_curve".equals(q.at("/display_estimate/model").asText())
                || q.path("editor_v112_lookup").isObject();
    }

    public static Fir408FilterScale loadBundled() {
        try (var input = Fir408FilterScale.class.getResourceAsStream("/dsp/DspLib-408-fir.json")) {
            if (input == null) {
                throw new IOException("Missing bundled FIR408 field library");
            }
            return new Fir408FilterScale(new ObjectMapper().readTree(input));
        } catch (IOException error) {
            throw new UncheckedIOException("Cannot load FIR408 field library", error);
        }
    }

    public boolean hasFrequencyModel() {
        return Double.isFinite(referenceHz) && referenceHz > 0.0 && referenceRaw >= 0
                && Double.isFinite(exponentBase) && exponentBase > 1.0;
    }

    public boolean hasQModel() {
        return qModel;
    }

    public double frequencyHz(int raw) {
        if (raw < 0 || raw > 300 || !hasFrequencyModel()) {
            return Double.NaN;
        }
        return referenceHz * Math.pow(exponentBase, raw - referenceRaw);
    }

    public double q(int raw) {
        return qModel ? FilterCatalog.nominalPeqQ(raw) : Double.NaN;
    }
}
