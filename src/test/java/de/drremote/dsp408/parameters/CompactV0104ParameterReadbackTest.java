package de.drremote.dsp408.parameters;

import de.drremote.dsp408.planning.ChangePlanner;
import de.drremote.dsp408.planning.ChangeRequest;
import de.drremote.dsp408.planning.ParameterChange;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompactV0104ParameterReadbackTest {
    @ParameterizedTest
    @CsvSource({"DSP204 V0104,4,724,696,688", "DSP206 V0104,6,928,896,888",
            "DSP204 V0104P,4,724,696,688", "DSP206 V0104P,6,928,896,888"})
    void readsPhysicalChannelsAndBlocksPlansForAbsentChannels(String version, int outputs,
                                                                   int bytes, int mute, int lastGain) {
        var memory = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN);
        memory.putShort(148, (short) 80);
        memory.putShort(152, (short) 96);
        memory.putShort(lastGain, (short) 280);
        memory.putShort(lastGain + 6, (short) (1 << (outputs - 1)));
        for (int output = 0; output < outputs - 1; output++)
            memory.putShort(394 + 100 * output, (short) (1 << output));
        memory.putShort(lastGain + 4, (short) 240);
        memory.putShort(mute, (short) 2);
        memory.putShort(mute + 2, (short) (1 << (outputs - 1)));
        var data = BlockData.ofMemory(memory.array());
        var profile = ParameterProfiles.forVersion(version).orElseThrow();
        assertEquals(version, profile.version());
        assertEquals(3 * (2 + outputs), profile.definitions().size());
        assertEquals(List.of("InA", "InB"), profile.definitions().stream()
                .map(ParameterDefinition::channel).filter(name -> name.startsWith("In")).distinct().toList());
        int last = 3 + outputs;
        assertEquals("Out" + outputs, profile.definition(last, ParameterKind.GAIN).channel());
        assertEquals(-20.0, profile.definition(0, ParameterKind.GAIN).read(data).value());
        assertEquals(1.0, profile.definition(0, ParameterKind.DELAY).read(data).value());
        assertEquals(1.0, profile.definition(1, ParameterKind.MUTE).read(data).value());
        assertEquals(0.0, profile.definition(last, ParameterKind.GAIN).read(data).value());
        assertEquals(2.5, profile.definition(last, ParameterKind.DELAY).read(data).value());
        assertEquals(1.0, profile.definition(last, ParameterKind.MUTE).read(data).value());
        var request = new ChangeRequest(version, List.of(new ParameterChange(last, ParameterKind.GAIN, -6),
                new ParameterChange(2, ParameterKind.MUTE, 0),
                new ParameterChange(last + 1, ParameterKind.GAIN, -6)));
        var plan = ChangePlanner.plan(version, data, request);
        assertEquals(2, plan.blockedCount());
        assertEquals(outputs + 1, Byte.toUnsignedInt(plan.entries().getFirst().payload()[4]));
        assertTrue(plan.entries().get(1).reason().contains("InC"));
        assertTrue(plan.entries().get(2).reason().contains("Out" + (outputs + 1)));
        assertEquals(0, plan.entries().get(1).payload().length);
        assertEquals(0, plan.entries().get(2).payload().length);
    }
}
