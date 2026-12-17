package org.pipelineframework.connector;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConnectorCallbackContractTest {
    private static final String CALLBACK = """
        {"id":"job.completed","typeContract":{"input":"JobCompleted"},"required":true}
        """;

    @Test
    void schemaSevenRoundTripsCallbackAndLegacySchemasRemainReadable() {
        var manifest = read(7, ",\"callbacks\":[" + CALLBACK + "]");
        var callback = manifest.providers().getFirst().operations().getFirst().callbacks().getFirst();
        assertEquals("job.completed", callback.id());
        assertEquals("JobCompleted", callback.typeContract().inputType());
        assertTrue(callback.required());
        assertEquals(manifest, ConnectorProviderManifestReader.read(new ByteArrayInputStream(
            ConnectorProviderArtifacts.json(manifest).getBytes(StandardCharsets.UTF_8))));
        for (int schema = 1; schema <= 6; schema++) {
            assertTrue(read(schema, "").providers().getFirst().operations().getFirst().callbacks().isEmpty());
            int version = schema;
            assertThrows(IllegalArgumentException.class, () -> read(version, ",\"callbacks\":[]"));
        }
    }

    @Test
    void rejectsDuplicateIdsAndOutputContracts() {
        assertThrows(IllegalArgumentException.class, () -> read(7, ",\"callbacks\":[" + CALLBACK + "," + CALLBACK + "]"));
        assertThrows(IllegalArgumentException.class, () -> new ConnectorOperationCallbackDescriptor(
            "job.completed", new ConnectorOperationTypeContract("JobCompleted", Optional.of("Output")), true));
        var callback = new ConnectorOperationCallbackDescriptor("job.completed",
            new ConnectorOperationTypeContract("JobCompleted", Optional.empty()), true);
        assertThrows(IllegalArgumentException.class, () -> new ConnectorOperationDescriptor("find",
            ConnectorOperationKind.QUERY, 1, Optional.empty(), Optional.empty(), Optional.empty(),
            Optional.of(QueryOperationCardinality.ONE_TO_ONE), Optional.empty(), List.of(callback)));
    }

    @Test
    void runtimeCallbacksMustMatchTheManifestExactly() {
        var callback = new ConnectorOperationCallbackDescriptor("completed",
            new ConnectorOperationTypeContract("Completed", Optional.empty()), true);
        var expected = ConnectorDescriptors.operation(new CallbackOperation(List.of(callback)));
        assertEquals(expected, ConnectorDescriptors.operation(new CallbackOperation(List.of(callback)), expected));
        var changed = new ConnectorOperationCallbackDescriptor("completed",
            new ConnectorOperationTypeContract("DifferentPayload", Optional.empty()), true);
        var extra = new ConnectorOperationCallbackDescriptor("extra",
            new ConnectorOperationTypeContract("Completed", Optional.empty()), false);
        for (var callbacks : List.<List<ConnectorOperationCallbackDescriptor>>of(
            List.of(), List.of(changed), List.of(callback, extra))) {
            assertThrows(IllegalStateException.class,
                () -> ConnectorDescriptors.operation(new CallbackOperation(callbacks), expected));
        }
    }

    private record CallbackOperation(List<ConnectorOperationCallbackDescriptor> callbacks)
        implements CommandOperation<String, Void, String> {
        @Override public String id() { return "start"; }
        @Override public java.util.concurrent.CompletionStage<CommandOutcome<String>> dispatch(CommandInvocation<String, Void> invocation) {
            throw new UnsupportedOperationException("Descriptor-only fixture");
        }
    }

    @Test
    void callbackAuthorityRequiresSecureEndpointAndRedactsTokens() {
        var callback = new ConnectorCallbackContext("job.completed", URI.create("https://example.test/callback?token=secret"));
        assertFalse(callback.toString().contains("secret"));
        assertThrows(IllegalArgumentException.class, () -> new ConnectorCallbackContext("job.completed", URI.create("http://localhost/callback")));
        assertDoesNotThrow(() -> new ConnectorCallbackContext("job.completed", URI.create("http://localhost/callback"),
            ConnectorCallbackContext.UriPolicy.LOCAL_HTTP));
        assertThrows(IllegalArgumentException.class, () -> new ConnectorCallbackContext("job.completed",
            URI.create("http://host.docker.internal/callback")));
        assertDoesNotThrow(() -> new ConnectorCallbackContext("job.completed",
            URI.create("http://host.docker.internal/callback"), ConnectorCallbackContext.UriPolicy.LOCAL_HTTP));
        for (String uri : List.of("/relative", "https://user:password@example.test/callback", "https://example.test/callback#secret")) {
            assertThrows(IllegalArgumentException.class, () -> new ConnectorCallbackContext("job.completed", URI.create(uri)));
        }

        var messageReply = ConnectorCallbackContext.forMessageReply(
            "risk.decision", "corr-123", "signed-secret-token", Optional.of("sqs://reply-queue"));
        assertEquals(Optional.empty(), messageReply.optionalCallbackUri());
        assertEquals(Optional.of("corr-123"), messageReply.correlationId());
        assertEquals(Optional.of("signed-secret-token"), messageReply.resumeToken());
        assertEquals(Optional.of("sqs://reply-queue"), messageReply.replyAddress());
        assertThrows(IllegalStateException.class, messageReply::callbackUri);
        assertFalse(messageReply.toString().contains("signed-secret-token"));
        assertFalse(messageReply.toString().contains("reply-queue"));

        var httpWithTokens = ConnectorCallbackContext.forHttpCallback(
            "job.completed", URI.create("https://example.test/pipeline/callbacks/tok"),
            ConnectorCallbackContext.UriPolicy.HTTPS_ONLY, "corr-1", "tok");
        assertEquals(Optional.of("corr-1"), httpWithTokens.correlationId());
        assertEquals(Optional.of("tok"), httpWithTokens.resumeToken());
        assertEquals("https://example.test/pipeline/callbacks/tok", httpWithTokens.callbackUri().toASCIIString());

        assertThrows(IllegalArgumentException.class, () -> new ConnectorCallbackContext(
            "risk.decision", Optional.empty(), ConnectorCallbackContext.UriPolicy.HTTPS_ONLY,
            Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new ConnectorCallbackContext(
            "risk.decision", Optional.empty(), ConnectorCallbackContext.UriPolicy.HTTPS_ONLY,
            Optional.of("corr-only"), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> new ConnectorCallbackContext(
            "risk.decision", Optional.empty(), ConnectorCallbackContext.UriPolicy.HTTPS_ONLY,
            Optional.empty(), Optional.of("token-only"), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> ConnectorCallbackContext.forMessageReply(
            "risk.decision", "   ", "valid-token", Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> ConnectorCallbackContext.forMessageReply(
            "risk.decision", "corr-1", "a".repeat(8193), Optional.empty()));
        assertThrows(IllegalArgumentException.class, () -> ConnectorCallbackContext.forMessageReply(
            "risk.decision", "corr-1", "bad\ntoken", Optional.empty()));

        var req = new ProviderCallbackAuthenticationRequest(
            new ProviderCallbackRequest("t1", "i1",
                new ConnectorOperationIdentity(ConnectorProviderId.of("asyncapi.client"), "risk.check", ConnectorOperationKind.COMMAND, 1),
                "risk.decision"),
            "MESSAGE",
            java.util.Map.of("ce-type", List.of("com.acme.risk.decision")),
            "{}".getBytes(StandardCharsets.UTF_8),
            List.of(new ProviderCallbackAuthenticationRequest.SecurityRequirement(
                "awsIam", List.of(), List.of(
                    new ProviderCallbackAuthenticationRequest.SecurityTarget("BROKER_ATTRIBUTE", "SenderId"),
                    new ProviderCallbackAuthenticationRequest.SecurityTarget("MESSAGE_HEADER", "x-signature")))));
        assertEquals("MESSAGE", req.method());
    }

    private ConnectorProviderManifest read(int schema, String fields) {
        String json = "{\"schemaVersion\":" + schema + ",\"providers\":[{\"id\":\"test.provider\","
            + "\"version\":{\"major\":1,\"minor\":0},\"operations\":[{\"id\":\"start\","
            + "\"kind\":\"tpf:command\",\"majorVersion\":1" + fields + "}]}]}";
        return ConnectorProviderManifestReader.read(new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
    }
}
