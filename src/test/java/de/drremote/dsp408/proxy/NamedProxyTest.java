package de.drremote.dsp408.proxy;

import org.junit.jupiter.api.Test;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class NamedProxyTest {
    @Test
    void rejectsControlAndStreamFromDifferentTargetsBeforeSendingCommands() throws Exception {
        try (var workers = Executors.newVirtualThreadPerTaskExecutor();
             var stream = new ServerSocket(0); var control = new ServerSocket(0)) {
            var announced = workers.submit(() -> {
                try (var connection = stream.accept(); var output = writer(connection)) {
                    output.println("""
                            {"type":"proxy_target","deviceId":"monitor","targetInstance":"stream-proxy"}""");
                    connection.getInputStream().read();
                }
                return null;
            });
            var commands = workers.submit(() -> {
                try (var connection = control.accept();
                     var input = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
                     var output = writer(connection)) {
                    String first = input.readLine();
                    assertEquals("{\"type\":\"status\"}",first);
                    output.println("""
                            {"ok":true,"deviceId":"monitor","targetInstance":"different-proxy"}""");
                    return input.readLine();
                }
            });
            var config = ProxyConfig.of("127.0.0.1",stream.getLocalPort(),"127.0.0.1",control.getLocalPort(),null,false);
            try (var client = new ProxyClient(config,"monitor")) {
                var error = assertThrows(java.io.IOException.class,client::connect);
                assertTrue(error.getMessage().contains("target"));
            }
            assertNull(commands.get());
            announced.get();
        }
    }

    private PrintWriter writer(Socket socket) throws java.io.IOException {
        return new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8),true);
    }
}
