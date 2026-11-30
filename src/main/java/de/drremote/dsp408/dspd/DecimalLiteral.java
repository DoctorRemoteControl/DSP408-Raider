package de.drremote.dsp408.dspd;

import java.math.BigDecimal;

/** Keep literal precision when the script's usual numeric representation loses digits. */
public final class DecimalLiteral extends Number {
    private static final long serialVersionUID = 1L;
    private final double number;
    private final BigDecimal decimal;

    private DecimalLiteral(double number, BigDecimal decimal) {
        this.number = number;
        this.decimal = decimal;
    }

    public static Number parse(String text) {
        double number = Double.parseDouble(text);
        if (!Double.isFinite(number)) throw new NumberFormatException("Decimal outside supported range");
        var decimal = new BigDecimal(text);
        if (decimal.compareTo(BigDecimal.valueOf(number)) == 0) return number;
        return new DecimalLiteral(number, decimal);
    }

    // Existing numeric script operations use binary64. The planner and text
    // interpolation can recover the original decimal via its string form.
    @Override public int intValue() { return (int) number; }
    @Override public long longValue() { return (long) number; }
    @Override public float floatValue() { return (float) number; }
    @Override public double doubleValue() { return number; }
    @Override public String toString() { return decimal.toString(); }
}
