package de.drremote.dsp408.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.model.DeviceIdentity;
import de.drremote.dsp408.model.ProxyResponse;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.planning.ChangePlanReport;
import de.drremote.dsp408.planning.ChangePlanner;
import de.drremote.dsp408.planning.ChangeRequest;
import de.drremote.dsp408.planning.ParameterChange;
import de.drremote.dsp408.protocol.DspFrameCodec;
import de.drremote.dsp408.protocol.Hex;
import de.drremote.dsp408.session.DspSession;
import de.drremote.dsp408.snapshot.Snapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

class CompactChangeApplierTest {
    private final ArrayDeque<Snapshot> reads = new ArrayDeque<>();
    private final List<String> writes = new ArrayList<>();
    private final ChangeApplier applier = new ChangeApplier(session -> {
        assertFalse(reads.isEmpty(), "Unexpected live configuration read");
        return reads.removeFirst();
    });
    private final DspSession session = (DspSession) Proxy.newProxyInstance(DspSession.class.getClassLoader(),
            new Class<?>[]{DspSession.class}, (proxy, method, args) -> {
                assertEquals("sendPayload", method.getName());
                assertEquals(1, args[1]);
                assertEquals(true, args[2]);
                writes.add(Hex.bytes((byte[]) args[0]));
                byte[] ack = {1, 0, 1, 1};
                return new ProxyResponse(DspFrameCodec.encode(ack), ack, true);
            });

    @ParameterizedTest
    @CsvSource({"DSP204,V0104,4,724,05", "DSP206,V0104,6,928,07",
            "DSP204,V0104P,4,724,05", "DSP206,V0104P,6,928,07"})
    void sendsTheLastPhysicalOutputSelectorAndVerifiesTheWholeDump(String model, String firmware,
                                                                   int outputs, int size, String selector) {
        var memory = settings(outputs, size);
        var baseline = snapshot(model, firmware, memory);
        reads.add(baseline);
        memory.putShort(388 + 100 * (outputs - 1), (short) 220);
        reads.add(snapshot(model, firmware, memory));
        var result = applier.apply(session, baseline, changes(baseline, gain(outputs + 3, -6)));
        assertTrue(result.ok(), result::error);
        assertEquals(List.of("00 01 04 34 " + selector + " DC 00"), writes);
        assertEquals(ApplyResult.Status.APPLIED, result.entries().getFirst().status());
        assertTrue(reads.isEmpty());
    }

    @Test void linkedMembersChangeThroughOneWriteAndBothEntriesAreVerified() throws Exception {
        var memory = settings(6, 928);
        memory.putShort(394, (short) 3).putShort(494, (short) 0);
        var baseline = snapshot("DSP206", memory);
        reads.add(baseline);
        memory.putShort(388, (short) 220).putShort(488, (short) 220);
        reads.add(snapshot("DSP206", memory));
        var request = changes(baseline, gain(5, -6), gain(4, -6));
        var mapper = new ObjectMapper();
        var plan = ChangePlanner.plan(baseline.identity().version(), baseline.blockData(), request);
        var preview = mapper.readTree(ChangePlanReport.json(plan));
        assertEquals(1, preview.at("/summary/linked").asInt());
        assertEquals("LINKED", preview.at("/entries/1/status").asText());
        assertTrue(preview.at("/entries/1/payload_hex").isNull());
        var result = applier.apply(session, baseline, request);
        assertTrue(result.ok(), result::error);
        assertEquals(List.of("00 01 04 34 03 DC 00"), writes);
        assertTrue(result.entries().stream().allMatch(entry -> entry.status() == ApplyResult.Status.APPLIED));
        assertTrue(result.entries().getFirst().writeAttempted());
        assertFalse(result.entries().getLast().writeAttempted());
        var report = mapper.readTree(ApplyReport.json(result));
        assertEquals("Out1", report.at("/entries/0/affected_channels/0").asText());
        assertEquals("Out2", report.at("/entries/0/affected_channels/1").asText());
        assertTrue(reads.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"DSP204,4,724", "DSP206,6,928"})
    void linkedInputMutePreservesOtherBitsAndDelayUsesEditorTruncation(String model, int outputs, int size) {
        var memory = settings(outputs, size);
        int inputMute = 296 + 100 * outputs;
        memory.putShort(154, (short) 3).putShort(294, (short) 0);
        memory.putShort(inputMute, (short) 0x8002);
        var baseline = snapshot(model, memory);
        reads.add(baseline);
        memory.putShort(inputMute, (short) 0x8003);
        reads.add(snapshot(model, memory));
        memory.putShort(152, (short) 96).putShort(292, (short) 96);
        reads.add(snapshot(model, memory));
        var result = applier.apply(session, baseline, changes(baseline,
                new ParameterChange(1, ParameterKind.MUTE, 1), new ParameterChange(0, ParameterKind.DELAY, 1.01)));
        assertTrue(result.ok(), result::error);
        assertEquals(List.of("00 01 03 35 01 01", "00 01 04 38 00 60 00"), writes);
        assertTrue(reads.isEmpty());
    }

    @Test void incompleteBaselineIsRejectedBeforeStartingApplication() {
        var complete = snapshot("DSP204", settings(4, 724));
        var blocks = new TreeMap<>(complete.blocks());
        blocks.remove(0);
        var baseline = new Snapshot(complete.identity(), blocks);
        var result = applier.apply(session, baseline, changes(baseline, gain(4, -6)));
        assertFalse(result.ok());
        assertTrue(writes.isEmpty());
        assertTrue(result.error().contains("Incomplete configuration block set"), result::error);
    }

    @Test void conflictsInALinkGroupBlockTheBatchBeforeAnyReadOrWrite() {
        var memory = settings(6, 928);
        memory.putShort(394, (short) 3).putShort(494, (short) 0);
        var baseline = snapshot("DSP206", memory);
        var result = applier.apply(session, baseline, changes(baseline, gain(4, -6), gain(5, -2)));
        assertFalse(result.ok());
        assertTrue(writes.isEmpty());
        assertEquals(ApplyResult.Status.BLOCKED, result.entries().getLast().status());
        assertTrue(result.entries().getLast().detail().toLowerCase().contains("link"));
    }

    @Test void verifiedLinkedEntryIsRetainedWhenTheNextWriteFails() {
        var memory = settings(6, 928);
        memory.putShort(394, (short) 3).putShort(494, (short) 0);
        var baseline = snapshot("DSP206", memory);
        reads.add(baseline);
        memory.putShort(388, (short) 220).putShort(488, (short) 220);
        var linkedReadback = snapshot("DSP206", memory);
        reads.add(linkedReadback);
        reads.add(linkedReadback);
        var result = applier.apply(session, baseline, changes(baseline, gain(4, -6), gain(6, -3), gain(5, -6)));
        assertFalse(result.ok());
        assertEquals(List.of(ApplyResult.Status.APPLIED, ApplyResult.Status.FAILED, ApplyResult.Status.APPLIED),
                result.entries().stream().map(ApplyResult.Entry::status).toList());
        assertFalse(result.entries().getLast().writeAttempted());
        assertTrue(reads.isEmpty());
    }

    @Test void anExactTargetStillFailsWhenTheDeviceAlsoChangesAnUnplannedByte() {
        var memory = settings(4, 724);
        var baseline = snapshot("DSP204", memory);
        reads.add(baseline);
        memory.putShort(388, (short) 220).put(30, (byte) 1);
        reads.add(snapshot("DSP204", memory));
        var result = applier.apply(session, baseline, changes(baseline, gain(4, -6), gain(5, -3)));
        assertFalse(result.ok());
        assertEquals(List.of("00 01 04 34 02 DC 00"), writes);
        assertEquals(ApplyResult.Status.FAILED, result.entries().getFirst().status());
        assertEquals(ApplyResult.Status.NOT_ATTEMPTED, result.entries().getLast().status());
        assertTrue(result.error().contains("readback"), result::error);
    }

    @Test void aChangedLinkGroupInTheFreshDumpPreventsWrites() {
        var memory = settings(4, 724);
        var baseline = snapshot("DSP204", memory);
        memory.putShort(394, (short) 3).putShort(494, (short) 0);
        reads.add(snapshot("DSP204", memory));
        var result = applier.apply(session, baseline, changes(baseline, gain(4, -6)));
        assertFalse(result.ok());
        assertTrue(writes.isEmpty());
        assertTrue(result.error().contains("baseline"), result::error);
        assertTrue(reads.isEmpty());
    }

    private static ByteBuffer settings(int outputs, int size) {
        var result = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        for (int channel = 0; channel < 2; channel++) {
            result.putShort(148 + 140 * channel, (short) 280);
            result.putShort(154 + 140 * channel, (short) (1 << channel));
        }
        for (int channel = 0; channel < outputs; channel++) {
            result.putShort(388 + 100 * channel, (short) 280);
            result.putShort(394 + 100 * channel, (short) (1 << channel));
        }
        return result;
    }

    private static Snapshot snapshot(String model, ByteBuffer memory) {
        return snapshot(model, "V0104", memory);
    }

    private static Snapshot snapshot(String model, String firmware, ByteBuffer memory) {
        var blocks = new TreeMap<Integer, ProxyResponse>();
        for (int offset = 0; offset < memory.capacity(); offset += 50) {
            int size = Math.min(50, memory.capacity() - offset);
            int index = offset / 50;
            byte[] payload = new byte[size + 5];
            payload[0] = 1;
            payload[2] = (byte) (size + 2);
            payload[3] = 0x24;
            payload[4] = (byte) index;
            System.arraycopy(memory.array(), offset, payload, 5, size);
            blocks.put(index, new ProxyResponse(DspFrameCodec.encode(payload), payload, true));
        }
        return new Snapshot(new DeviceIdentity(model, model + " " + firmware, blocks.lastKey()), blocks);
    }

    private static ParameterChange gain(int channel, double db) {
        return new ParameterChange(channel, ParameterKind.GAIN, db);
    }

    private static ChangeRequest changes(Snapshot baseline, ParameterChange... values) {
        return new ChangeRequest(baseline.identity().version(), List.of(values));
    }
}
