package de.drremote.dsp408.parameters;

/** Stored crosspoint attenuation uses the channel gain steps up to unity gain. */
public final class MatrixGain {
    private MatrixGain() { }

    public static boolean validRaw(int raw) {
        return raw >= 0 && raw <= 280;
    }

    public static double rawToDb(int raw) {
        if (!validRaw(raw)) throw new IllegalArgumentException("Matrix gain raw outside 0..280");
        return ParameterKind.GAIN.rawToValue(raw);
    }
}
