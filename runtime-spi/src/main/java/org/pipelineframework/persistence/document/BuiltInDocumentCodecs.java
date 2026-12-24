/*
 * Copyright (c) 2023-2026 Mariano Barcia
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

package org.pipelineframework.persistence.document;

import java.nio.file.Path;
import java.util.Currency;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.pipelineframework.connector.ConnectorConfigurationSnapshot;
import org.pipelineframework.connector.ConnectorPayloadOrigin;
import org.pipelineframework.repository.PayloadReference;

/**
 * Built-in, reflection-free encoders invoked by compiler-generated {@link SnapshotDocumentAdapter}
 * implementations for standard JDK and TPF value types.
 */
public final class BuiltInDocumentCodecs {

    private BuiltInDocumentCodecs() {
    }

    public static void putCurrency(DocumentSink sink, String name, Currency value) {
        Objects.requireNonNull(sink, "sink must not be null");
        sink.putString(name, value == null ? null : value.getCurrencyCode());
    }

    public static void addCurrency(DocumentArraySink sink, Currency value) {
        Objects.requireNonNull(sink, "sink must not be null");
        sink.addString(value == null ? null : value.getCurrencyCode());
    }

    public static void putPath(DocumentSink sink, String name, Path value) {
        Objects.requireNonNull(sink, "sink must not be null");
        sink.putString(name, value == null ? null : value.toString());
    }

    public static void addPath(DocumentArraySink sink, Path value) {
        Objects.requireNonNull(sink, "sink must not be null");
        sink.addString(value == null ? null : value.toString());
    }

    public static void putEnum(DocumentSink sink, String name, Enum<?> value) {
        Objects.requireNonNull(sink, "sink must not be null");
        sink.putString(name, value == null ? null : value.name());
    }

    public static void addEnum(DocumentArraySink sink, Enum<?> value) {
        Objects.requireNonNull(sink, "sink must not be null");
        sink.addString(value == null ? null : value.name());
    }

    public static void putPayloadReference(DocumentSink sink, String name, PayloadReference value) {
        Objects.requireNonNull(sink, "sink must not be null");
        if (value == null) {
            sink.putNull(name);
            return;
        }
        sink.putDocument(name, nested -> writePayloadReference(nested, value));
    }

    public static void addPayloadReference(DocumentArraySink sink, PayloadReference value) {
        Objects.requireNonNull(sink, "sink must not be null");
        if (value == null) {
            sink.addNull();
            return;
        }
        sink.addDocument(nested -> writePayloadReference(nested, value));
    }

    private static void writePayloadReference(DocumentSink sink, PayloadReference ref) {
        sink.putString("provider", ref.provider());
        sink.putString("container", ref.container());
        sink.putString("key", ref.key());
        sink.putString("contentType", ref.contentType());
        sink.putString("codec", ref.codec());
        sink.putString("checksum", ref.checksum());
        sink.putLong("sizeBytes", ref.sizeBytes());
        sink.putString("version", ref.version());
        sink.putDocument("metadata", metaSink -> {
            for (Map.Entry<String, String> entry : ref.metadata().entrySet()) {
                metaSink.putString(entry.getKey(), entry.getValue());
            }
        });
        if (ref.connectorOrigin().isPresent()) {
            ConnectorPayloadOrigin origin = ref.connectorOrigin().get();
            sink.putDocument("connectorOrigin", originSink -> {
                originSink.putString("bindingName", origin.bindingName().value());
                originSink.putDocument("operation", opSink -> {
                    opSink.putString("providerId", origin.operation().providerId().value());
                    opSink.putString("kind", origin.operation().kind().value());
                    opSink.putString("operationId", origin.operation().operationId());
                    opSink.putInt("majorVersion", origin.operation().majorVersion());
                });
                originSink.putInt("providerMajorVersion", origin.providerMajorVersion());
                if (origin.configuration().isPresent()) {
                    ConnectorConfigurationSnapshot cfg = origin.configuration().get();
                    originSink.putDocument("configuration", cfgSink -> {
                        cfgSink.putString("schemaId", cfg.schemaId());
                        cfgSink.putInt("schemaVersion", cfg.schemaVersion());
                        cfgSink.putString("digest", cfg.digest());
                        cfgSink.putArray("connectionReferences", arr -> {
                            for (var connRef : cfg.connectionReferences()) {
                                arr.addString(connRef.value());
                            }
                        });
                    });
                }
            });
        }
    }

    public static <T, S> void putWithCodec(DocumentSink sink, String name, DocumentCodec<T, S> codec, T value) {
        Objects.requireNonNull(sink, "sink must not be null");
        Objects.requireNonNull(codec, "codec must not be null");
        if (value == null) {
            sink.putNull(name);
            return;
        }
        Optional<S> encoded = codec.encode(value);
        if (encoded == null || encoded.isEmpty()) {
            sink.putNull(name);
        } else {
            sink.putValue(name, encoded.get());
        }
    }

    public static <T, S> void addWithCodec(DocumentArraySink sink, DocumentCodec<T, S> codec, T value) {
        Objects.requireNonNull(sink, "sink must not be null");
        Objects.requireNonNull(codec, "codec must not be null");
        if (value == null) {
            sink.addNull();
            return;
        }
        Optional<S> encoded = codec.encode(value);
        if (encoded == null || encoded.isEmpty()) {
            sink.addNull();
        } else {
            sink.addValue(encoded.get());
        }
    }
}
