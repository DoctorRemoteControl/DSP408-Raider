package de.drremote.dsp408.parameters;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

/** Raw editor records shared by DSP204 and DSP206 V0104/V0104P. */
public enum CompactDynamics {
    GATE("Gate", 24, 140, Field.GATE_THRESHOLD, 0,
            Field.ATTACK, Field.RELEASE, Field.HOLD, Field.GATE_THRESHOLD),
    COMPRESSOR("Compressor", 370, 100, Field.RATIO, 0,
            Field.RATIO, Field.ATTACK, Field.RELEASE, Field.KNEE, Field.THRESHOLD),
    LIMITER("Limiter", 380, 100, Field.THRESHOLD, 220,
            Field.ATTACK, Field.RELEASE, Field.KNEE, Field.THRESHOLD);

    private final String label;
    private final int base;
    private final int stride;
    private final Field bypassField;
    private final int bypassValue;
    private final List<Field> fields;

    CompactDynamics(String label, int base, int stride, Field bypassField, int bypassValue,
                    Field... fields) {
        this.label = label;
        this.base = base;
        this.stride = stride;
        this.bypassField = bypassField;
        this.bypassValue = bypassValue;
        this.fields = List.of(fields);
    }

    public static CompactDynamics forCommand(int command) {
        return switch (command) {
            case 0x3E -> GATE;
            case 0x30 -> COMPRESSOR;
            case 0x3F -> LIMITER;
            default -> null;
        };
    }

    public String label() {
        return label;
    }

    public int firstSelector() {
        return this == GATE ? 0 : 2;
    }

    public int count(int outputs) {
        return this == GATE ? 2 : outputs;
    }

    public List<Field> fields() {
        return fields;
    }

    public String catalogPath() {
        return "$.parameters.compact_dynamics." + label.toLowerCase(Locale.ROOT) + ".write";
    }

    public Field bypassField() {
        return bypassField;
    }

    public String bypass(OptionalInt value) {
        if (value.isEmpty() || !bypassField.accepts(value.getAsInt())) return "unknown";
        return value.getAsInt() == bypassValue ? "on" : "off";
    }

    public OptionalInt read(BlockData data, int index, Field field) {
        return readAt(data, base + stride * index, field);
    }

    public OptionalInt readAt(BlockData data, int recordAddress, Field field) {
        int word = fields.indexOf(field);
        if (word < 0) return OptionalInt.empty();
        int address = recordAddress + 2 * word;
        return new ReadLocation(address / 50, address % 50, 2, 0).raw(data);
    }

    public enum Field {
        ATTACK("attack", 0, 998), RELEASE("release", 9, 2999), HOLD("hold", 9, 998),
        KNEE("knee", 0, 12), GATE_THRESHOLD("threshold", 0, 180), THRESHOLD("threshold", 0, 220),
        RATIO("ratio", 0, 15);

        private final String label;
        private final int min;
        private final int max;

        Field(String label, int min, int max) {
            this.label = label;
            this.min = min;
            this.max = max;
        }

        public String label() {
            return label;
        }

        public boolean accepts(int raw) {
            return raw >= min && raw <= max;
        }

        public String describe(int raw, JsonNode ratioLabels) {
            if (!accepts(raw)) return "invalid";
            return switch (this) {
                case ATTACK, RELEASE, HOLD -> (raw + 1) + " ms";
                case KNEE -> raw + " dB";
                case GATE_THRESHOLD, THRESHOLD -> String.format(Locale.ROOT, "%.1f dB", raw / 2.0 - 90);
                case RATIO -> ratioLabels.path(raw).asText("unknown");
            };
        }
    }
}
