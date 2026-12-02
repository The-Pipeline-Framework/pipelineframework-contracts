package org.pipelineframework.config.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.pipelineframework.connector.ConnectorProviderId;
import org.pipelineframework.type.CanonicalFieldValue;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.exc.UnrecognizedPropertyException;

/**
 * Golden ADR-0042 wire-format compatibility vectors captured from the Jackson 2.22.2 baseline
 * (commit 37a277a) before cutting PipelineJson over to Jackson 3.
 */
class PipelineJsonGoldenCompatibilityTest {

    enum SampleEnum { FIRST_VALUE, SECOND_VALUE }

    record WireSample(
        ConnectorProviderId providerId,
        Path path,
        SampleEnum mode,
        BigDecimal amount,
        long bigInt64,
        CanonicalFieldValue<String> optPresent,
        CanonicalFieldValue<String> optNull,
        CanonicalFieldValue<String> optAbsent
    ) {}

    private static final String GOLDEN_WIRE_SAMPLE_JSON =
        "{\"providerId\":{\"value\":\"acme.billing\"},\"path\":\"/var/data/input.csv\","
            + "\"mode\":\"FIRST_VALUE\",\"amount\":123.40,\"bigInt64\":9007199254740993,"
            + "\"optPresent\":\"hello\",\"optNull\":null}";

    @Test
    void preservesExactJackson2DeclarationOrderAndWireShape() {
        ObjectMapper mapper = PipelineJson.mapper();
        WireSample sample = new WireSample(
            ConnectorProviderId.of("acme.billing"),
            Path.of("/var/data/input.csv"),
            SampleEnum.FIRST_VALUE,
            new BigDecimal("123.40"),
            9007199254740993L,
            CanonicalFieldValue.of("hello"),
            CanonicalFieldValue.nullValue(),
            CanonicalFieldValue.absent()
        );

        String actual = mapper.writeValueAsString(sample);
        assertEquals(GOLDEN_WIRE_SAMPLE_JSON, actual);

        WireSample decoded = mapper.readValue(GOLDEN_WIRE_SAMPLE_JSON, WireSample.class);
        assertEquals(sample, decoded);
    }

    @Test
    void pinsAdr0042DefaultsAgainstJackson3BehavioralFlips() {
        ObjectMapper mapper = PipelineJson.mapper();
        assertTrue(mapper.isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES));
        assertFalse(mapper.isEnabled(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES));
        assertFalse(mapper.isEnabled(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY));

        String withUnknownField = GOLDEN_WIRE_SAMPLE_JSON.replace("}", ",\"unexpected\":true}");
        assertThrows(UnrecognizedPropertyException.class,
            () -> mapper.readValue(withUnknownField, WireSample.class));
    }

    @Test
    void rebuildPreservesCanonicalPolicyForLocalCustomization() {
        ObjectMapper custom = PipelineJson.rebuild()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();
        assertEquals(GOLDEN_WIRE_SAMPLE_JSON, custom.writeValueAsString(
            custom.readValue(GOLDEN_WIRE_SAMPLE_JSON, WireSample.class)));
    }
}
