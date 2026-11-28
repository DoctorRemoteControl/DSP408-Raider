package de.drremote.dsp408.usb;

import de.drremote.dsp408.usb.hid.DspUsbDevice;
import de.drremote.dsp408.usb.hid.DspUsbTransport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Device discovery for CLI reporting on Linux and Windows. */
public final class UsbDevices {
    private UsbDevices(){ }
    public record Device(String path,String vendorId,String productId,String name,Integer bus,Integer device,
                         String reportDescriptorHex,boolean readable,boolean writable){ }

    record WindowsDevice(String selector, String vendorId, String productId, String name) { }

    public static List<?> discoverLocal(int vendor, int product) throws IOException {
        if (DspUsbTransport.isWindowsHost()) {
            return windowsDevices(DspUsbTransport.listDevices(), vendor, product);
        }
        return discover(vendor, product);
    }

    static List<WindowsDevice> windowsDevices(List<DspUsbDevice> devices, int vendor, int product) {
        return devices.stream()
                .filter(device -> device.vendorId() == vendor && device.productId() == product)
                .map(device -> new WindowsDevice(device.selector(), "%04x".formatted(vendor),
                        "%04x".formatted(product), device.name()))
                .toList();
    }

    public static List<Device> discover(int vendor,int product)throws IOException {
        return discover(Path.of("/sys/class/hidraw"),Path.of("/dev"),vendor,product);
    }
    public static List<Device> discover(Path classes,Path nodes,int vendor,int product)throws IOException {
        if(!Files.isDirectory(classes))throw new IOException("Linux HID sysfs is unavailable");
        List<Device> result=new ArrayList<>();
        try(var paths=Files.newDirectoryStream(classes)){
            for(Path entry:paths){
                if(!entry.getFileName().toString().matches("hidraw[0-9]+"))continue;
                Path hid=entry.resolve("device").toRealPath();Map<String,String> properties=new HashMap<>();
                for(String line:text(hid.resolve("uevent")).split("\n")){int separator=line.indexOf('=');if(separator>0)properties.put(line.substring(0,separator),line.substring(separator+1));}
                String[] id=properties.getOrDefault("HID_ID","").split(":");
                if(id.length!=3)continue;
                try{if(Integer.parseUnsignedInt(id[0],16)!=3||Integer.parseUnsignedInt(id[1],16)!=vendor||Integer.parseUnsignedInt(id[2],16)!=product)continue;}
                catch(NumberFormatException malformed){continue;}
                Integer bus=null,device=null;
                for(Path parent=hid;parent!=null;parent=parent.getParent())if(Files.isRegularFile(parent.resolve("busnum"))&&Files.isRegularFile(parent.resolve("devnum"))){
                    try{bus=Integer.valueOf(text(parent.resolve("busnum")).trim());device=Integer.valueOf(text(parent.resolve("devnum")).trim());}
                    catch(NumberFormatException malformed){throw new IOException("Invalid USB address in sysfs",malformed);}break;
                }
                Path node=nodes.resolve(entry.getFileName());String descriptor="";
                Path report=hid.resolve("report_descriptor");if(Files.isReadable(report))descriptor=HexFormat.of().formatHex(bytes(report));
                result.add(new Device(node.toString(),String.format("%04x",vendor),String.format("%04x",product),properties.getOrDefault("HID_NAME",""),bus,device,descriptor,Files.isReadable(node),Files.isWritable(node)));
            }
        }
        result.sort(Comparator.comparing(Device::path));return List.copyOf(result);
    }
    private static byte[] bytes(Path path)throws IOException {try(var input=Files.newInputStream(path)){byte[] value=input.readNBytes(4097);if(value.length>4096)throw new IOException("HID metadata exceeds 4 KiB");return value;}}
    private static String text(Path path)throws IOException {return new String(bytes(path),StandardCharsets.UTF_8);}
}
