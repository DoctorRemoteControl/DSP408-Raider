package de.drremote.dsp408.snapshot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.drremote.dsp408.model.DeviceIdentity;
import de.drremote.dsp408.parameters.BlockData;
import de.drremote.dsp408.parameters.FilterCatalog;
import de.drremote.dsp408.parameters.ParameterKind;
import de.drremote.dsp408.parameters.ReadLocation;
import de.drremote.dsp408.parameters.TestToneCatalog;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;

/** Read-only view of ordinary DSP408 settings mapped by the v1.05 editor. */
final class Dsp408V0104Readback {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final int BLOCK_RESPONSE_HEADER_BYTES = 5;
    private static final int MATRIX_GAIN_RAW_MAX = 280;
    private static final String BUNDLED_CATALOG = "/dsp/DspLib-408.json";
    private static final String UNKNOWN = "unknown";

    private Dsp408V0104Readback() { }

    static String describe(BlockData data, Path library) throws IOException {
        JsonNode catalog = loadClassicCatalog(library);

        StringBuilder report = new StringBuilder("## Channel links\n\n")
                .append("Peer lists require a complete, valid bank. Stored masks are the original channel words.\n")
                .append("Read positions use zero-based offsets in block data.\n\n")
                .append("| Channel | Linked peers | Mask owner | Stored mask | Read position |\n")
                .append("| --- | --- | --- | --- | --- |\n");
        JsonNode linking = catalog.at("/parameters/linking/read");
        appendLinks(report, data, linking.path("input_masks"), 0, 4);
        appendLinks(report, data, linking.path("output_masks"), 4, 8);

        report.append("\n## Global settings\n\n")
                .append("Bypass rows list channels with the global flag set. Individual band bypasses have their own masks.\n\n")
                .append("| Setting | Value | Raw word | Read position |\n")
                .append("| --- | --- | --- | --- |\n");
        JsonNode delay = catalog.at("/parameters/delay/read/unit_selector_readback");
        Field unit = readWord(data, delay);
        JsonNode unitNames = catalog.at("/parameters/delay/write/unit_selector/value_mapping");
        String unitName = unit.raw().isPresent()
                ? unitNames.path("0x%02X".formatted(unit.raw().getAsInt())).asText(UNKNOWN) : UNKNOWN;
        appendSetting(report, "Delay display unit", unitName, unit);
        appendBypass(report, catalog, data, "Input PEQ global bypass", "/parameters/peq_input/read/global_bypass", 0, 4);
        appendBypass(report, catalog, data, "Output PEQ global bypass", "/parameters/peq_output/read/global_bypass", 4, 8);
        appendBypass(report, catalog, data, "Input GEQ global bypass", "/parameters/geq_input/read/bypass", 0, 4);
        appendTestTone(report, data, catalog);

        appendMatrix(report, data, catalog);
        appendCrossover(report, data, catalog);
        return report.append('\n').toString();
    }

    static String describeV0104p(BlockData data, Path library) throws IOException {
        JsonNode catalog = loadClassicCatalog(library);
        var report = new StringBuilder("Stored settings (read-only).\n");
        appendCrossover(report, data, catalog);
        DynamicsReadback.appendDsp408(report, data, catalog);
        appendTestToneHeading(report);
        appendTestTone(report, data, catalog);
        return report.append('\n').toString();
    }

    static String describeCompact(BlockData data, DeviceIdentity identity, Path library) throws IOException {
        var catalog = loadClassicCatalog(library);
        var filters = new FilterCatalog(catalog);
        var report = new StringBuilder();
        appendCompactMatrix(report, data, identity.compactOutputCount());
        appendCrossoverHeader(report);
        for (int input = 0; input < 2; input++) {
            appendCompactChannel(report, filters, data, channelName(input), 142 + 140 * input);
        }
        for (int output = 0; output < identity.compactOutputCount(); output++) {
            appendCompactChannel(report, filters, data, channelName(4 + output), 310 + 100 * output);
        }
        CompactPeqReadback.append(report, data, identity.compactOutputCount(), catalog);
        DynamicsReadback.appendCompact(report, data, identity.compactOutputCount(), catalog);
        appendCompactTestTone(report, data, catalog, identity);
        return report.append('\n').toString();
    }

    private static void appendCompactChannel(StringBuilder report, FilterCatalog filters, BlockData data,
                                             String channel, int address) {
        appendFilter(report, filters, channel, "High-pass",
                readCompactField(data, address, 2), readCompactField(data, address + 4, 1));
        appendFilter(report, filters, channel, "Low-pass",
                readCompactField(data, address + 2, 2), readCompactField(data, address + 5, 1));
    }

    private static Field readCompactField(BlockData data, int address, int width) {
        var location = new ReadLocation(address / 50, address % 50, width, 0);
        return new Field(location, location.raw(data));
    }

    static JsonNode loadClassicCatalog(Path library) throws IOException {
        JsonNode catalog = loadCatalog(library);
        if (catalog == null || !"DSP408 V0104".equalsIgnoreCase(catalog.at("/device/protocol_version_observed").asText())) {
            throw new IOException("Field library does not describe DSP408 V0104");
        }
        return catalog;
    }

    private static JsonNode loadCatalog(Path library) throws IOException {
        if (library != null) {
            return MAPPER.readTree(library.toFile());
        }
        try (var input = Dsp408V0104Readback.class.getResourceAsStream(BUNDLED_CATALOG)) {
            if (input == null) {
                throw new IOException("Missing bundled DSP408 field library");
            }
            return MAPPER.readTree(input);
        }
    }

    private static void appendTestTone(StringBuilder report, BlockData data, JsonNode catalog) throws IOException {
        JsonNode read = catalog.at("/parameters/test_tone_generator/read");
        var labels = new TestToneCatalog(catalog);
        String blockHex = read.path("block_hex").asText();
        Field source = readField(data, read.at("/field_locations/source"), 2, -1, blockHex);
        Field frequency = readField(data, read.at("/field_locations/sine_frequency_raw"), 2, -1, blockHex);
        appendTestToneRows(report, labels, source, frequency);
    }

    private static void appendCompactTestTone(StringBuilder report, BlockData data, JsonNode catalog,
                                              DeviceIdentity identity) throws IOException {
        var mapping = catalog.at("/parameters/compact_classic_test_tone/read/profiles").path(identity.profile());
        if (mapping.isMissingNode()) return;
        int block = mapping.path("block").asInt(-1);
        int size = mapping.path("data_bytes").asInt(-1);
        int sourceAt = mapping.path("source_data_offset").asInt(-1);
        int selectorAt = mapping.path("sine_selector_data_offset").asInt(-1);
        if (block != identity.lastBlock() || size != identity.compactFinalBlockSize()
                || sourceAt < 0 || sourceAt > size - 4 || selectorAt != sourceAt + 2) {
            throw new IOException("Invalid compact test-tone read position for " + identity.version());
        }
        appendTestToneHeading(report);
        appendTestToneRows(report, new TestToneCatalog(catalog), readCompactField(data, block * 50 + sourceAt, 2),
                readCompactField(data, block * 50 + selectorAt, 2));
    }

    private static void appendTestToneHeading(StringBuilder report) {
        report.append("\n## Test tone\n\n")
                .append("| Setting | Value | Raw word | Read position |\n")
                .append("| --- | --- | --- | --- |\n");
    }

    private static void appendTestToneRows(StringBuilder report, TestToneCatalog labels, Field source, Field frequency) {
        int sourceRaw = source.raw().orElse(-1);
        int selector = frequency.raw().orElse(-1);
        appendSetting(report, "Test tone source",
                sourceRaw < 0 ? UNKNOWN : sourceRaw > TestToneCatalog.SOURCE_MAX ? "invalid" : labels.source(sourceRaw),
                source);
        appendSetting(report, "Stored test tone sine frequency",
                selector < 0 ? UNKNOWN : selector > TestToneCatalog.SINE_SELECTOR_MAX ? "invalid" : labels.frequency(selector),
                frequency);
    }

    private static void appendLinks(StringBuilder report, BlockData data,
                                    JsonNode locations, int groupStart, int groupSize) throws IOException {
        List<Field> words = new ArrayList<>(groupSize);
        for (int i = 0; i < groupSize; i++) {
            words.add(readWord(data, locations.path(channelName(groupStart + i))));
        }
        boolean valid = completeLinkBank(words);
        for (int i = 0; i < groupSize; i++) {
            Field stored = words.get(i);
            int owner = valid ? maskOwner(words, i) : -1;
            String peers = UNKNOWN;
            String ownerName = "--";
            if (owner >= 0) {
                int mask = words.get(owner).raw().getAsInt();
                peers = channelNamesInMask(groupStart, groupSize, mask & ~(1 << i));
                ownerName = channelName(groupStart + owner);
            }
            report.append("| %s | %s | %s | %s | %s |\n".formatted(
                    channelName(groupStart + i), peers, ownerName, stored.hex(), stored.position()));
        }
    }

    private static boolean completeLinkBank(List<Field> words) {
        int assigned = 0;
        for (int row = 0; row < words.size(); row++) {
            OptionalInt raw = words.get(row).raw();
            if (raw.isEmpty()) return false;
            int mask = raw.getAsInt();
            if (mask == 0) continue;
            int owner = 1 << row;
            // The first member owns the mask. Followers have zero, and groups cannot overlap.
            if ((mask & owner) == 0 || (mask & (owner - 1)) != 0 || (mask & assigned) != 0) return false;
            assigned |= mask;
        }
        return assigned == (1 << words.size()) - 1;
    }

    private static int maskOwner(List<Field> words, int channel) {
        int selfBit = 1 << channel;
        for (int owner = 0; owner <= channel; owner++) {
            if ((words.get(owner).raw().getAsInt() & selfBit) != 0) return owner;
        }
        throw new IllegalStateException("A validated link bank must contain every channel");
    }

    private static void appendBypass(StringBuilder report, JsonNode catalog, BlockData data,
                                     String label, String pointer, int groupStart, int groupSize) throws IOException {
        Field word = readWord(data, catalog.at(pointer));
        String value = word.raw().isPresent()
                ? channelNamesInMask(groupStart, groupSize, word.raw().getAsInt()) : UNKNOWN;
        appendSetting(report, label, value, word);
    }

    private static void appendMatrix(StringBuilder report, BlockData data, JsonNode catalog) throws IOException {
        JsonNode routes = catalog.at("/parameters/matrix_routing/read/predicted_full_read_map/outputs");
        JsonNode gains = catalog.at("/parameters/matrix_crosspoint_gain/read/predicted_full_read_map");
        report.append("\n## Matrix routing and gain\n\n")
                .append("Bits 0–3 of the route word select InA–InD. Gains show the stored settings for every input.\n\n")
                .append("| Output | Active inputs | Route word | Route position | InA gain | InB gain | InC gain | InD gain |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- |\n");
        for (int output = 4; output < 12; output++) {
            String name = channelName(output);
            Field route = readWord(data, routes.path(name));
            String inputs = route.raw().isPresent() ? channelNamesInMask(0, 4, route.raw().getAsInt()) : UNKNOWN;
            report.append("| %s | %s | %s | %s |".formatted(name, inputs, route.hex(), route.position()));
            JsonNode outputGains = gains.path(name);
            for (int input = 0; input < 4; input++) {
                // The matrix gain map describes u16le words without a per-location length.
                Field gain = readWord(data, outputGains.path(channelName(input)), 2);
                report.append(" ").append(matrixGain(gain.raw())).append(" |");
            }
            report.append('\n');
        }
    }

    private static void appendCompactMatrix(StringBuilder report, BlockData data, int outputs) {
        report.append("\n## Matrix routing and gain\n\n")
                .append("Bits 0–1 select InA and InB. The route word retains all stored bits.\n\n")
                .append("| Output | Active inputs | Route word | Route position | InA gain | InB gain |\n")
                .append("| --- | --- | --- | --- | --- | --- |\n");
        for (int output = 0; output < outputs; output++) {
            int block = 6 + 2 * output;
            var location = new ReadLocation(block, 4, 2, 0);
            Field route = new Field(location, location.raw(data));
            String inputs = route.raw().isPresent() ? channelNamesInMask(0, 2, route.raw().getAsInt()) : UNKNOWN;
            var inA = new ReadLocation(block, 6, 2, 0).raw(data);
            var inB = new ReadLocation(block, 8, 2, 0).raw(data);
            report.append("| %s | %s | %s | %s | %s | %s |\n".formatted(
                    channelName(4 + output), inputs, route.hex(), route.position(), matrixGain(inA), matrixGain(inB)));
        }
    }

    private static void appendCrossover(StringBuilder report, BlockData data, JsonNode catalog) throws IOException {
        var filters = new FilterCatalog(catalog);
        JsonNode read = catalog.at("/parameters/crossover/read");
        JsonNode outputs = read.at("/full_output_read_map/outputs");
        JsonNode inputs = read.at("/full_input_read_map/inputs");
        appendCrossoverHeader(report);
        for (int channel = 0; channel < 12; channel++) {
            String name = channelName(channel);
            JsonNode fields = (channel < 4 ? inputs : outputs).path(name);
            if (channel < 4 && fields.isMissingNode()) {
                fields = (channel == 0 ? read.path("input_observations")
                        : read.path("predicted_input_read_maps")).path(name);
            }
            JsonNode hpMode = fields.has("high_pass_mode")
                    ? fields.path("high_pass_mode") : fields.path("high_pass_slope_or_mode");
            appendFilter(report, filters, name, "High-pass",
                    readField(data, fields.path("high_pass_frequency"), 2, 2), readField(data, hpMode, 1, 1));
            appendFilter(report, filters, name, "Low-pass",
                    readField(data, fields.path("low_pass_frequency"), 2, 2),
                    readField(data, fields.path("low_pass_mode"), 1, 1));
        }
    }

    private static void appendCrossoverHeader(StringBuilder report) {
        report.append("\n## Crossover\n\n")
                .append("A bypassed filter retains its frequency. A zero mode supplies no slope.\n\n")
                .append("| Channel | Filter | Frequency | State | Slope | Raw frequency | Raw mode | Frequency position | Mode position |\n")
                .append("| --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
    }

    private static void appendFilter(StringBuilder report, FilterCatalog filters, String channel,
                                     String label, Field frequency, Field mode) {
        int frequencyRaw = frequency.raw().orElse(-1);
        String display = UNKNOWN;
        if (frequencyRaw >= 0) {
            display = frequencyRaw <= FilterCatalog.FREQUENCY_RAW_MAX
                    ? FilterCatalog.formatFrequency(filters.v0104FrequencyHz(frequencyRaw)) : "invalid";
        }
        int selector = mode.raw().orElse(-1);
        String state = UNKNOWN;
        String slope = "--";
        if (selector == 0) {
            state = "bypass";
        } else if (selector >= 1 && selector <= FilterCatalog.CROSSOVER_MODE_RAW_MAX) {
            state = "active";
            slope = filters.crossoverSlopeByRaw(selector);
        } else if (selector > FilterCatalog.CROSSOVER_MODE_RAW_MAX) {
            state = "invalid";
        }
        report.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s |\n".formatted(
                channel, label, display, state, slope, frequency.hex(), mode.hex(), frequency.position(), mode.position()));
    }

    private static String matrixGain(OptionalInt word) {
        if (word.isEmpty()) {
            return UNKNOWN;
        }
        int raw = word.getAsInt();
        String value = raw > MATRIX_GAIN_RAW_MAX
                ? "invalid" : ParameterKind.GAIN.format(ParameterKind.GAIN.rawToValue(raw));
        return "%s (raw %d)".formatted(value, raw);
    }

    private static String channelName(int index) {
        return index < 4 ? "In" + (char) ('A' + index) : "Out" + (index - 3);
    }

    private static String channelNamesInMask(int groupStart, int groupSize, int mask) {
        List<String> names = new ArrayList<>();
        for (int bit = 0; bit < groupSize; bit++) {
            if ((mask & (1 << bit)) != 0) {
                names.add(channelName(groupStart + bit));
            }
        }
        return names.isEmpty() ? "none" : String.join(" + ", names);
    }

    private static void appendSetting(StringBuilder report, String label, String value, Field word) {
        report.append("| %s | %s | %s | %s |\n".formatted(label, value, word.hex(), word.position()));
    }

    private static Field readWord(BlockData data, JsonNode descriptor) throws IOException {
        return readWord(data, descriptor, -1);
    }

    private static Field readWord(BlockData data, JsonNode descriptor, int defaultWidth) throws IOException {
        return readField(data, descriptor, 2, defaultWidth);
    }

    private static Field readField(BlockData data, JsonNode descriptor, int expectedWidth, int defaultWidth)
            throws IOException {
        return readField(data, descriptor, expectedWidth, defaultWidth, "");
    }

    private static Field readField(BlockData data, JsonNode descriptor, int expectedWidth, int defaultWidth,
                                   String inheritedBlockHex) throws IOException {
        if (descriptor.isMissingNode()) {
            return new Field(null, OptionalInt.empty());
        }
        String blockHex = descriptor.path("block_hex").asText(inheritedBlockHex).replaceFirst("^0[xX]", "");
        int payloadOffset = descriptor.path("offset_dec").asInt(-1);
        int width = descriptor.has("length") ? descriptor.path("length").asInt(-1) : defaultWidth;
        try {
            int block = Integer.parseInt(blockHex, 16);
            int dataLength = block == 0x1C ? 48 : 50;
            if (block < 0 || block > 0x1C || width != expectedWidth || payloadOffset < BLOCK_RESPONSE_HEADER_BYTES
                    || payloadOffset > BLOCK_RESPONSE_HEADER_BYTES + dataLength - width) {
                throw new IllegalArgumentException("Field has an unexpected width or lies outside the V0104 block");
            }
            var location = new ReadLocation(block, payloadOffset - BLOCK_RESPONSE_HEADER_BYTES, width, 0);
            return new Field(location, location.raw(data));
        } catch (IllegalArgumentException invalidLocation) {
            throw new IOException("Invalid V0104 read position at block " + blockHex + " payload offset " + payloadOffset,
                    invalidLocation);
        }
    }

    private record Field(ReadLocation location, OptionalInt raw) {
        String hex() {
            if (raw.isEmpty()) {
                return "--";
            }
            return (location.width() == 1 ? "0x%02X" : "0x%04X").formatted(raw.getAsInt());
        }

        String position() {
            return location == null ? UNKNOWN : "0x%02X+0x%02X/%d".formatted(
                    location.block(), location.dataOffset(), location.width());
        }
    }
}
