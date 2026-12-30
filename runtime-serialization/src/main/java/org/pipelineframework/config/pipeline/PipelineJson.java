/*
 * Copyright (c) 2023-2025 Mariano Barcia
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.pipelineframework.config.pipeline;

import java.nio.file.Path;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.google.protobuf.MessageOrBuilder;
import com.google.protobuf.util.JsonFormat;
import org.pipelineframework.connector.ConnectorProviderId;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.WritableTypeId;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsonFormatVisitors.JsonFormatVisitorWrapper;
import tools.jackson.databind.jsontype.TypeSerializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.node.TreeBuildingGenerator;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Shared ObjectMapper provider for pipeline JSON operations.
 */
public final class PipelineJson {

    private static final JsonMapper RAW_JSON_MAPPER = JsonMapper.builder().build();
    private static final JsonMapper MAPPER = createMapper();

    /**
     * Prevents instantiation of this utility class.
     */
    private PipelineJson() {
    }

    /**
     * Provide the shared immutable ObjectMapper configured with TPF's canonical serialization policy.
     * Callers needing local configuration overrides should use {@link #rebuild()}.
     *
     * @return the canonical immutable ObjectMapper
     */
    public static ObjectMapper mapper() {
        return MAPPER;
    }

    /**
     * Create a new {@link JsonMapper.Builder} initialized with TPF's canonical serialization policy.
     *
     * @return a builder copied from the canonical mapper configuration
     */
    public static JsonMapper.Builder rebuild() {
        return MAPPER.rebuild();
    }

    private static JsonMapper createMapper() {
        SimpleModule protobufModule = new SimpleModule("pipeline-protobuf-json");
        protobufModule.addSerializer(MessageOrBuilder.class, new ProtobufJsonSerializer());
        SimpleModule pathModule = new SimpleModule("pipeline-path-json");
        pathModule.addSerializer(Path.class, new PathJsonSerializer());
        pathModule.addDeserializer(Path.class, new PathJsonDeserializer());
        SimpleModule binaryTreeModule = new SimpleModule("pipeline-binary-tree-json");
        binaryTreeModule.addSerializer(byte[].class, new ByteArrayTreeSafeSerializer());

        return JsonMapper.builder()
            .findAndAddModules()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY)
            .addMixIn(org.pipelineframework.orchestrator.release.PipelineReleaseDescriptor.class,
                PipelineReleaseDescriptorMixin.class)
            .addMixIn(org.pipelineframework.orchestrator.release.PipelineReleaseDeployment.class,
                PipelineReleaseDeploymentMixin.class)
            .addMixIn(ConnectorProviderId.class, ConnectorProviderIdMixin.class)
            .addMixIn(org.pipelineframework.orchestrator.release.PipelineContractDescriptor.class,
                PipelineContractDescriptorMixin.class)
            .addMixIn(org.pipelineframework.orchestrator.release.PipelineReadQueryDescriptor.class,
                PipelineReadQueryDescriptorMixin.class)
            .addMixIn(org.pipelineframework.orchestrator.PipelineBundleStepDescriptor.class,
                PipelineBundleStepDescriptorMixin.class)
            .addModule(protobufModule)
            .addModule(pathModule)
            .addModule(binaryTreeModule)
            .addModule(new CanonicalFieldJsonModule())
            .withConfigOverride(org.pipelineframework.type.CanonicalFieldValue.class,
                override -> override.setInclude(JsonInclude.Value.construct(
                    JsonInclude.Include.NON_EMPTY,
                    JsonInclude.Include.ALWAYS)))
            .build();
    }

    private abstract static class PipelineReleaseDescriptorMixin {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        abstract org.pipelineframework.orchestrator.release.PipelineReleaseDeployment deployment();
    }

    private abstract static class PipelineReleaseDeploymentMixin {
        @JsonInclude(JsonInclude.Include.NON_NULL)
        abstract String workerProtocol();
    }

    private abstract static class PipelineReadQueryDescriptorMixin {
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract String summary();

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract String description();
    }

    private abstract static class PipelineBundleStepDescriptorMixin {
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract java.util.Map<String, Object> inlineExpression();

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract java.util.Map<String, Object> parallel();

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract java.util.Map<String, Object> connector();
    }

    private abstract static class PipelineContractDescriptorMixin {
        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract java.util.List<java.util.Map<String, Object>> httpPayloadBoundaries();

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract java.util.Map<String, Object> rootBoundary();

        @JsonInclude(
            value = JsonInclude.Include.CUSTOM,
            valueFilter = EmptyPlacementFilter.class)
        abstract org.pipelineframework.orchestrator.release.PipelinePlacementDescriptor placement();

        @JsonInclude(JsonInclude.Include.NON_EMPTY)
        abstract java.util.Map<String, Object> inboundEvent();
    }

    private static final class EmptyPlacementFilter {
        @Override
        public boolean equals(Object other) {
            return other == null
                || (other instanceof org.pipelineframework.orchestrator.release.PipelinePlacementDescriptor placement
                    && !placement.present());
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    private abstract static class ConnectorProviderIdMixin {
        @JsonIgnore
        abstract boolean isFrameworkReserved();
    }

    private static final class ProtobufJsonSerializer extends StdSerializer<MessageOrBuilder> {

        private static final JsonFormat.Printer PRINTER = JsonFormat.printer().omittingInsignificantWhitespace();

        private ProtobufJsonSerializer() {
            super(MessageOrBuilder.class);
        }

        @Override
        public void serialize(MessageOrBuilder value, JsonGenerator generator, SerializationContext ctxt) {
            try {
                String json = PRINTER.print(value);
                generator.writeTree(RAW_JSON_MAPPER.readTree(json));
            } catch (Exception e) {
                throw DatabindException.from(generator, "Failed to serialize protobuf message as JSON", e);
            }
        }
    }

    private static final class PathJsonSerializer extends StdSerializer<Path> {

        private PathJsonSerializer() {
            super(Path.class);
        }

        @Override
        public void serialize(Path value, JsonGenerator generator, SerializationContext ctxt) {
            generator.writeString(value.toString());
        }
    }

    private static final class PathJsonDeserializer extends StdDeserializer<Path> {

        private PathJsonDeserializer() {
            super(Path.class);
        }

        @Override
        public Path deserialize(JsonParser parser, DeserializationContext context) {
            String value = parser.getValueAsString();
            return value == null || value.isBlank() ? null : Path.of(value);
        }
    }

    /**
     * Emits {@code BinaryNode} instead of {@code POJONode(byte[])} when Jackson 3 builds a tree via
     * {@code ObjectMapper.valueToTree(...)}, preserving value-based equality on binary payload fields.
     */
    private static final class ByteArrayTreeSafeSerializer extends StdSerializer<byte[]> {

        private ByteArrayTreeSafeSerializer() {
            super(byte[].class);
        }

        @Override
        public boolean isEmpty(SerializationContext ctxt, byte[] value) {
            return value == null || value.length == 0;
        }

        @Override
        public void serialize(byte[] value, JsonGenerator generator, SerializationContext ctxt) {
            if (generator instanceof TreeBuildingGenerator) {
                generator.writeTree(ctxt.getConfig().getNodeFactory().binaryNode(value.clone()));
                return;
            }
            generator.writeBinary(ctxt.getConfig().getBase64Variant(), value, 0, value.length);
        }

        @Override
        public void serializeWithType(
                byte[] value,
                JsonGenerator generator,
                SerializationContext ctxt,
                TypeSerializer typeSer) {
            WritableTypeId typeIdDef = typeSer.writeTypePrefix(
                generator, ctxt, typeSer.typeId(value, JsonToken.VALUE_EMBEDDED_OBJECT));
            serialize(value, generator, ctxt);
            typeSer.writeTypeSuffix(generator, ctxt, typeIdDef);
        }

        @Override
        public void acceptJsonFormatVisitor(JsonFormatVisitorWrapper visitor, JavaType typeHint) {
            acceptJsonFormatVisitorForBinary(visitor, typeHint);
        }
    }
}
