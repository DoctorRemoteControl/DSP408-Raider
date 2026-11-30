package de.drremote.dsp408.planning;

import com.fasterxml.jackson.annotation.JsonProperty;
import de.drremote.dsp408.parameters.ParameterKind;

import java.math.BigDecimal;

/** A requested engineering value, validated before it can enter a preview. */
public record ParameterChange(int channelIndex, ParameterKind kind, @JsonProperty("value") BigDecimal requestedValue) {
    public ParameterChange {
        if (channelIndex < 0 || channelIndex > 11) throw new IllegalArgumentException("Channel must be in 0..11");
        if (kind == null) throw new IllegalArgumentException("Missing parameter kind");
        if (requestedValue == null) throw new IllegalArgumentException("Missing parameter value");
        kind.valueToRaw(requestedValue);
        var approximate = BigDecimal.valueOf(requestedValue.doubleValue());
        if (requestedValue.compareTo(approximate) == 0) requestedValue = approximate;
    }

    public ParameterChange(int channelIndex, ParameterKind kind, double value) {
        this(channelIndex, kind, BigDecimal.valueOf(value));
    }

    public static ParameterChange fromInput(int channel, ParameterKind kind, Object target) {
        if (target instanceof Number number) {
            if (kind == ParameterKind.GAIN)
                return new ParameterChange(channel, kind, new BigDecimal(number.toString()));
            return new ParameterChange(channel, kind, number.doubleValue());
        }
        if (kind == ParameterKind.MUTE && target instanceof Boolean mute)
            return new ParameterChange(channel, kind, mute ? 1 : 0);
        throw new IllegalArgumentException("Expected a number, or a boolean for mute");
    }

    public double value() { return requestedValue.doubleValue(); }
    public boolean differsFrom(double stored) { return requestedValue.compareTo(BigDecimal.valueOf(stored)) != 0; }
    public String channel() { return channelIndex < 4 ? "In" + (char) ('A' + channelIndex) : "Out" + (channelIndex - 3); }
    public int writeRaw() { return kind.valueToRaw(requestedValue); }
    public double targetValue() { return kind.rawToValue(writeRaw()); }
}
