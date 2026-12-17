package org.pipelineframework.connector;

import java.net.URI;
import java.util.Objects;
import java.util.Optional;

/**
 * Transient framework-supplied callback or asynchronous reply correlation authority.
 * Never include its URI, resume token, or reply address in persisted effect evidence or logs.
 */
public record ConnectorCallbackContext(
    String callbackId,
    Optional<URI> optionalCallbackUri,
    UriPolicy uriPolicy,
    Optional<String> correlationId,
    Optional<String> resumeToken,
    Optional<String> replyAddress
) {
    private static final int MAX_TOKEN_LENGTH = 8192;

    public enum UriPolicy {
        HTTPS_ONLY,
        /** Explicit host opt-in for local deployments, including container-network hostnames. */
        LOCAL_HTTP
    }

    public ConnectorCallbackContext(String callbackId, URI callbackUri) {
        this(callbackId, callbackUri, UriPolicy.HTTPS_ONLY);
    }

    public ConnectorCallbackContext(String callbackId, URI callbackUri, UriPolicy uriPolicy) {
        this(callbackId, Optional.of(Objects.requireNonNull(callbackUri, "callback URI must not be null")),
            uriPolicy, Optional.empty(), Optional.empty(), Optional.empty());
    }

    /** Creates HTTP callback authority carrying both the signed callback URL and raw correlation/resume tokens. */
    public static ConnectorCallbackContext forHttpCallback(
        String callbackId,
        URI callbackUri,
        UriPolicy uriPolicy,
        String correlationId,
        String resumeToken
    ) {
        return new ConnectorCallbackContext(
            callbackId,
            Optional.of(Objects.requireNonNull(callbackUri, "callback URI must not be null")),
            uriPolicy,
            Optional.of(Objects.requireNonNull(correlationId, "correlationId must not be null")),
            Optional.of(Objects.requireNonNull(resumeToken, "resumeToken must not be null")),
            Optional.empty());
    }

    /** Creates non-HTTP messaging reply authority for static or dynamic broker reply channels. */
    public static ConnectorCallbackContext forMessageReply(
        String callbackId,
        String correlationId,
        String resumeToken,
        Optional<String> replyAddress
    ) {
        return new ConnectorCallbackContext(
            callbackId,
            Optional.empty(),
            UriPolicy.HTTPS_ONLY,
            Optional.of(Objects.requireNonNull(correlationId, "correlationId must not be null")),
            Optional.of(Objects.requireNonNull(resumeToken, "resumeToken must not be null")),
            Objects.requireNonNull(replyAddress, "replyAddress must not be null"));
    }

    public ConnectorCallbackContext {
        callbackId = ConnectorProviderId.require(callbackId, "callback ID");
        optionalCallbackUri = Objects.requireNonNull(optionalCallbackUri, "callback URI optional must not be null");
        uriPolicy = Objects.requireNonNull(uriPolicy, "callback URI policy must not be null");
        correlationId = validateOptionalToken(correlationId, "correlationId");
        resumeToken = validateOptionalToken(resumeToken, "resumeToken");
        replyAddress = validateOptionalToken(replyAddress, "replyAddress");
        if (optionalCallbackUri.isEmpty() && (correlationId.isEmpty() || resumeToken.isEmpty())) {
            throw new IllegalArgumentException(
                "callback context must supply either a callback URI or both correlationId and resumeToken");
        }
        if (optionalCallbackUri.isPresent()) {
            URI uri = optionalCallbackUri.orElseThrow();
            boolean secure = "https".equalsIgnoreCase(uri.getScheme());
            boolean allowPlaintext = uriPolicy == UriPolicy.LOCAL_HTTP && "http".equalsIgnoreCase(uri.getScheme());
            if ((!secure && !allowPlaintext) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null) {
                throw new IllegalArgumentException("callback URI must be an absolute HTTPS endpoint without user info or fragment"
                    + " (HTTP requires explicit local policy)");
            }
        }
    }

    /** Returns the HTTP callback URI when present, failing closed when this context targets a non-HTTP reply channel. */
    public URI callbackUri() {
        return optionalCallbackUri.orElseThrow(() ->
            new IllegalStateException("callback context for '" + callbackId + "' has no HTTP callback URI"));
    }

    private static Optional<String> validateOptionalToken(Optional<String> raw, String label) {
        Objects.requireNonNull(raw, label + " must not be null");
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        String value = raw.orElseThrow().trim();
        if (value.isEmpty() || value.length() > MAX_TOKEN_LENGTH
            || value.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("invalid callback " + label);
        }
        return Optional.of(value);
    }

    @Override
    public String toString() {
        return "ConnectorCallbackContext[callbackId=" + callbackId
            + ", callbackUri=<redacted>, resumeToken=<redacted>, replyAddress=<redacted>]";
    }
}
