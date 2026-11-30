package de.drremote.dsp408.fir;

import de.drremote.dsp408.protocol.DspPayloads;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class Fir408MemoryTest {
    @Test void decodesCapturedMemoryWithoutScriptRuntimeOrConnection() {
        byte[] memory = new byte[1556];
        byte[] name = "Main A".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(name,0,memory,16,name.length);
        memory[16+130]=0x18; memory[16+131]=1; // gain raw 280 -> 0 dB
        String report=Fir408Memory.decode(memory);
        assertTrue(report.contains("| InA | Main A | +0.0dB |"));
        assertTrue(report.contains("| Out8 |"));
        assertTrue(report.contains("Assembled data bytes: 1556"));
    }

    @Test void rejectsTruncatedOrMissingConfigMemory() {
        assertThrows(IllegalArgumentException.class,() -> Fir408Memory.decode(new byte[1555]));
        assertThrows(IllegalArgumentException.class,() -> Fir408Memory.decode(null));
    }

    @Test void decodesPeqSelectorsWithTheBundledFir408Catalog() {
        byte[] memory = new byte[1556];
        int inputPeq = 16 + 64;
        memory[inputPeq] = 120;
        memory[inputPeq + 2] = 91;
        memory[inputPeq + 4] = 21;
        int outputPeq = 568 + 36;
        memory[outputPeq] = 120;
        memory[outputPeq + 2] = 95;
        memory[outputPeq + 4] = (byte) 0xFF;

        String report = Fir408Memory.decode(memory);
        assertTrue(report.contains("161.2Hz q=1.32 (raw 21, estimate)"), report);
        assertTrue(report.contains("176.8Hz q=unknown"), report);
    }

    @Test void legacyDetailTableShowsConfirmedMuteAndKeepsInvalidScalarsUnknown() {
        byte[] memory=new byte[1556];
        memory[146]=(byte)255;memory[147]=(byte)255;
        memory[150]=(byte)255;memory[151]=(byte)255;
        memory[1432]=9;memory[1434]=(byte)128;
        String report=Fir408Memory.decode(memory);
        String ina=report.lines().filter(line->line.startsWith("| InA |")).findFirst().orElseThrow();
        String ind=report.lines().filter(line->line.startsWith("| InD |")).findFirst().orElseThrow();
        String out8=report.lines().filter(line->line.startsWith("| Out8 |")).findFirst().orElseThrow();
        assertTrue(ina.contains("unknown"),ina);
        assertFalse(ina.contains("6525.5"),ina);assertFalse(ina.contains("682.66"),ina);
        assertTrue(ina.endsWith("| ON |"),ina);
        assertTrue(ind.endsWith("| ON |"),ind);assertTrue(out8.endsWith("| ON |"),out8);
    }

    @Test void reportsRoutesAndEachCrosspointAroundInvalidMatrixGains() {
        byte[] memory = new byte[1556];
        memory[576] = 9; // Out1 routes InA and InD.
        memory[578] = 80;
        memory[580] = 25;
        memory[581] = 1; // Out1/InB raw 281
        memory[582] = (byte) 255;
        memory[583] = (byte) 255;
        memory[584] = 24;
        memory[585] = 1;
        String report = Fir408Memory.decode(memory);
        assertTrue(report.contains("route=0x09 gains=InA=-20.0dB(raw=80) InB=unknown(raw=281) "
                + "InC=unknown(raw=65535) InD=+0.0dB(raw=280)"), report);
        assertTrue(report.contains("| Out8 |"), report);
    }

    @Test void invalidFirRouteWordPreservesGainsAndCannotBecomeARoutePing() {
        byte[] memory = new byte[1556];
        memory[576] = 1;
        memory[577] = 1;
        String report = Fir408Memory.decode(memory);
        assertTrue(report.contains("route=unknown(raw=0x0101) gains=InA=-60.0dB(raw=0)"), report);
        var pings = Fir408Memory.sameValuePings(memory).stream().map(Fir408Memory.PingSpec::name).toList();
        assertFalse(pings.contains("Out1-matrix-route-current"));
        assertTrue(pings.contains("Out2-matrix-route-current"));
    }

    @Test void sameValuePingsExcludeOnlyOutOfRangeMatrixGains() {
        byte[] memory = new byte[1556];
        memory[580] = 25;
        memory[581] = 1;
        var pings = Fir408Memory.sameValuePings(memory).stream()
                .map(Fir408Memory.PingSpec::name).toList();
        assertFalse(pings.contains("Out1-matrix-gain-in2-current"));
        assertTrue(pings.contains("Out1-matrix-gain-in3-current"));
        assertTrue(pings.contains("Out1-matrix-route-current"));
    }

    @Test void sameValuePeqPingsKeepTheCapturedSelectorsExactly() {
        byte[] memory = new byte[1556];
        memory[16 + 64 + 4] = 21;
        memory[568 + 36 + 4] = 35;

        var peq = Fir408Memory.sameValuePings(memory).stream()
                .filter(p -> DspPayloads.command(p.payload()) == 0x33)
                .map(Fir408Memory.PingSpec::payload)
                .toList();

        assertEquals(12, peq.size());
        assertArrayEquals(new byte[]{0, 1, 10, 0x33, 0, 0, 0, 0, 0, 0, 21, 0, 0}, peq.get(0));
        assertArrayEquals(new byte[]{0, 1, 10, 0x33, 4, 0, 0, 0, 0, 0, 35, 0, 0}, peq.get(4));
    }

    @Test void sameValuePingPlanPreservesExistingWriteSetAndExcludesMute() {
        var pings=Fir408Memory.sameValuePings(new byte[1556]);
        assertEquals(112,pings.size());
        assertTrue(pings.stream().noneMatch(p -> DspPayloads.command(p.payload()) == 0x35));
        assertTrue(pings.stream().allMatch(p -> p.payload().length == 3+(p.payload()[2]&0xff)));
    }
}
