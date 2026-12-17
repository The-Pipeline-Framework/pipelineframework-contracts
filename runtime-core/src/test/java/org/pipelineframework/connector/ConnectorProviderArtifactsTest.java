package org.pipelineframework.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import org.pipelineframework.config.template.PipelineFieldNullability;
import org.pipelineframework.config.template.PipelineFieldPresence;
import org.pipelineframework.config.template.PipelineTemplateTypeDefinition;
import org.pipelineframework.config.template.PipelineTemplateRepeatedFieldConstraints;
import org.pipelineframework.config.template.PipelineTemplateTypeReference;
import org.pipelineframework.config.template.PipelineTemplateWrapperConstraints;
import org.pipelineframework.protocol.ProtocolTypeDescriptor;
import org.pipelineframework.protocol.ProtocolTypeIdentity;

class ConnectorProviderArtifactsTest {
    @Test
    void preservesSchemaSevenForProvidersWithoutApplicationProjection() {
        var provider = new ConnectorProvider<String>() {
            @Override public ConnectorProviderId id() {
                return ConnectorProviderId.of("acme.exact");
            }

            @Override public ConnectorProviderVersion version() {
                return new ConnectorProviderVersion(1, 0);
            }

            @Override public List<ConnectorOperation> operations() {
                return List.of(new BlockingStringQuery());
            }
        };

        assertEquals(7, ConnectorProviderArtifacts.manifest(List.of(provider)).schemaVersion());
    }

    @Test
    void usesSchemaEightWhenProviderDeclaresApplicationProjection() {
        var provider = new ConnectorProvider<String>() {
            @Override public ConnectorProviderId id() {
                return ConnectorProviderId.of("acme.projector");
            }

            @Override public ConnectorProviderVersion version() {
                return new ConnectorProviderVersion(1, 0);
            }

            @Override public List<ConnectorOperation> operations() {
                return List.of(new ProjectedQuery());
            }
        };

        assertEquals(8, ConnectorProviderArtifacts.manifest(List.of(provider)).schemaVersion());
    }

    @Test
    void serializesApplicationProjectionOnlyWhenDeclared() {
        var contract = new ConnectorOperationTypeContract("java.lang.Object",
            Optional.of("java.lang.Object"), ConnectorOperationTypeMode.APPLICATION_PROJECTED);
        var operation = new ConnectorOperationDescriptor("infer", ConnectorOperationKind.QUERY, 1,
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.of(contract));
        var manifest = new ConnectorProviderManifest(ConnectorProviderManifest.CURRENT_SCHEMA_VERSION,
            List.of(new ConnectorProviderArtifactDescriptor(
                new ConnectorProviderDescriptor(ConnectorProviderId.of("acme.projector"),
                    new ConnectorProviderVersion(1, 0)), List.of(operation))));
        assertThrows(IllegalArgumentException.class, () ->
            new ConnectorProviderManifest(7, manifest.providers()));

        String json = ConnectorProviderArtifacts.json(manifest);
        assertTrue(json.contains("\"mode\":\"APPLICATION_PROJECTED\""));
        assertEquals(manifest, ConnectorProviderManifestReader.read(
            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void escapesEveryJsonControlCharacterInAuthorMetadata() {
        ConnectorConfigSchemaDescriptor schema = new ConnectorConfigSchemaDescriptor(
            "acme.control",
            1,
            List.of(new ConnectorConfigFieldDescriptor(
                "mode", ConnectorConfigValueType.ENUM, true, List.of("line\nfeed", "tab\tvalue", "unit\u0001separator"))));
        ConnectorProviderManifest manifest = new ConnectorProviderManifest(
            ConnectorProviderManifest.CURRENT_SCHEMA_VERSION,
            List.of(new ConnectorProviderArtifactDescriptor(
                new ConnectorProviderDescriptor(ConnectorProviderId.of("acme.control"), new ConnectorProviderVersion(1, 0)),
                List.of(new ConnectorOperationDescriptor(
                    "read", ConnectorOperationKind.QUERY, 1, Optional.of(schema))))));

        String json = ConnectorProviderArtifacts.json(manifest);
        ConnectorProviderManifest parsed = ConnectorProviderManifestReader.read(
            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));

        assertTrue(json.contains("line\\nfeed"));
        assertTrue(json.contains("tab\\tvalue"));
        assertTrue(json.contains("unit\\u0001separator"));
        assertTrue(json.contains("\"schemaVersion\":" + ConnectorProviderManifest.CURRENT_SCHEMA_VERSION));
        assertTrue(!json.contains("executionCapabilities"));
        assertEquals(manifest, parsed);
    }

    @Test
    void resolvesTypeContractsThroughBlockingFamilySpecialization() {
        ConnectorOperationDescriptor descriptor = ConnectorDescriptors.operation(new BlockingStringQuery());

        ConnectorOperationTypeContract contract = descriptor.typeContract().orElseThrow();
        assertEquals("string", contract.inputType());
        assertEquals(Optional.of("integer"), contract.outputType());
    }

    @Test
    void projectsDeclaredQueryTypeModeIntoProviderMetadata() {
        var contract = ConnectorDescriptors.operation(new ProjectedQuery()).typeContract().orElseThrow();
        assertEquals(ConnectorOperationTypeMode.APPLICATION_PROJECTED, contract.mode());
        assertEquals("java.lang.Object", contract.inputType());
        assertEquals(Optional.of("java.lang.Object"), contract.outputType());
    }

    @Test
    void roundTripsCanonicalProtocolFieldSemantics() {
        ConnectorProviderId providerId = ConnectorProviderId.of("acme.protocol");
        ProtocolTypeDescriptor type = new ProtocolTypeDescriptor(
            new ProtocolTypeIdentity(providerId, "Request"),
            new PipelineTemplateTypeDefinition.RecordType("Request", List.of(
                new PipelineTemplateTypeDefinition.Field(
                    "method", new PipelineTemplateTypeReference.Contributed("acme.protocol.AccountingMethod"), false),
                new PipelineTemplateTypeDefinition.Field(
                    "note", new PipelineTemplateTypeReference.Scalar("string"), false,
                    PipelineFieldPresence.OPTIONAL, PipelineFieldNullability.NULLABLE),
                new PipelineTemplateTypeDefinition.Field(
                    "tags", new PipelineTemplateTypeReference.Scalar("string"), true,
                    PipelineFieldPresence.REQUIRED, PipelineFieldNullability.NON_NULL,
                    new PipelineTemplateRepeatedFieldConstraints(Optional.of(1), Optional.of(3))))));
        ProtocolTypeDescriptor method = new ProtocolTypeDescriptor(
            new ProtocolTypeIdentity(providerId, "AccountingMethod"),
            new PipelineTemplateTypeDefinition.WrapperType(
                "AccountingMethod", new PipelineTemplateTypeReference.Scalar("string"),
                new PipelineTemplateWrapperConstraints(
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), List.of("Cash", "Accrual"))));
        ConnectorProviderManifest manifest = new ConnectorProviderManifest(
            ConnectorProviderManifest.CURRENT_SCHEMA_VERSION,
            List.of(new ConnectorProviderArtifactDescriptor(
                new ConnectorProviderDescriptor(providerId, new ConnectorProviderVersion(1, 0)),
                List.of(), List.of(type, method))));

        String json = ConnectorProviderArtifacts.json(manifest);
        ConnectorProviderManifest parsed = ConnectorProviderManifestReader.read(
            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));

        assertEquals(manifest, parsed);
        assertTrue(json.contains("\"presence\":\"OPTIONAL\""));
        assertTrue(json.contains("\"nullability\":\"NULLABLE\""));
        assertTrue(json.contains("\"repeated\":true"));
        assertTrue(json.contains("\"minItems\":1"));
        assertTrue(json.contains("\"maxItems\":3"));
        assertTrue(json.contains("\"allowedValues\":[\"Accrual\",\"Cash\"]"));
    }

    @Test
    void rejectsProtocolFieldModifiersBeforeManifestSchemaFive() {
        String json = """
            {"schemaVersion":4,"providers":[{"id":"acme.protocol","version":{"major":1,"minor":0},
            "operations":[],"protocolTypes":[{"name":"Request","fields":[
            {"name":"note","type":"string","presence":"OPTIONAL"}]}]}]}
            """;

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> ConnectorProviderManifestReader.read(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8))));

        assertTrue(failure.getMessage().contains("schema versions before 5"));
    }

    @Test
    void roundTripsSignedAndFractionalCanonicalNumericConstraints() {
        ConnectorProviderId providerId = ConnectorProviderId.of("acme.protocol");
        ProtocolTypeDescriptor type = new ProtocolTypeDescriptor(
            new ProtocolTypeIdentity(providerId, "Temperature"),
            new PipelineTemplateTypeDefinition.WrapperType(
                "Temperature",
                new PipelineTemplateTypeReference.Scalar("decimal"),
                new PipelineTemplateWrapperConstraints(
                    Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                    Optional.of(new BigDecimal("-273.15")), Optional.empty(),
                    Optional.of(new BigDecimal("1.0E+6")), Optional.empty())));
        ConnectorProviderManifest manifest = new ConnectorProviderManifest(
            ConnectorProviderManifest.CURRENT_SCHEMA_VERSION,
            List.of(new ConnectorProviderArtifactDescriptor(
                new ConnectorProviderDescriptor(providerId, new ConnectorProviderVersion(1, 0)),
                List.of(), List.of(type))));

        String json = ConnectorProviderArtifacts.json(manifest);
        ConnectorProviderManifest parsed = ConnectorProviderManifestReader.read(
            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));

        assertEquals(manifest, parsed);
        assertTrue(json.contains("\"minimum\":-273.15"));
    }

    @Test
    void projectsStreamingQueryCardinalityWithoutUnaryCacheCapabilities() {
        ConnectorOperationDescriptor descriptor = ConnectorDescriptors.operation(new StringRowsQuery());

        assertEquals(ConnectorOperationKind.QUERY, descriptor.kind());
        assertEquals(Optional.of(QueryOperationCardinality.ONE_TO_MANY), descriptor.queryCardinality());
        assertTrue(descriptor.queryCapabilities().isEmpty());
        assertEquals("string", descriptor.typeContract().orElseThrow().inputType());
        assertEquals(Optional.of("integer"), descriptor.typeContract().orElseThrow().outputType());
    }

    @Test
    void schemaLessStreamingQueryRejectsAnArbitraryConfigurationType() {
        ConnectorConfigurationException failure = assertThrows(
            ConnectorConfigurationException.class,
            () -> new TypedRowsQuery().query(
                "input",
                ConnectorConfigurationDocument.empty(),
                Integer.class,
                ConnectorExecutionContext.empty()));

        assertTrue(failure.getMessage().contains("must declare a configuration schema for"));
        assertTrue(failure.getMessage().contains(TypedConfiguration.class.getName()));
    }

    private static final class BlockingStringQuery
        implements BlockingQueryOperation<String, ConnectorConfigurationDocument, Integer> {
        @Override
        public String id() {
            return "blocking.string";
        }

        @Override
        public CompletionStage<QueryOutcome<Integer>> query(
            QueryInvocation<String, ConnectorConfigurationDocument, Integer> invocation
        ) {
            return CompletableFuture.completedFuture(new QueryOutcome.Found<>(1));
        }
    }

    private static final class ProjectedQuery
        implements QueryOperation<Object, ConnectorConfigurationDocument, Object> {
        @Override public String id() { return "projected"; }
        @Override public ConnectorOperationTypeMode typeMode() {
            return ConnectorOperationTypeMode.APPLICATION_PROJECTED;
        }
        @Override public CompletionStage<QueryOutcome<Object>> query(
            QueryInvocation<Object, ConnectorConfigurationDocument, Object> invocation
        ) {
            return CompletableFuture.completedFuture(new QueryOutcome.Found<>(invocation.input()));
        }
    }

    private static final class StringRowsQuery
        implements StreamingQueryOperation<String, ConnectorConfigurationDocument, Integer> {
        @Override
        public String id() {
            return "string.rows";
        }

        @Override
        public QueryStream<Integer> query(
            QueryInvocation<String, ConnectorConfigurationDocument, Integer> invocation
        ) {
            return new QueryStream<>(subscriber -> subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                @Override
                public void request(long count) {
                    subscriber.onComplete();
                }

                @Override
                public void cancel() {
                }
            }), CompletableFuture.completedFuture(null));
        }
    }

    private record TypedConfiguration(String value) {
    }

    private static final class TypedRowsQuery
        implements StreamingQueryOperation<String, TypedConfiguration, Integer> {
        @Override
        public String id() {
            return "typed.rows";
        }

        @Override
        public QueryStream<Integer> query(QueryInvocation<String, TypedConfiguration, Integer> invocation) {
            throw new AssertionError("invalid configuration must fail before provider invocation");
        }
    }
}
