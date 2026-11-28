package de.drremote.dsp408.tool;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class UsbCliTest {
    @TempDir Path directory;
    @Test void usbDecodeIsOfflineAndOutputIsCreatedOnce()throws Exception {
        Path input=directory.resolve("trace.usbmon"),output=directory.resolve("report.txt");
        Files.writeString(input,"a 100 C Ii:5:006:1 0 22 = 10020100 0e134649 52343038 20563031 31335010 0359\n");
        var cli=new DspRaiderCli((a,b,c,d,e)->{throw new AssertionError("USB analysis must not open a DSP session");});
        var out=new ByteArrayOutputStream();var error=new ByteArrayOutputStream();
        String[] args={"usb-decode","--in",input.toString(),"--bus","5","--device","6","--out",output.toString()};
        assertEquals(0,cli.run(args,new PrintStream(out),new PrintStream(error)),error.toString());
        assertTrue(Files.readString(output).contains("FIR408 V0113P"));String original=Files.readString(output);
        assertEquals(1,cli.run(args,new PrintStream(out),new PrintStream(error)));assertEquals(original,Files.readString(output));
    }
    @Test void usbDecodeRequiresAnExplicitTargetAndDoesNotAcceptNetworkOptions(){
        var cli=new DspRaiderCli((a,b,c,d,e)->{throw new AssertionError("No session allowed");});
        var sink=new PrintStream(OutputStream.nullOutputStream());
        for(String[] args:new String[][]{{"usb-decode","--in","missing"},{"usb-decode","--in","missing","--bus","5","--device","128"},{"usb-devices","--stream-port","19081"}})assertEquals(2,cli.run(args,sink,sink));
    }
}
