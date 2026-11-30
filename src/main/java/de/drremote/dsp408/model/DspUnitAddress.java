package de.drremote.dsp408.model;

/** Editor requests use 00 <unit>. Replies from an individual unit reverse those bytes. */
public final class DspUnitAddress {
    private DspUnitAddress() { }

    public static int from(byte[] payload, boolean reply) {
        if (payload == null || payload.length < 4 || payload[reply ? 1 : 0] != 0) return -1;
        int unit = Byte.toUnsignedInt(payload[reply ? 0 : 1]);
        return unit >= 1 && unit <= 254 ? unit : -1;
    }
}
