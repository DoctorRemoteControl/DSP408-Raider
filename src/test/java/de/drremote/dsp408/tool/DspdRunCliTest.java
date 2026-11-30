package de.drremote.dsp408.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class DspdRunCliTest {
    @TempDir Path temporary;

    @Test void runsCheckedOfflineProgramIntoProvidedOutput() throws Exception {
        Path source = temporary.resolve("offline.dspd");
        Files.writeString(source,"let message = upper(\"ready\"); print(message);\n");
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        var cli = new DspRaiderCli((a,b,c,d,e) -> {throw new AssertionError("Unexpected session");});
        int code = cli.run(new String[]{"run","--in",source.toString()}, new PrintStream(output),new PrintStream(errors));
        assertEquals(0,code,errors::toString);
        assertEquals("READY"+System.lineSeparator(),output.toString());
    }

    @Test void invalidProgramReturnsFailureBeforeConnection() throws Exception {
        Path source = temporary.resolve("invalid.dspd");
        Files.writeString(source,"connect(); if(false) { unknownFunction(); }\n");
        var errors = new ByteArrayOutputStream();
        var cli = new DspRaiderCli((a,b,c,d,e) -> {throw new AssertionError("Unexpected session");});
        assertEquals(1,cli.run(new String[]{"run","--in",source.toString()},System.out,new PrintStream(errors)));
        assertTrue(errors.toString().contains("invalid.dspd:1:"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "guiConnect()      | monitor   | 1",
            "guiBeginCapture() | monitor   | 1",
            "guiConnect()      | subwoofer | 0",
            "guiConnect()      |           | 0"
    })
    void checksTheNamedGuiStreamBeforeContinuing(String command, String deviceId, int exitCode) throws Exception {
        Path source = temporary.resolve("gui.dspd");
        Files.writeString(source, command + "; print(\"CONNECTED\");\n");
        var output = new ByteArrayOutputStream();
        var errors = new ByteArrayOutputStream();
        try (var stream = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var worker = Executors.newSingleThreadExecutor()) {
            stream.setSoTimeout(3000);
            var announcement = worker.submit(() -> {
                try (var connection = stream.accept()) {
                    connection.setSoTimeout(3000);
                    connection.getOutputStream().write(("""
                            {"type":"proxy_target","deviceId":"subwoofer","targetInstance":"subwoofer-proxy"}
                            """).getBytes(StandardCharsets.UTF_8));
                    return connection.getInputStream().read();
                }
            });
            var args = new ArrayList<>(List.of("run", "--stream-port", String.valueOf(stream.getLocalPort()),
                    "--in", source.toString()));
            if (deviceId != null) args.addAll(List.of("--device-id", deviceId));
            int code = new DspRaiderCli().run(args.toArray(String[]::new), new PrintStream(output), new PrintStream(errors));
            assertEquals(-1, announcement.get());
            assertEquals(exitCode, code, errors::toString);
            if (exitCode == 0) {
                assertEquals("CONNECTED" + System.lineSeparator(), output.toString());
            } else {
                assertEquals("", output.toString());
                assertTrue(errors.toString().contains("different target"), errors::toString);
            }
        }
    }
}
