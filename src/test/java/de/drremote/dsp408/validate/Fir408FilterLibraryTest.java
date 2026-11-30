package de.drremote.dsp408.validate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Fir408FilterLibraryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HexFormat HEX = HexFormat.of();

    @Test
    void bothEditorsShareDelayAndPeqScalesWhileTheirDumpLayoutsDiffer() throws IOException {
        JsonNode dsp = JSON.readTree(Path.of("DspLib-408.json").toFile());
        JsonNode fir = JSON.readTree(Path.of("DspLib-408-fir.json").toFile());
        JsonNode dspDelay = dsp.at("/value_models/delay/editor_control");
        JsonNode firDelay = fir.at("/value_models/delay/editor_control");
        for (String key : new String[]{"channel_count", "raw_per_ms", "meters_per_ms", "feet_per_meter", "raw_range",
                "display_fraction_digits", "typed_rounding_mode", "typed_feet"}) {
            assertEquals(firDelay.get(key), dspDelay.get(key), key);
        }
        for (String direction : new String[]{"read", "write"}) {
            String path = "/parameters/delay/" + direction + "/field_mappings";
            for (String unit : new String[]{"delay_ms", "delay_m", "delay_ft"}) {
                for (String key : new String[]{"raw_to_gui", "gui_to_raw"}) {
                    String field = path + "/" + unit + "/" + key;
                    assertEquals(fir.at(field), dsp.at(field), field);
                }
            }
        }

        JsonNode dspUnit = dsp.at("/parameters/delay/read/unit_selector_readback");
        assertEquals(1440, configOffset("0x" + dspUnit.path("block_hex").asText(), dspUnit.path("offset_dec").asInt()));
        assertEquals(1560, fir.at("/parameters/delay/read/unit_selector_readback/editor_expected_absolute_offset").asInt());

        assertEquals(dsp.at("/value_models/peq_q/nominal_display"),
                fir.at("/value_models/peq_q/nominal_display"));
        JsonNode dspFrequency = dsp.at("/value_models/peq_frequency");
        JsonNode firFrequency = fir.at("/value_models/peq_frequency/editor_v112_formula");
        assertEquals(dspFrequency.path("reference_raw").asInt(), firFrequency.path("reference_raw").asInt());
        assertEquals(dspFrequency.path("reference_hz").asDouble(), firFrequency.path("reference_hz").asDouble());
        assertEquals(dspFrequency.path("exponential_base").asDouble(), firFrequency.path("exponent_base").asDouble());
        assertEquals(dsp.at("/enums/peq_types"), fir.at("/enums/peq_types"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void normalizeKneeTextBeforeComparingToTheCurrentSlider(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        for (String name : new String[]{"limiter", "compressor"}) {
            JsonNode knee = catalog.at("/value_models/" + name + "/editor_knee");
            assertEquals("toward_zero", knee.path("typed_rounding_mode").asText());
            assertTrue(knee.path("redundant_change_check").asText().contains("2 * normalized_db"));
            JsonNode examples = knee.path("typed_examples");
            assertEquals(4, examples.size());
            assertKneeExample(examples.get(0), 3.2, 3.0, 6, 6, false);
            assertKneeExample(examples.get(1), 3.51, 3.51, 7, 3, true);
            assertKneeExample(examples.get(2), 3.79, 3.7, 7, 3, true);
            assertKneeExample(examples.get(3), 3.79, 3.7, 3, 3, false);
        }
    }

    private static void assertKneeExample(JsonNode example, double entered, double normalized,
                                          int current, int result, boolean sliderChanged) {
        assertEquals(entered, example.path("entered_db").asDouble());
        assertEquals(normalized, example.path("normalized_db").asDouble());
        assertEquals(current, example.path("current_raw").asInt());
        assertEquals(result, example.path("result_raw").asInt());
        assertEquals(sliderChanged, example.path("slider_changed").booleanValue());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void delayMatchesTheEditorsThreeUnitsAndDumpBoundary(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        JsonNode delay = catalog.at("/value_models/delay");
        JsonNode editor = delay.path("editor_control");
        assertEquals(96, editor.path("raw_per_ms").asInt());
        assertEquals(65280, editor.at("/raw_range/1").asInt());
        assertEquals(0.3435, editor.path("meters_per_ms").asDouble());
        assertEquals(3.2808, editor.path("feet_per_meter").asDouble());
        double feetPerMs = editor.path("meters_per_ms").asDouble() * editor.path("feet_per_meter").asDouble();
        double displayedMax = Math.round(680 * feetPerMs * 1000) / 1000.0;
        assertEquals(displayedMax, delay.at("/units/ft/1").asDouble());
        assertEquals(3, editor.path("display_fraction_digits").asInt());
        JsonNode feetInput = editor.path("typed_feet");
        assertEquals("09 FF C8 7C 3D 3B 0F 9C FD 3F", feetInput.path("factor_extended80_le").asText());
        BigDecimal feetToMeters = new BigDecimal(feetInput.path("factor_decimal").asText());
        BigDecimal typed = new BigDecimal(Double.parseDouble("1.1269548"));
        int typedRaw = typed.multiply(BigDecimal.valueOf(96000))
                .divide(BigDecimal.valueOf(343.5), MathContext.DECIMAL128)
                .multiply(feetToMeters)
                .intValue();
        assertEquals(95, typedRaw);
        assertEquals(typedRaw, feetInput.at("/boundary_example/raw").asInt());
        for (String direction : new String[]{"read", "write"}) {
            JsonNode mappings = catalog.at("/parameters/delay/" + direction + "/field_mappings");
            assertEquals("ft = (raw / 96.0) * 1.1269548", mappings.at("/delay_ft/raw_to_gui").asText());
            assertEquals("raw = clamp(trunc(ft * 96.0 * 1000.0 / 343.5 * " + feetToMeters + "), 0, 65280)",
                    mappings.at("/delay_ft/gui_to_raw").asText());
            assertEquals("raw = clamp(trunc(ms * 96.0), 0, 65280)", mappings.at("/delay_ms/gui_to_raw").asText());
        }
        JsonNode selector = catalog.at("/parameters/delay/read/unit_selector_readback");
        int toneSource = catalog.at("/parameters/test_tone_generator/read/editor_expected_dump_fields/source_absolute_offset")
                .asInt();
        assertEquals(1556, toneSource);
        assertEquals(toneSource + 4, selector.path("editor_expected_absolute_offset").asInt());
        assertEquals("u16le", selector.path("editor_expected_raw_type").asText());
        assertEquals("confirmed_in_editor_v112_device_readback_unverified", selector.path("status").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void dynamicsUseSignedTruncationBeforeTheThresholdBias(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        for (String parameter : new String[]{"gate", "limiter", "input_compressor"}) {
            int maximum = parameter.equals("gate") ? 180 : 220;
            for (String direction : new String[]{"read", "write"}) {
                JsonNode mappings = catalog.at("/parameters/" + parameter + "/" + direction + "/field_mappings");
                assertEquals("raw = clamp(180 + trunc(2.0 * db), 0, " + maximum + ")",
                        mappings.at("/threshold/gui_to_raw").asText());
                if (maximum == 220) {
                    assertEquals("enum16", mappings.at("/ratio/type").asText());
                    assertEquals("raw = clamp(trunc(db), 0, 12)", mappings.at("/knee/gui_to_raw").asText());
                }
            }
        }
        JsonNode control = catalog.at("/value_models/gate/editor_threshold");
        assertEquals(-60.3, control.at("/typed_example/db").asDouble());
        assertEquals(60, control.at("/typed_example/raw").asInt());
        JsonNode context = catalog.at("/parameters/input_compressor/write/field_layout/type_context_u8");
        assertTrue(context.path("editor_preserves_current_byte").asBoolean());
        JsonNode cutoffs = catalog.at("/value_models/compressor/ratio/editor_typed_entry/denominator_cutoffs_in_raw_order");
        JsonNode labels = catalog.at("/enums/compressor_ratios");
        assertEquals(16, cutoffs.size());
        assertEquals(labels.size(), cutoffs.size());
        for (int raw = 0; raw < 15; raw++) {
            assertEquals(Double.parseDouble(labels.get(raw).asText().substring(2)), cutoffs.get(raw).asDouble());
        }
        assertEquals("Limit", labels.get(15).asText());
        assertEquals(20.1, cutoffs.get(15).asDouble());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void filterAndMatrixModelsMatchTheFirSelectorAndWireLayout(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        JsonNode q = catalog.at("/value_models/peq_q");
        JsonNode display = q.path("nominal_display");
        assertEquals("rounded_octave_steps", display.path("model").asText());
        assertEquals(16, display.path("reference_raw").asInt());
        assertEquals(1, display.path("reference_q").asInt());
        assertEquals(12, display.path("steps_per_octave").asInt());
        assertEquals(20, display.path("two_decimals_through_raw").asInt());
        assertEquals(61, display.path("one_decimal_through_raw").asInt());
        JsonNode inverse = q.path("selector_inverse");
        assertEquals(128.0, inverse.path("maximum_q").asDouble());
        assertEquals(1.0596, inverse.path("exponent_base").asDouble());
        assertEquals(100, inverse.path("maximum_selector").asInt());
        assertEquals("%1.10f", inverse.path("fraction_test_format").asText());
        for (double[] anchor : new double[][]{{1.3, 21}, {2.9, 35}}) {
            double position = Math.log(inverse.path("maximum_q").asDouble() / anchor[0])
                    / Math.log(inverse.path("exponent_base").asDouble());
            String formatted = String.format(Locale.ROOT, inverse.path("fraction_test_format").asText(), position);
            int rounded = (int) position + (formatted.charAt(formatted.indexOf('.') + 1) > '4' ? 1 : 0);
            assertEquals((int) anchor[1], inverse.path("maximum_selector").asInt() - rounded);
        }

        JsonNode frequency = catalog.at("/value_models/peq_frequency/editor_v112_formula");
        int referenceRaw = frequency.path("reference_raw").asInt();
        double referenceHz = frequency.path("reference_hz").asDouble();
        double base = frequency.path("exponent_base").asDouble();
        assertEquals(1.023373891996775, base);
        assertEquals(170, referenceRaw);
        assertEquals(1000.0, referenceHz);
        for (int raw = 0; raw <= 300; raw++) {
            double hz = referenceHz * Math.pow(base, raw - referenceRaw);
            double inverseRaw = referenceRaw + Math.log(hz / referenceHz) / Math.log(base);
            assertEquals(raw, inverseRaw, 1e-10);
        }

        String slopes = catalog.at("/parameters/crossover/ui/slope_enum_ref").asText();
        assertEquals("BL -6", catalog.path("enums").path(slopes).get(1).asText());
        for (String direction : new String[]{"read", "write"}) {
            JsonNode gain = catalog.at("/parameters/matrix_crosspoint_gain/" + direction);
            assertEquals("matrix_crosspoint_gain", gain.path("value_model").asText());
            assertEquals("u16le", gain.path("raw_type").asText());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void limiterWordAndGeneratorRecordsKeepTheirBoundaries(String library) throws IOException {
        JsonNode parameters = parameters(library);
        JsonNode limiter = parameters.path("limiter").path("read");
        JsonNode out6 = limiter.at("/output_locations/Out6");
        JsonNode capture = fixture().path("out6_limiter");
        JsonNode ratio = out6.path("ratio");
        assertEquals(capture.path("ratio_block").asText(), ratio.path("block_hex").asText());
        assertEquals(capture.path("ratio_payload_offset").asInt(), ratio.path("offset_dec").asInt());
        assertEquals(54, ratio.path("high_byte_offset_dec").asInt());
        assertEquals(2, ratio.path("length").asInt());
        assertEquals(2, limiter.at("/record_layout/ratio_u16le/width_bytes").asInt());
        assertEquals(0, readWord(capture.path("ratio_before_hex").asText()));
        assertEquals(15, readWord(capture.path("ratio_after_hex").asText()));
        assertEquals(capture.path("attack_block").asText(), out6.at("/attack/block_hex").asText());
        assertEquals(capture.path("attack_payload_offset").asInt(), out6.at("/attack/offset_dec").asInt());
        JsonNode compressor = parameters.at("/input_compressor/read/record_layout");
        assertEquals(2, compressor.at("/ratio/width_bytes").asInt());
        assertEquals(2, compressor.at("/knee/width_bytes").asInt());
        JsonNode inD = parameters.at("/input_compressor/read/input_locations/InD");
        assertEquals(2, inD.at("/ratio/length").asInt());
        assertEquals(2, inD.at("/knee/length").asInt());
        assertEquals(configOffset("0x0B", 5), configOffset(
                inD.at("/knee/block_hex").asText(), inD.at("/knee/offset_dec").asInt()) + 2);

        JsonNode storage = parameters.at("/fir_generator/read_storage");
        JsonNode editor = storage.path("editor_layout");
        JsonNode outputs = storage.at("/full_output_read_map/outputs");
        assertEquals(8, outputs.size());
        for (int channel = 0; channel < 8; channel++) {
            int start = editor.path("first_absolute_offset").asInt()
                    + channel * editor.path("output_record_stride_bytes").asInt();
            JsonNode output = outputs.path("Out" + (channel + 1));
            editor.path("field_offsets_from_type").fields().forEachRemaining(field -> {
                JsonNode location = output.path(field.getKey());
                int address = start + field.getValue().asInt();
                assertEquals(address, location.path("absolute_offset").asInt());
                assertEquals(address, configOffset(location.path("block").asText(),
                        Integer.decode(location.path("payload_offset").asText())));
            });
        }
    }

    private static int readWord(String hex) {
        return Short.toUnsignedInt(ByteBuffer.wrap(HEX.parseHex(hex)).order(ByteOrder.LITTLE_ENDIAN).getShort());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void everyInputPeqBandMatchesTheEditorDumpReader(String library) throws IOException {
        JsonNode input = parameters(library).path("peq_input");
        JsonNode read = input.path("read");
        JsonNode layout = read.path("editor_layout");
        assertEquals(80, layout.path("first_absolute_offset").asInt());
        assertEquals(138, layout.path("input_record_stride_bytes").asInt());
        assertEquals(6, layout.path("band_record_stride_bytes").asInt());
        assertEquals(1436, layout.at("/bypass_masks/first_absolute_offset").asInt());
        assertEquals("u16le", layout.at("/bypass_masks/raw_type").asText());
        assertEquals(0xFF, layout.at("/bypass_masks/used_bits_mask").asInt());

        String[] maps = {"ina_full_read_map_observed", "inb_full_read_map_predicted_from_observed_ina_ind_stride",
                "inc_full_read_map_predicted_from_observed_ina_ind_stride", "ind_full_read_map_observed"};
        String[] fields = {"gain", "frequency", "q_raw", "filter_type"};
        int[] offsets = {0, 2, 4, 5};
        for (int channel = 0; channel < maps.length; channel++) {
            JsonNode bands = read.path(maps[channel]);
            assertEquals(8, bands.size());
            for (int band = 0; band < bands.size(); band++) {
                JsonNode record = bands.path("PEQ" + (band + 1));
                for (int field = 0; field < fields.length; field++) {
                    JsonNode location = record.path(fields[field]);
                    assertEquals(offsets[field], layout.path("band_field_offsets").path(fields[field]).asInt(-1));
                    assertEquals(80 + 138 * channel + 6 * band + offsets[field], configOffset(
                            location.path("block_hex").asText(), location.path("offset_dec").asInt()));
                    assertFalse(location.path("status").asText().contains("predicted"));
                }
            }
            JsonNode mask = read.at("/bypass_read_maps_observed/inputs/In" + (char) ('A' + channel));
            assertEquals(1436 + 2 * channel, configOffset(mask.path("block_hex").asText(),
                    mask.path("offset_dec").asInt()));
        }
        assertEquals("All Pass 2", input.at("/write/filter_type_mapping_observed/8").asText());
        assertEquals("confirmed_in_editor_v112", input.at("/write/filter_type_mapping_editor_evidence/status").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void matrixRowsAndGainControlsMatchTheEditor(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        JsonNode parameters = catalog.path("parameters");
        JsonNode routing = parameters.at("/matrix_routing/read");
        JsonNode row = routing.path("editor_record_layout");
        assertEquals("u16le", row.path("route_word_type").asText());
        assertEquals(0x0F, row.path("route_bits_mask").asInt());
        assertEquals(576, row.path("first_absolute_offset").asInt());
        assertEquals(108, row.path("output_record_stride_bytes").asInt());
        assertEquals(2, row.path("first_gain_relative_offset").asInt());
        JsonNode gains = parameters.at("/matrix_crosspoint_gain/read/full_read_map");
        for (int output = 0; output < 8; output++) {
            String name = "Out" + (output + 1);
            int start = 576 + 108 * output;
            JsonNode route = routing.at("/full_read_map/outputs/" + name);
            assertEquals(start, configOffset(route.path("block_hex").asText(), route.path("offset_dec").asInt()));
            for (int input = 0; input < 4; input++) {
                JsonNode gain = gains.path(name).path("In" + (char) ('A' + input));
                assertEquals(start + 2 + 2 * input, configOffset(
                        gain.path("block_hex").asText(), gain.path("offset_dec").asInt()));
            }
        }

        JsonNode control = catalog.at("/value_models/matrix_crosspoint_gain/editor_control");
        assertEquals(-280, control.at("/position_range/0").asInt());
        assertEquals(0, control.at("/position_range/1").asInt(-1));
        assertEquals(-200, control.path("fine_range_minimum_position").asInt());
        assertEquals(10, control.path("typed_db_multiplier").asInt());
        assertEquals(5, control.path("coarse_step_tenths_db").asInt());
        assertEquals("toward_zero", control.path("typed_rounding_mode").asText());
        assertEquals("confirmed_in_editor_v112", control.path("status").asText());
        assertEquals(80, control.at("/typed_examples/0/raw").asInt());
        assertEquals(79, control.at("/typed_examples/1/raw").asInt());

        JsonNode channelControl = catalog.at("/value_models/gain/editor_control");
        assertEquals(12, channelControl.path("channel_count").asInt());
        assertEquals(-280, channelControl.at("/position_range/0").asInt());
        assertEquals(120, channelControl.at("/position_range/1").asInt());
        assertEquals("0x34", channelControl.path("write_command").asText());
        assertEquals(400, catalog.at("/value_models/gain/raw_range_for_gui/1").asInt());
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void readbackUsesTheVerifiedMasksForAll104PeqBands(String library) throws IOException {
        JsonNode parameters = parameters(library);
        JsonNode input = parameters.path("peq_input");
        JsonNode output = parameters.path("peq_output");
        JsonNode inputMasks = input.at("/read/bypass_read_maps_observed/inputs");
        JsonNode outputs = output.at("/read/full_output_read_map/outputs");
        Map<Integer, Integer> intervalMasks = new HashMap<>();
        for (String channel : new String[]{"InA", "InB", "InC", "InD"}) {
            JsonNode mask = inputMasks.path(channel);
            intervalMasks.put(configOffset(mask.path("block_hex").asText(), mask.path("offset_dec").asInt()), 0xFF);
        }
        for (int channel = 1; channel <= 8; channel++) {
            JsonNode mask = outputs.path("Out" + channel).path("bypass_bitmask");
            intervalMasks.put(configOffset(mask.path("low_byte_peq1_to_peq8").asText()), 0xFF);
            intervalMasks.put(configOffset(mask.path("high_byte_peq9").asText()), 0x01);
        }

        int bandCount = intervalMasks.values().stream().mapToInt(Integer::bitCount).sum();
        assertEquals(104, bandCount);
        assertEquals(bandCount, input.at("/write/verified_bypass_write_readback/verified_band_count").asInt());
        assertEquals(bandCount, output.at("/write/verified_bypass_write_readback/verified_band_count").asInt());

        JsonNode capture = fixture().path("peq");
        byte[] before = HEX.parseHex(capture.path("before").asText());
        byte[] after = HEX.parseHex(capture.path("after").asText());
        int start = capture.path("start").asInt();
        assertTrue(intervalMasks.keySet().stream().allMatch(pos -> start <= pos && pos < start + after.length));
        for (int i = 0; i < after.length; i++) {
            int mask = intervalMasks.getOrDefault(start + i, 0);
            assertEquals(Byte.toUnsignedInt(before[i]) | mask, Byte.toUnsignedInt(after[i]),
                    "Stored PEQ mask byte at " + (start + i));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void crossoverOutputLayoutAndHiddenQControlMatchTheEditor(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        JsonNode crossover = catalog.at("/parameters/crossover");
        JsonNode q = crossover.at("/ui/editor_v112_q_control");
        assertFalse(q.path("visible").asBoolean(true));
        assertEquals(0, q.at("/position_range/0").asInt(-1));
        assertEquals(36, q.at("/position_range/1").asInt());
        assertEquals(10, q.path("default_position").asInt());

        JsonNode read = crossover.path("read");
        JsonNode layout = read.path("editor_output_record_layout");
        assertEquals(568, layout.path("first_output_absolute_offset").asInt());
        assertEquals(108, layout.path("output_stride_bytes").asInt());
        String[] fields = {"high_pass_frequency", "low_pass_frequency", "high_pass_state_or_slope",
                "low_pass_state_or_slope", "high_pass_remembered_mode", "low_pass_remembered_mode"};
        int[] offsets = {20, 22, 24, 25, 26, 27};
        JsonNode outputs = read.at("/full_output_read_map/outputs");
        assertEquals(8, outputs.size());
        for (int output = 0; output < 8; output++) {
            for (int field = 0; field < fields.length; field++) {
                String name = fields[field];
                JsonNode location = outputs.path("Out" + (output + 1)).path(name);
                assertEquals(offsets[field], layout.path("field_offsets").path(name).asInt(-1));
                assertEquals(568 + 108 * output + offsets[field], configOffset(
                        location.path("block_hex").asText(), location.path("offset_dec").asInt()));
            }
        }

        JsonNode out5 = outputs.path("Out5");
        JsonNode capture = fixture().path("out5_crossover");
        int start = capture.path("start").asInt();
        byte[] before = HEX.parseHex(capture.path("before").asText());
        byte[] after = HEX.parseHex(capture.path("after").asText());
        for (String pass : new String[]{"high_pass", "low_pass"}) {
            byte[] request = HexFormat.ofDelimiter(" ").parseHex(capture.path(pass + "_request").asText());
            int mode = out5.at("/" + pass + "_state_or_slope/absolute_config_offset_dec").asInt() - start;
            int qOffset = out5.at("/" + pass + "_remembered_mode/absolute_config_offset_dec").asInt() - start;
            assertEquals(8, request.length);
            assertEquals(0, before[mode]);
            assertEquals(request[7], after[mode]);
            assertEquals(10, before[qOffset]);
            assertEquals(16, after[qOffset]);
            assertEquals(16, crossover.at("/write/" + pass + "/legacy_short_form_warning/active_out5_capture/q_after_raw").asInt());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"DspLib-408-fir.json", "DspLib-408-fir.full.json"})
    void shortCrossoverWriteChangesTheFilterQDespiteAck(String library) throws IOException {
        JsonNode catalog = JSON.readTree(Path.of(library).toFile());
        JsonNode crossover = catalog.at("/parameters/crossover");
        JsonNode out8 = crossover.at("/read/full_output_read_map/outputs/Out8");
        JsonNode capture = fixture().path("out8_crossover");
        byte[] before = HEX.parseHex(capture.path("before").asText());
        byte[] after = HEX.parseHex(capture.path("after").asText());
        int start = capture.path("start").asInt();

        for (String pass : new String[]{"high_pass", "low_pass"}) {
            JsonNode write = crossover.path("write").path(pass);
            assertEquals(capture.path("short_form_ack").asText(), write.at("/legacy_short_form_warning/reply_hex").asText());
            String contextField = write.at("/field_layout_observed_fir408_out1_iir/tail_context_u8/source_field").asText();
            assertEquals(pass + "_remembered_mode", contextField);
            assertEquals(8, write.at("/field_layout_observed_fir408_out1_iir/tail_context_u8/payload_offset_dec").asInt());
            assertEquals("crossover_q_raw_u8",
                    write.at("/field_layout_observed_fir408_out1_iir/tail_context_u8/semantic").asText());

            JsonNode active = out8.path(pass + "_state_or_slope");
            JsonNode remembered = out8.path(contextField);
            int activeOffset = active.path("absolute_config_offset_dec").asInt(-1) - start;
            int rememberedOffset = remembered.path("absolute_config_offset_dec").asInt(-1) - start;
            assertTrue(rememberedOffset >= 0 && rememberedOffset < before.length);
            assertEquals(before[activeOffset], after[activeOffset]);
            assertNotEquals(before[rememberedOffset], after[rememberedOffset]);
            assertEquals("0x%02X".formatted(before[rememberedOffset]),
                    write.at("/legacy_short_form_warning/remembered_mode_before_hex").asText());
            assertEquals("0x%02X".formatted(after[rememberedOffset]),
                    write.at("/legacy_short_form_warning/remembered_mode_after_hex").asText());
        }
    }

    private static int configOffset(String reference) {
        String[] parts = reference.split(":");
        return configOffset(parts[0], Integer.decode(parts[1]));
    }

    private static int configOffset(String block, int payloadOffset) {
        return Integer.decode(block) * 50 + payloadOffset - 5;
    }

    private static JsonNode parameters(String library) throws IOException {
        return JSON.readTree(Path.of(library).toFile()).path("parameters");
    }

    private static JsonNode fixture() throws IOException {
        try (InputStream input = Fir408FilterLibraryTest.class.getResourceAsStream("/fixtures/fir408-filter-evidence.json")) {
            return JSON.readTree(input);
        }
    }
}
