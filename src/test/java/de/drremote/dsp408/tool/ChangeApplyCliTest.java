package de.drremote.dsp408.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.drremote.dsp408.execution.ChangeApplier;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import de.drremote.dsp408.session.DspSession;
import de.drremote.dsp408.snapshot.Snapshot;
import de.drremote.dsp408.snapshot.SnapshotFiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class ChangeApplyCliTest {
    @TempDir Path temporary;
    private static final String FIXTURE="src/test/resources/fixtures/fir408-example-snapshot.json";

    @Test void usbApplyRejectsAnUnsupportedHostBeforeReadingInputsOrOpeningTheDevice() {
        var cli = new DspRaiderCli((a,b,c,d,e) -> { throw new AssertionError("USB opened proxy"); },
                new ChangeApplier(), selector -> { throw new AssertionError("USB opened for writes"); }, () -> false);
        var err = new ByteArrayOutputStream();
        assertEquals(2, cli.run(new String[]{"apply", "--transport", "usb",
                "--in", temporary.resolve("missing-before.json").toString(),
                "--changes", temporary.resolve("missing-changes.json").toString()},
                System.out, new PrintStream(err)), err::toString);
        assertTrue(err.toString().contains("Linux"), err::toString);
    }

    @Test void usbApplyUsesVerifiedFlowAndRejectsMixedRequestsBeforeOpening() throws Exception {
        var before = SnapshotFiles.read(Path.of(FIXTURE));
        var blocks = new TreeMap<>(before.blocks());
        byte[] payload = blocks.get(28).payload();
        payload[29] = 0x13;
        payload[30] = 0x01;
        blocks.put(28, new ProxyResponse(DspFrameCodec.encode(payload), payload, true));
        var snapshots = new ArrayDeque<Snapshot>();
        snapshots.add(before);
        snapshots.add(new Snapshot(before.identity(), blocks));
        var opens = new AtomicInteger();
        var writes = new AtomicInteger();
        DspSession session = (DspSession) Proxy.newProxyInstance(DspSession.class.getClassLoader(),
                new Class<?>[]{DspSession.class}, (proxy, method, args) -> {
                    if (method.getName().equals("close")) return null;
                    assertEquals("sendPayload", method.getName());
                    assertArrayEquals(new byte[]{0, 1, 4, 0x34, 0x0b, 0x13, 1}, (byte[]) args[0]);
                    writes.incrementAndGet();
                    byte[] ack = {1, 0, 1, 1};
                    return new ProxyResponse(DspFrameCodec.encode(ack), ack, true);
                });
        var cli = new DspRaiderCli((a,b,c,d,e) -> { throw new AssertionError("USB opened proxy"); },
                new ChangeApplier(ignored -> snapshots.removeFirst()), selector -> {
                    assertEquals(Optional.of("/dev/example-dsp"), selector);
                    opens.incrementAndGet();
                    return session;
                }, () -> true);
        Path request = temporary.resolve("usb.json");
        var out = new ByteArrayOutputStream();
        var err = new ByteArrayOutputStream();
        String[] args = {"apply", "--transport", "usb", "--usb-device", "/dev/example-dsp", "--in", FIXTURE,
                "--changes", request.toString(), "--format", "json"};
        for (String unsupported : new String[]{
                """
                {"channel":"Out7","parameter":"gain","value":-0.5}
                """,
                """
                {"channel":"Out8","parameter":"mute","value":true}
                """}) {
            Files.writeString(request, """
                    {"device_version":"FIR408 V0113P","changes":[
                      {"channel":"Out8","parameter":"gain","value":-0.5},%s]}
                    """.formatted(unsupported));
            assertEquals(2, cli.run(args, new PrintStream(out), new PrintStream(err)));
            assertEquals(0, opens.get());
        }
        err.reset();
        Files.writeString(request, """
                {"device_version":"FIR408 V0113P","changes":[{"channel":"Out8","parameter":"gain","value":-0.5}]}
                """);
        assertEquals(0, cli.run(args, new PrintStream(out), new PrintStream(err)), err::toString);
        assertEquals(1, opens.get());
        assertEquals(1, writes.get());
        assertEquals("APPLIED", new ObjectMapper().readTree(out.toByteArray()).path("entries").get(0).path("status").asText());
    }

    @Test void usbApplyRefusesOtherFirmwareBeforeOpeningTheDevice() throws Exception {
        var mapper = new ObjectMapper();
        var snapshot = (ObjectNode) mapper.readTree(Path.of(FIXTURE).toFile());
        var identity = (ObjectNode) snapshot.at("/handshake/device");
        byte[] payload = Hex.parse(identity.path("payload_hex").asText());
        payload[15] = '4';
        identity.put("payload_hex", Hex.bytes(payload));
        identity.put("raw_hex", Hex.bytes(DspFrameCodec.encode(payload)));
        snapshot.put("device_version", "FIR408 V0114P");
        Path baseline = temporary.resolve("other-firmware.json");
        mapper.writeValue(baseline.toFile(), snapshot);
        Path request = temporary.resolve("out8-gain.json");
        Files.writeString(request, """
                {"device_version":"FIR408 V0114P","changes":[{"channel":"Out8","parameter":"gain","value":-0.5}]}
                """);
        var cli = new DspRaiderCli((a,b,c,d,e) -> { throw new AssertionError("USB opened proxy"); },
                new ChangeApplier(), selector -> { throw new AssertionError("USB opened for unverified firmware"); },
                () -> true);
        var err = new ByteArrayOutputStream();
        assertEquals(2, cli.run(new String[]{"apply", "--transport", "usb", "--in", baseline.toString(),
                "--changes", request.toString()}, System.out, new PrintStream(err)), err::toString);
        assertTrue(err.toString().contains("FIR408 V0113P"), err::toString);
    }

    @Test void blockedRequestProducesFailureReportWithoutConstructingSession() throws Exception {
        Path baseline=temporary.resolve("missing-mute-block.json");
        var mapper=new ObjectMapper();
        var snapshot=(ObjectNode)mapper.readTree(Path.of(FIXTURE).toFile());
        ((ArrayNode)snapshot.path("blocks")).remove(28);
        ((ObjectNode)snapshot.path("summary")).put("blocks_total",31);
        mapper.writeValue(baseline.toFile(),snapshot);
        Path changes=temporary.resolve("blocked.json");
        Files.writeString(changes,"{\"device_version\":\"FIR408 V0113P\",\"changes\":[{\"channel\":\"InA\",\"parameter\":\"mute\",\"value\":true}]}");
        var out=new ByteArrayOutputStream(); var err=new ByteArrayOutputStream();
        var cli=new DspRaiderCli((a,b,c,d,e)->{throw new AssertionError("Blocked request opened session");});
        assertEquals(1,cli.run(new String[]{"apply","--in",baseline.toString(),"--changes",changes.toString(),"--format","json"},new PrintStream(out),new PrintStream(err)),err::toString);
        var report=mapper.readTree(out.toString());
        assertFalse(report.path("ok").asBoolean());assertEquals("BLOCKED",report.path("entries").get(0).path("status").asText());
    }

    @Test void appliesOnlyAfterPreflightAndRetainsReportIfClosingFails() throws Exception {
        var snapshots=new ArrayDeque<Snapshot>();
        var before=SnapshotFiles.read(Path.of(FIXTURE));
        snapshots.add(before);
        var blocks=new TreeMap<>(before.blocks());byte[] payload=blocks.get(15).payload();payload[31]=(byte)250;payload[32]=0;
        blocks.put(15,new ProxyResponse(DspFrameCodec.encode(payload),payload,true));snapshots.add(new Snapshot(before.identity(),blocks));
        var calls=new AtomicInteger();
        DspSession session=(DspSession)Proxy.newProxyInstance(DspSession.class.getClassLoader(),new Class<?>[]{DspSession.class},(p,m,args)->{
            if(m.getName().equals("sendPayload")){calls.incrementAndGet();byte[] ack={1,0,1,1};return new ProxyResponse(DspFrameCodec.encode(ack),ack,true);}
            if(m.getName().equals("close"))throw new java.io.IOException("cleanup failed");
            throw new AssertionError(m.getName());
        });
        var cli=new DspRaiderCli((a,b,c,d,e)->session,new ChangeApplier(s->snapshots.removeFirst()));
        Path changes=temporary.resolve("ready.json");
        Files.writeString(changes,"{\"device_version\":\"FIR408 V0113P\",\"changes\":[{\"channel\":\"Out2\",\"parameter\":\"gain\",\"value\":-3}]}");
        var out=new ByteArrayOutputStream();var err=new ByteArrayOutputStream();
        int code=cli.run(new String[]{"apply","--in",FIXTURE,"--changes",changes.toString(),"--format","json"},new PrintStream(out),new PrintStream(err));
        assertEquals(1,code,err::toString);assertEquals(1,calls.get());
        var report=new ObjectMapper().readTree(out.toString());
        assertEquals("APPLIED",report.path("entries").get(0).path("status").asText());
        assertTrue(report.path("error").asText().contains("cleanup"));
    }

    @Test void cleanupFailureRetainsOriginalStaleBaselineReason() throws Exception {
        var baseline=SnapshotFiles.read(Path.of(FIXTURE));
        var blocks=new TreeMap<>(baseline.blocks());byte[] payload=blocks.get(15).payload();payload[31]=(byte)250;payload[32]=0;
        blocks.put(15,new ProxyResponse(DspFrameCodec.encode(payload),payload,true));var stale=new Snapshot(baseline.identity(),blocks);
        DspSession session=(DspSession)Proxy.newProxyInstance(DspSession.class.getClassLoader(),new Class<?>[]{DspSession.class},(p,m,args)->{
            if(m.getName().equals("close"))throw new java.io.IOException("cleanup failed");
            throw new AssertionError("No write should be sent: "+m.getName());
        });
        var cli=new DspRaiderCli((a,b,c,d,e)->session,new ChangeApplier(s->stale));
        Path changes=temporary.resolve("stale.json");
        Files.writeString(changes,"{\"device_version\":\"FIR408 V0113P\",\"changes\":[{\"channel\":\"Out2\",\"parameter\":\"gain\",\"value\":-3}]}");
        var out=new ByteArrayOutputStream();
        assertEquals(1,cli.run(new String[]{"apply","--in",FIXTURE,"--changes",changes.toString(),"--format","json"},new PrintStream(out),System.err));
        var error=new ObjectMapper().readTree(out.toString()).path("error").asText();
        assertTrue(error.contains("baseline"),error);assertTrue(error.contains("cleanup"),error);
    }

    @Test void outputFailureAfterApplicationFallsBackToCompleteReport() throws Exception {
        var before=SnapshotFiles.read(Path.of(FIXTURE));var snapshots=new ArrayDeque<Snapshot>();snapshots.add(before);
        var blocks=new TreeMap<>(before.blocks());byte[] payload=blocks.get(15).payload();payload[31]=(byte)250;payload[32]=0;
        blocks.put(15,new ProxyResponse(DspFrameCodec.encode(payload),payload,true));snapshots.add(new Snapshot(before.identity(),blocks));
        Path output=temporary.resolve("created-concurrently.json");var calls=new AtomicInteger();
        DspSession session=(DspSession)Proxy.newProxyInstance(DspSession.class.getClassLoader(),new Class<?>[]{DspSession.class},(p,m,args)->{
            if(m.getName().equals("sendPayload")){calls.incrementAndGet();Files.writeString(output,"other owner's file");byte[] ack={1,0,1,1};return new ProxyResponse(DspFrameCodec.encode(ack),ack,true);}
            if(m.getName().equals("close"))return null;
            throw new AssertionError(m.getName());
        });
        var cli=new DspRaiderCli((a,b,c,d,e)->session,new ChangeApplier(s->snapshots.removeFirst()));
        Path changes=temporary.resolve("race.json");
        Files.writeString(changes,"{\"device_version\":\"FIR408 V0113P\",\"changes\":[{\"channel\":\"Out2\",\"parameter\":\"gain\",\"value\":-3}]}");
        var out=new ByteArrayOutputStream();var err=new ByteArrayOutputStream();
        assertEquals(1,cli.run(new String[]{"apply","--in",FIXTURE,"--changes",changes.toString(),"--format","json","--out",output.toString()},new PrintStream(out),new PrintStream(err)));
        assertEquals(1,calls.get());assertEquals("other owner's file",Files.readString(output));
        var report=new ObjectMapper().readTree(out.toString());
        assertEquals("APPLIED",report.path("entries").get(0).path("status").asText());assertTrue(err.toString().contains("report"));
    }

    @Test void knownInvalidOutputDestinationIsRejectedBeforeSessionCreation() throws Exception {
        Path parent=temporary.resolve("file-as-parent");Files.writeString(parent,"existing file");
        Path request=temporary.resolve("valid.json");
        Files.writeString(request,"{\"device_version\":\"FIR408 V0113P\",\"changes\":[{\"channel\":\"Out2\",\"parameter\":\"gain\",\"value\":-3}]}");
        var cli=new DspRaiderCli((a,b,c,d,e)->{throw new AssertionError("Invalid destination opened session");});
        var errors=new ByteArrayOutputStream();
        assertEquals(1,cli.run(new String[]{"apply","--in",FIXTURE,"--changes",request.toString(),"--out",parent.resolve("report.json").toString()},System.out,new PrintStream(errors)));
        assertTrue(errors.toString().contains("Output"));
        assertEquals("existing file",Files.readString(parent));
    }
}
