package de.drremote.dsp408.usb;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.usb.hid.DspUsbDevice;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class UsbDevicesTest {
    @TempDir Path directory;
    @EnabledOnOs(OS.LINUX)
    @Test void discoversOnlyMatchingHidMetadataWithoutOpeningTheDevice()throws Exception {
        Path classes=directory.resolve("class"),devices=directory.resolve("dev");Files.createDirectories(classes);Files.createDirectories(devices);
        Path usb=directory.resolve("usb/5-1");Path hid=usb.resolve("interface/hid");Files.createDirectories(hid);
        Files.writeString(usb.resolve("busnum"),"5\n");Files.writeString(usb.resolve("devnum"),"6\n");
        Files.writeString(hid.resolve("uevent"),"HID_ID=0003:00000168:00000821\nHID_NAME=Musicrown Dsp Process\n");
        Files.write(hid.resolve("report_descriptor"),new byte[]{5,1,9,0});
        Path candidate=classes.resolve("hidraw6");Files.createDirectory(candidate);Files.createSymbolicLink(candidate.resolve("device"),hid);
        var found=UsbDevices.discover(classes,devices,0x0168,0x0821);
        assertEquals(1,found.size());assertEquals(5,found.getFirst().bus());assertEquals(6,found.getFirst().device());
        assertEquals("Musicrown Dsp Process",found.getFirst().name());assertEquals("05010900",found.getFirst().reportDescriptorHex());
        assertFalse(found.getFirst().readable());assertFalse(Files.exists(devices.resolve("hidraw6")));
        assertTrue(UsbDevices.discover(classes,devices,0x9999,0x0821).isEmpty());
    }

    @Test void windowsOutputIncludesTheReusableSelectorAndKnownMetadataOnly() {
        String selector = "hid:" + "0123456789abcdef".repeat(4);
        var devices = List.of(new DspUsbDevice(null, 0x0168, 0x0821, "Musicrown Dsp Process",
                false, false, selector));
        var result = new ObjectMapper().valueToTree(UsbDevices.windowsDevices(devices, 0x0168, 0x0821));
        assertEquals(1, result.size());
        var device = result.get(0);
        assertEquals(4, device.size());
        assertEquals(selector, device.path("selector").asText());
        assertEquals("0168", device.path("vendorId").asText());
        assertEquals("0821", device.path("productId").asText());
        assertEquals("Musicrown Dsp Process", device.path("name").asText());
        assertTrue(UsbDevices.windowsDevices(devices, 0x0168, 0x9999).isEmpty());
    }
}
