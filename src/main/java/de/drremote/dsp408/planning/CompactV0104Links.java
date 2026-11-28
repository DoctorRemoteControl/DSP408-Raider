package de.drremote.dsp408.planning;

import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.ParameterDefinition;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ParameterProfile;
import de.drremote.dsp408.parameters.ReadLocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class CompactV0104Links {
    private CompactV0104Links() { }

    static List<ParameterDefinition> members(ParameterProfile profile, BlockData data, ParameterDefinition parameter) {
        boolean input = parameter.channelIndex() < 4;
        var channels = profile.definitions().stream()
                .filter(candidate -> candidate.kind() == parameter.kind() && (candidate.channelIndex() < 4) == input)
                .sorted(Comparator.comparingInt(ParameterDefinition::channelIndex))
                .toList();
        int[] masks = new int[channels.size()];
        int physicalBits = (1 << masks.length) - 1;
        for (int index = 0; index < masks.length; index++) {
            var gain = profile.definition(channels.get(index).channelIndex(), ParameterKind.GAIN).readLocation();
            int address = gain.block() * 50 + gain.dataOffset() + 6;
            var raw = new ReadLocation(address / 50, address % 50, 2, 0).raw(data);
            if (raw.isEmpty()) return List.of();
            masks[index] = raw.getAsInt() & physicalBits;
        }
        int mask = effectiveMask(masks, channels.indexOf(parameter));
        var members = new ArrayList<ParameterDefinition>();
        for (int index = 0; index < masks.length; index++) {
            if ((mask & (1 << index)) == 0) continue;
            if (effectiveMask(masks, index) != mask) return List.of();
            members.add(channels.get(index));
        }
        return members;
    }

    private static int effectiveMask(int[] masks, int index) {
        int self = 1 << index;
        if ((masks[index] & self) != 0) return masks[index];
        // Linked followers may have a zero word and inherit the earlier owner's mask.
        for (int owner = 0; owner < index; owner++) {
            if ((masks[owner] & self) != 0) return masks[owner];
        }
        return 0;
    }
}
