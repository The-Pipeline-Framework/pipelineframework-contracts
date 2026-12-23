package org.pipelineframework.command;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.pipelineframework.connector.CommandMachineConfirmation;
import org.pipelineframework.connector.CommandRecoveryBinding;
import org.pipelineframework.connector.CommandRecoveryTarget;
import org.pipelineframework.connector.CommandReference;
import org.pipelineframework.connector.CommandReferencePurpose;
import org.pipelineframework.connector.ConnectorBindingName;
import org.pipelineframework.connector.ConnectorConfigurationSnapshot;
import org.pipelineframework.connector.ConnectorOperationIdentity;
import org.pipelineframework.connector.ConnectorOperationKind;
import org.pipelineframework.connector.ConnectorProviderId;

import static org.junit.jupiter.api.Assertions.*;

class RestCommandEffectProtocolTest {
    private static final String SHA = "a".repeat(64);

    @Test
    void protocolPathsCoverAllOperationsUnderRoot() {
        assertEquals("command-effects-authority-v1", RestCommandEffectProtocol.PROTOCOL_CAPABILITY);
        assertEquals("/pipeline/coordinator/command-effects", RestCommandEffectProtocol.ROOT);
        assertEquals("POST", RestCommandEffectProtocol.METHOD);
        assertEquals(8, RestCommandEffectProtocol.ALL_PATHS.size());
        for (String path : RestCommandEffectProtocol.ALL_PATHS) {
            assertTrue(path.startsWith(RestCommandEffectProtocol.ROOT + "/"), path);
        }
    }

    @Test
    void typedValueValidatesEncodingAndNonBlankFields() {
        var jsonVal = new CommandEffectTypedValue("com.example.Input", "json", "{\"a\":1}");
        assertEquals("json", jsonVal.encoding());
        var protoVal = new CommandEffectTypedValue("com.example.Proto", "protobuf-json", "{}");
        assertEquals("protobuf-json", protoVal.encoding());

        assertThrows(IllegalArgumentException.class, () -> new CommandEffectTypedValue(" ", "json", "{}"));
        assertThrows(IllegalArgumentException.class, () -> new CommandEffectTypedValue("com.example.Input", "xml", "{}"));
        assertThrows(IllegalArgumentException.class, () -> new CommandEffectTypedValue("com.example.Input", "json", "  "));
    }

    @Test
    void requestAndResponseRecordsEnforceCanonicalInvariants() {
        var find = new CommandEffectFindRequest("worker-1", "entry-1", Optional.of("tenant-a"), "cmd-1");
        assertEquals("cmd-1", find.commandId());
        assertThrows(IllegalArgumentException.class,
            () -> new CommandEffectFindRequest(" worker-1", "entry-1", Optional.empty(), "cmd-1"));
        assertThrows(IllegalArgumentException.class,
            () -> new CommandEffectFindRequest("worker-1", "entry-1", Optional.of(" tenant-a "), "cmd-1"));

        var opId = new ConnectorOperationIdentity(new ConnectorProviderId("example.provider"), "send", ConnectorOperationKind.COMMAND, 1);
        var cfg = new ConnectorConfigurationSnapshot("example.schema", 1, SHA, List.of());
        var binding = new CommandRecoveryBinding(
            "tenant-a", "cmd-1", "occ-1", "att-1", "exec-1", "pipe-1", "contract-1", "rel-1", "step-1",
            opId, 1, new ConnectorBindingName("main"), "com.example.In", "com.example.Out", SHA, cfg,
            new CommandRecoveryTarget("example.target", cfg));
        var snapshot = new CommandOutcomeSnapshot(
            opId, 1, cfg, CommandEffectStatus.SUCCEEDED, "ok", Set.of(),
            CommandMachineConfirmation.PROVIDER_ACKNOWLEDGED, false, List.of());
        var receipt = new CommandReconciliationReceipt(
            new CommandReference("tx", "id-1", CommandReferencePurpose.RECONCILIATION), SHA, 100L);
        var outVal = new CommandEffectTypedValue("com.example.Out", "json", "{\"ok\":true}");

        var reconcile = new CommandEffectReconcileSucceededRequest(
            "worker-1", "entry-1", binding, CommandEffectStatus.AMBIGUOUS, outVal, snapshot, receipt, 100L);
        assertEquals(CommandEffectStatus.AMBIGUOUS, reconcile.expectedStatus());
        assertThrows(IllegalArgumentException.class, () -> new CommandEffectReconcileSucceededRequest(
            "worker-1", "entry-1", binding, CommandEffectStatus.PENDING, outVal, snapshot, receipt, 100L));

        var outcomeReq = new CommandEffectMarkOutcomeRequest(
            "worker-1", "entry-1", Optional.of("tenant-a"), "cmd-1", Optional.of("att-1"),
            CommandEffectStatus.FAILED_RETRYABLE, Optional.of("java.io.IOException"),
            Optional.of("boom"), Optional.empty(), 10L);
        assertEquals(CommandEffectStatus.FAILED_RETRYABLE, outcomeReq.status());
        assertThrows(IllegalArgumentException.class, () -> new CommandEffectMarkOutcomeRequest(
            "worker-1", "entry-1", Optional.empty(), "cmd-1", Optional.empty(),
            CommandEffectStatus.SUCCEEDED, Optional.empty(), Optional.empty(), Optional.empty(), 10L));
        assertThrows(IllegalArgumentException.class, () -> new CommandEffectMarkOutcomeRequest(
            "worker-1", "entry-1", Optional.empty(), "cmd-1", Optional.empty(),
            CommandEffectStatus.PENDING, Optional.empty(), Optional.empty(), Optional.empty(), 10L));

        assertTrue(CommandEffectResponse.empty().encodedSnapshotJson().isEmpty());
        assertEquals("{}", CommandEffectResponse.of("{}").encodedSnapshotJson().orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> CommandEffectResponse.of(" "));

        var error = new CommandEffectErrorResponse(CommandEffectErrorResponse.CODE_CONFLICT, "conflict");
        assertEquals("CONFLICT", error.code());
        assertEquals("NOT_FOUND", CommandEffectErrorResponse.CODE_NOT_FOUND);
        assertThrows(IllegalArgumentException.class, () -> new CommandEffectErrorResponse(" ", "msg"));
    }
}
