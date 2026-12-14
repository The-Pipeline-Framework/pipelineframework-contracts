package org.pipelineframework.orchestrator;

import java.util.Optional;

import io.smallrye.mutiny.Uni;

/**
 * Pluggable SPI that resolves the active {@link TenantBudgetPolicy} for a tenant and optional scope.
 */
public interface TenantBudgetPolicyProvider {

    default String providerName() {
        return "config";
    }

    default int priority() {
        return 0;
    }

    /**
     * Resolves the budget policy applicable to the specified tenant and optional scope.
     *
     * @param tenantId tenant identifier
     * @param scopeId optional deployment/environment scope identifier
     * @return resolved budget policy (never null)
     */
    Uni<TenantBudgetPolicy> resolve(String tenantId, Optional<String> scopeId);
}
