package de.drremote.dsp408.proxy;

import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class ProxyClientLifecycleTest {
    @Test void streamsOnlyTheAddressedBlockReplyWithTheRequestedIndex() throws Exception {
        var loopback = InetAddress.getLoopbackAddress();
        byte[] request = {0, 1, 2, 0x27, 0x0E};
        byte[] expected = {1, 0, 3, 0x24, 0x0E, 7};
        try (var server = new ServerSocket(0, 1, loopback);
             var stream = new StreamChannel(loopback.getHostAddress(), server.getLocalPort(), false)) {
            stream.connect(1_000);
            try (var socket = server.accept()) {
                String events = event("PC_TO_DSP", request)
                        + event("DSP_TO_PC", new byte[]{1, 0, 3, 0x24, 0x0D, 5})
                        + event("DSP_TO_PC", new byte[]{2, 0, 3, 0x24, 0x0E, 6})
                        + event("DSP_TO_PC", expected);
                socket.getOutputStream().write(events.getBytes(StandardCharsets.UTF_8));
                assertArrayEquals(expected, stream.waitForResponse(request, 0x24, 1_000, false).payload());
            }
        }
    }

    @Test void foreignIdentityCannotCompleteTheHandshakeForAnotherUnit() throws Exception {
        var localhost = InetAddress.getLoopbackAddress();
        byte[] request = {0, (byte) 254, 1, 0x13};
        byte[] expected = {(byte) 254, 0, 2, 0x13, 'B'};
        try (var server = new ServerSocket(0, 1, localhost);
             var stream = new StreamChannel(localhost.getHostAddress(), server.getLocalPort(), false)) {
            stream.connect(1_000);
            try (var socket = server.accept()) {
                String events = event("PC_TO_DSP", request) + event("DSP_TO_PC", new byte[]{1, 0, 2, 0x13, 'A'})
                        + event("DSP_TO_PC", expected);
                socket.getOutputStream().write(events.getBytes(StandardCharsets.UTF_8));
                assertArrayEquals(expected, stream.waitForResponse(request, 0x13, 1_000, false).payload());
            }
        }
    }

    private static String event(String direction, byte[] payload) {
        return "{\"type\":\"frame\",\"direction\":\"%s\",\"validFrame\":true,\"frameHex\":\"%s\",\"payloadHex\":\"%s\"}\n"
                .formatted(direction, Hex.bytes(DspFrameCodec.encode(payload)), Hex.bytes(payload));
    }

    @Test void closesStreamConnectionWhenControlConnectionFails() throws Exception {
        var loopback=InetAddress.getLoopbackAddress();
        try (var stream=new ServerSocket(0,1,loopback)) {
            int unavailable;
            try (var reservation=new ServerSocket(0,1,loopback)) { unavailable=reservation.getLocalPort(); }
            try (var client=new ProxyClient(ProxyConfig.of(loopback.getHostAddress(),stream.getLocalPort(),
                    loopback.getHostAddress(),unavailable,null,false))) {
                assertThrows(IOException.class,client::connect);
                try (var accepted=stream.accept()) {
                    accepted.setSoTimeout(1000);
                    assertEquals(-1,accepted.getInputStream().read());
                }
            }
        }
    }
}
