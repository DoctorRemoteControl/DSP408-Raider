package de.drremote.dsp408.usb;

/** Raw USB transfer evidence. Endpoint retains its IN direction bit. */
public record UsbTransfer(long timestampMicros,int bus,int device,int endpoint,String phase,
                          int status,boolean truncated,byte[] data) {
    public UsbTransfer { data=data.clone(); }
    @Override public byte[] data(){return data.clone();}
    public boolean inbound(){return (endpoint&0x80)!=0;}
}
