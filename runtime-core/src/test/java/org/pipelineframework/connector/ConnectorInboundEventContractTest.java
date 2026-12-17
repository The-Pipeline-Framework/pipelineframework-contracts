package org.pipelineframework.connector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ConnectorInboundEventContractTest {

    @Test
    void schemaNineRoundTripsInboundEventsAndLegacySchemasRejectThem() {
        var event = new ConnectorInboundEventDescriptor(
            "order.created", 1, new ConnectorOperationTypeContract("OrderCreatedEvent", Optional.empty()));
        var provider = new ConnectorProviderArtifactDescriptor(
            new ConnectorProviderDescriptor(ConnectorProviderId.of("asyncapi.client"),
                new ConnectorProviderVersion(1, 0), Optional.empty()),
            List.of(),
            List.of(),
            List.of(event));
        var manifest = ConnectorProviderArtifacts.manifestFromArtifacts(List.of(provider));
        assertEquals(9, manifest.schemaVersion());
        String json = ConnectorProviderArtifacts.json(manifest);
        var roundTripped = ConnectorProviderManifestReader.read(
            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(manifest, roundTripped);

        var catalog = new ConnectorProviderManifestCatalog(List.of(roundTripped));
        var resolved = catalog.requireInboundEvent(ConnectorProviderId.of("asyncapi.client"), 1, "order.created", 1);
        assertEquals("OrderCreatedEvent", resolved.typeContract().inputType());

        // Legacy schema 8 rejects inboundEvents field
        String legacyJson = json.replace("\"schemaVersion\":9", "\"schemaVersion\":8");
        assertThrows(IllegalArgumentException.class, () -> ConnectorProviderManifestReader.read(
            new ByteArrayInputStream(legacyJson.getBytes(StandardCharsets.UTF_8))));

        // Inbound event cannot declare an output type
        assertThrows(IllegalArgumentException.class, () -> new ConnectorInboundEventDescriptor(
            "bad.event", 1, new ConnectorOperationTypeContract("In", Optional.of("Out"))));
    }

    @Test
    void validatesInboundEventAuthenticationBoundsAndRedactsToString() {
        var req = new InboundEventAuthenticationRequest(
            new InboundEventRequest(ConnectorBindingName.of("orders"),
                new ConnectorInboundEventIdentity(ConnectorProviderId.of("http.client"), "invoice.paid", 1), 1),
            "POST",
            Map.of("X-Signature", List.of("secret-sig")),
            "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8),
            List.of());
        assertFalse(req.toString().contains("secret-sig"));
        assertTrue(new AuthenticatedInboundEvent("tenant-1", "stripe-webhook").tenantId().equals("tenant-1"));
        assertThrows(IllegalArgumentException.class, () -> new InboundEventAuthenticationRequest(
            req.event(), "GET", Map.of(), new byte[0], List.of()));
    }
}
