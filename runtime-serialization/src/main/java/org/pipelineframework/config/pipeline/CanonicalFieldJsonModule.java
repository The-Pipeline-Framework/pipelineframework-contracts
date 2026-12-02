package org.pipelineframework.config.pipeline;

import org.pipelineframework.type.CanonicalFieldValue;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * JSON boundary for generated canonical records, without coupling the runtime model to Jackson.
 * Missing creator properties become ABSENT; mutable beans must initialize their own fields.
 */
public final class CanonicalFieldJsonModule extends SimpleModule {
    public CanonicalFieldJsonModule() {
        super("pipeline-canonical-field-json");
        addSerializer(new FieldSerializer());
        addDeserializer(CanonicalFieldValue.class, new FieldDeserializer(null));
    }

    public static final class FieldSerializer extends StdSerializer<CanonicalFieldValue<?>> {
        private final ValueSerializer<Object> valueSerializer;

        public FieldSerializer() { this(null); }

        FieldSerializer(ValueSerializer<Object> valueSerializer) {
            super(CanonicalFieldValue.class);
            this.valueSerializer = valueSerializer;
        }

        @Override
        public ValueSerializer<?> createContextual(SerializationContext provider, BeanProperty property) {
            JavaType wrapper = property == null ? null
                : property.getType().findSuperType(CanonicalFieldValue.class);
            if (wrapper == null || wrapper.containedTypeCount() != 1) return this;
            return new FieldSerializer(provider.findTypedValueSerializer(
                wrapper.containedType(0), true));
        }

        @Override
        public boolean isEmpty(SerializationContext provider, CanonicalFieldValue<?> value) {
            return value == null || value.isAbsent();
        }

        @Override
        public void serialize(CanonicalFieldValue<?> value, JsonGenerator generator,
                SerializationContext provider) {
            if (value.isAbsent()) {
                throw DatabindException.from(generator,
                    "An absent canonical field must be omitted from its containing object");
            }
            if (value.isNull()) {
                generator.writeNull();
            } else {
                Object present = value.asOptional().orElseThrow();
                if (valueSerializer == null) {
                    provider.writeValue(generator, present);
                } else {
                    valueSerializer.serialize(present, generator, provider);
                }
            }
        }
    }

    public static final class FieldDeserializer extends StdDeserializer<CanonicalFieldValue<?>> {
        private final JavaType valueType;

        public FieldDeserializer() { this(null); }

        private FieldDeserializer(JavaType valueType) {
            super(CanonicalFieldValue.class);
            this.valueType = valueType;
        }

        @Override
        public ValueDeserializer<?> createContextual(DeserializationContext context, BeanProperty property) {
            JavaType wrapper = context.getContextualType();
            if (wrapper == null && property != null) wrapper = property.getType();
            if (wrapper == null || wrapper.containedTypeCount() != 1) {
                throw DatabindException.from(context, "Canonical field requires a declared value type");
            }
            return new FieldDeserializer(wrapper.containedType(0));
        }

        @Override
        public CanonicalFieldValue<?> deserialize(JsonParser parser, DeserializationContext context) {
            return CanonicalFieldValue.of(context.readValue(parser, valueType));
        }

        @Override
        public CanonicalFieldValue<?> getNullValue(DeserializationContext context) {
            return CanonicalFieldValue.nullValue();
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return CanonicalFieldValue.absent();
        }
    }

    /** Keeps an optional/non-null REST field absent when omitted, but rejects explicit JSON null. */
    public static final class NonNullOptionalDeserializer extends StdDeserializer<java.util.Optional<?>> {
        private final JavaType valueType;

        public NonNullOptionalDeserializer() { this(null); }

        private NonNullOptionalDeserializer(JavaType valueType) {
            super(java.util.Optional.class);
            this.valueType = valueType;
        }

        @Override
        public ValueDeserializer<?> createContextual(DeserializationContext context, BeanProperty property) {
            JavaType wrapper = context.getContextualType();
            if (wrapper == null && property != null) wrapper = property.getType();
            if (wrapper == null || wrapper.containedTypeCount() != 1) {
                throw DatabindException.from(context, "Optional field requires a declared value type");
            }
            return new NonNullOptionalDeserializer(wrapper.containedType(0));
        }

        @Override
        public java.util.Optional<?> deserialize(JsonParser parser, DeserializationContext context) {
            return java.util.Optional.of(context.readValue(parser, valueType));
        }

        @Override
        public java.util.Optional<?> getNullValue(DeserializationContext context) {
            throw DatabindException.from(context, "Explicit null is forbidden for an optional non-null field");
        }

        @Override
        public Object getAbsentValue(DeserializationContext context) {
            return java.util.Optional.empty();
        }
    }
}
