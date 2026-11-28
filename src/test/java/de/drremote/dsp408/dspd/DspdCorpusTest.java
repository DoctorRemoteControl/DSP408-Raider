package de.drremote.dsp408.dspd;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

class DspdCorpusTest {
    @ParameterizedTest
    @ValueSource(strings = {"legacy-offline.dspd", "offline-check.dspd", "offline-parameters.dspd", "offline-run.dspd"})
    void distributedExamplesPassStaticChecking(String example) throws Exception {
        var result = DspdCompiler.compile(Files.readString(Path.of("examples", example)));
        assertTrue(result.ok(), () -> result.diagnostics().toString());
    }
}
