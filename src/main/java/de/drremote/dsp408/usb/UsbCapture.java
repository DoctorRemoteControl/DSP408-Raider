package de.drremote.dsp408.usb;
import java.util.List;
public record UsbCapture(String format,List<UsbTransfer> transfers,List<String> warnings) {
    public UsbCapture { transfers=List.copyOf(transfers);warnings=List.copyOf(warnings); }
}
