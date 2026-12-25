package org.pipelineframework.config.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.google.protobuf.DescriptorProtos;
import org.junit.jupiter.api.Test;

class PipelineJsonTest {

    @Test
    void releaseSchemaOneKeepsOriginalWireShapeAndSchemaTwoDefaultsEntryPackagePath() throws Exception {
        var mapper = PipelineJson.mapper();
        String legacy = "{\"schemaVersion\":1,\"pipelineId\":\"p\",\"contractVersion\":\"c\",\"releaseVersion\":\"r\",\"compiledTruthArtifactId\":\"a\",\"artifacts\":[]}";
        var loaded = mapper.readValue(legacy, org.pipelineframework.orchestrator.release.PipelineReleaseDescriptor.class);
        assertEquals(mapper.readTree(legacy), mapper.readTree(mapper.writeValueAsBytes(loaded)));
        String entryJson = "{\"entryId\":\"entry\",\"artifactId\":\"app\",\"runtimeId\":\"module\",\"packagePath\":\"lib/app.jar\",\"entryClass\":\"example.Entry\",\"trigger\":\"HTTP\",\"bindingIds\":[]}";
        var entry = mapper.readValue(entryJson, org.pipelineframework.orchestrator.release.PipelineReleaseDeployment.Entry.class);
        assertEquals("lib/app.jar", entry.entryPackagePath());
        var payload = java.util.Map.of("payloadTypeId", "string", "payloadEncoding", "json", "payload", "null");
        var deployment = new org.pipelineframework.orchestrator.release.PipelineReleaseDeployment("profile",
            java.util.List.of(entry), java.util.List.of(),
            new org.pipelineframework.orchestrator.release.PipelineReleaseDeployment.Check("entry", payload, payload, 1000));
        var release = new org.pipelineframework.orchestrator.release.PipelineReleaseDescriptor(2,"p","c","r","a",java.util.List.of(),deployment);
        assertEquals(release, mapper.readValue(mapper.writeValueAsBytes(release), org.pipelineframework.orchestrator.release.PipelineReleaseDescriptor.class));
    }

    @Test
    void serializesProtobufMessagesAsStableJson() throws Exception {
        DescriptorProtos.FileDescriptorSet payload = DescriptorProtos.FileDescriptorSet.newBuilder()
            .addFile(DescriptorProtos.FileDescriptorProto.newBuilder()
                .setName("payments.proto")
                .setPackage("org.pipelineframework.csv")
                .build())
            .build();

        String json = PipelineJson.mapper().writeValueAsString(payload);

        assertTrue(json.contains("\"file\""));
        assertTrue(json.contains("\"payments.proto\""));
        assertFalse(json.contains("unknownFields"));
        assertFalse(json.contains("parserForType"));
    }

    @Test
    void valueToTreeUsesProtobufJsonFields() {
        DescriptorProtos.FileDescriptorSet payload = DescriptorProtos.FileDescriptorSet.newBuilder()
            .addFile(DescriptorProtos.FileDescriptorProto.newBuilder().setName("search.proto").build())
            .build();

        var tree = PipelineJson.mapper().valueToTree(payload);

        assertEquals("search.proto", tree.path("file").get(0).path("name").asString());
    }

    @Test
    void valueToTreePreservesBinaryValueEqualityForByteArrayFields() {
        record BinaryEnvelope(String id, byte[] payload) {}

        byte[] mutableBytes = "retained-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var first = new BinaryEnvelope("env-1", mutableBytes);
        var second = new BinaryEnvelope("env-1", "retained-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));

        var firstTree = PipelineJson.mapper().valueToTree(first);
        var secondTree = PipelineJson.mapper().valueToTree(second);
        mutableBytes[0] = 'X';

        assertTrue(firstTree.path("payload").isBinary());
        assertEquals(firstTree, secondTree);
        assertEquals(
            PipelineJson.mapper().writeValueAsString(second),
            PipelineJson.mapper().writeValueAsString(firstTree));
    }

    @Test
    void byteArraySerializerHonorsNonEmptyInclusionAndPolymorphicTypeInfo() {
        record OptionalBinary(@JsonInclude(JsonInclude.Include.NON_EMPTY) byte[] payload) {}
        record PolymorphicBinary(
            @JsonTypeInfo(use = JsonTypeInfo.Id.CLASS, include = JsonTypeInfo.As.WRAPPER_ARRAY)
            Object payload) {}

        var emptyJson = PipelineJson.mapper().writeValueAsString(new OptionalBinary(new byte[0]));
        assertEquals("{}", emptyJson);

        var nonEmptyJson = PipelineJson.mapper().writeValueAsString(
            new OptionalBinary("ok".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertTrue(nonEmptyJson.contains("\"payload\""));

        byte[] raw = "typed-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var polymorphic = new PolymorphicBinary(raw);
        String typedJson = PipelineJson.mapper().writeValueAsString(polymorphic);
        assertTrue(typedJson.contains("[B"));
        var typedTree = PipelineJson.mapper().valueToTree(polymorphic);
        assertTrue(typedTree.path("payload").isArray());
        assertEquals("[B", typedTree.path("payload").get(0).asString(""));
        assertTrue(typedTree.path("payload").get(1).isBinary());
    }

    @Test
    void roundTripsPipelineReadQueriesDescriptorAndOmitsBlankSummaryOrDescription() throws Exception {
        var mapper = PipelineJson.mapper();
        var hash = "1".repeat(64);
        var withMetadata = new org.pipelineframework.orchestrator.release.PipelineReadQueryDescriptor(
            "find-orders",
            "/app/queries/find-orders",
            java.util.List.of("GET", "POST"),
            "Find orders",
            "Queries orders by status",
            java.util.Map.of(
                "additionalProperties", false,
                "properties", java.util.Map.of("status", java.util.Map.of("type", "string")),
                "required", java.util.List.of("status"),
                "type", "object"),
            java.util.Map.of(
                "items", java.util.Map.of(
                    "additionalProperties", false,
                    "properties", java.util.Map.of("id", java.util.Map.of("format", "uuid", "type", "string")),
                    "required", java.util.List.of("id"),
                    "type", "object"),
                "type", "array"));
        var withoutMetadata = new org.pipelineframework.orchestrator.release.PipelineReadQueryDescriptor(
            "list-regions",
            "/app/queries/list-regions",
            java.util.List.of("GET"),
            "",
            "",
            java.util.Map.of("additionalProperties", false, "properties", java.util.Map.of(), "type", "object"),
            java.util.Map.of("items", java.util.Map.of("type", "string"), "type", "array"));
        var descriptor = new org.pipelineframework.orchestrator.release.PipelineReadQueriesDescriptor(
            1,
            "sha256:" + hash,
            hash,
            java.util.List.of(withMetadata, withoutMetadata));

        String json = mapper.writeValueAsString(descriptor);
        var tree = mapper.readTree(json);
        assertEquals("Find orders", tree.path("queries").get(0).path("summary").asString());
        assertEquals("Queries orders by status", tree.path("queries").get(0).path("description").asString());
        assertFalse(tree.path("queries").get(1).has("summary"));
        assertFalse(tree.path("queries").get(1).has("description"));

        var restored = mapper.readValue(
            json, org.pipelineframework.orchestrator.release.PipelineReadQueriesDescriptor.class);
        assertEquals(descriptor, restored);

        var empty = org.pipelineframework.orchestrator.release.PipelineReadQueriesDescriptor.empty();
        assertEquals(empty, mapper.readValue(
            mapper.writeValueAsString(empty),
            org.pipelineframework.orchestrator.release.PipelineReadQueriesDescriptor.class));

        String unknownFieldJson = """
            {
              "schemaVersion": 1,
              "descriptorVersion": "sha256:%s",
              "descriptorHash": "%s",
              "unexpected": true,
              "queries": []
            }
            """.formatted(hash, hash);
        org.junit.jupiter.api.Assertions.assertThrows(
            tools.jackson.databind.exc.UnrecognizedPropertyException.class,
            () -> mapper.readValue(
                unknownFieldJson,
                org.pipelineframework.orchestrator.release.PipelineReadQueriesDescriptor.class));
    }
}
