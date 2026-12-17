package org.pipelineframework.connector;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * Application-owned authenticator for inbound event triggers (AsyncAPI {@code action: receive} and
 * OpenAPI 3.1 {@code webhooks}).
 *
 * <p>Verifies signatures, tokens, or broker identity against application-managed secrets and maps
 * the verified sender to a tenant and actor identity; returns {@link Optional#empty()} to fail closed.</p>
 */
@FunctionalInterface
public interface InboundEventAuthenticator {
    CompletionStage<Optional<AuthenticatedInboundEvent>> authenticate(InboundEventAuthenticationRequest request);
}
