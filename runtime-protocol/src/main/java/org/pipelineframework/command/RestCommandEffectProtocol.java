package org.pipelineframework.command;

import java.util.Set;

/**
 * Stable paths and protocol identity signed by workers when requesting Coordinator-owned
 * Command effect store operations.
 */
public final class RestCommandEffectProtocol {
    public static final String PROTOCOL_CAPABILITY = "command-effects-authority-v1";
    public static final String ROOT = "/pipeline/coordinator/command-effects";
    public static final String FIND_RESOURCE_PATH = "/find";
    public static final String CREATE_PENDING_RESOURCE_PATH = "/create-pending";
    public static final String CREATE_ATTEMPT_RESOURCE_PATH = "/create-attempt";
    public static final String CLAIM_PENDING_DISPATCH_RESOURCE_PATH = "/claim-pending-dispatch";
    public static final String RECONCILE_SUCCEEDED_RESOURCE_PATH = "/reconcile-succeeded";
    public static final String MARK_DISPATCHING_RESOURCE_PATH = "/mark-dispatching";
    public static final String MARK_SUCCEEDED_RESOURCE_PATH = "/mark-succeeded";
    public static final String MARK_OUTCOME_RESOURCE_PATH = "/mark-outcome";

    public static final String FIND_PATH = ROOT + FIND_RESOURCE_PATH;
    public static final String CREATE_PENDING_PATH = ROOT + CREATE_PENDING_RESOURCE_PATH;
    public static final String CREATE_ATTEMPT_PATH = ROOT + CREATE_ATTEMPT_RESOURCE_PATH;
    public static final String CLAIM_PENDING_DISPATCH_PATH = ROOT + CLAIM_PENDING_DISPATCH_RESOURCE_PATH;
    public static final String RECONCILE_SUCCEEDED_PATH = ROOT + RECONCILE_SUCCEEDED_RESOURCE_PATH;
    public static final String MARK_DISPATCHING_PATH = ROOT + MARK_DISPATCHING_RESOURCE_PATH;
    public static final String MARK_SUCCEEDED_PATH = ROOT + MARK_SUCCEEDED_RESOURCE_PATH;
    public static final String MARK_OUTCOME_PATH = ROOT + MARK_OUTCOME_RESOURCE_PATH;

    public static final Set<String> ALL_PATHS = Set.of(
        FIND_PATH,
        CREATE_PENDING_PATH,
        CREATE_ATTEMPT_PATH,
        CLAIM_PENDING_DISPATCH_PATH,
        RECONCILE_SUCCEEDED_PATH,
        MARK_DISPATCHING_PATH,
        MARK_SUCCEEDED_PATH,
        MARK_OUTCOME_PATH);

    public static final String METHOD = "POST";

    private RestCommandEffectProtocol() {
    }
}
