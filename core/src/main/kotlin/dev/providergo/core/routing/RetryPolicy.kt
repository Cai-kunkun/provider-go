package dev.providergo.core.routing

/**
 * Classification of a failed upstream attempt.
 *
 * Only failures classified as [RetryDecision.RETRY] trigger failover to the next
 * API key or provider. Client errors such as HTTP 400/404/422 are never retried.
 */
public enum class FailureKind {
    /** No connection could be established at all. */
    CONNECT,

    /** Connection succeeded but the upstream did not answer in time. */
    TIMEOUT,

    /** Upstream rejected credentials (401/403). */
    AUTH,

    /** Upstream asked us to slow down (429). */
    RATE_LIMIT,

    /** Upstream returned a 5xx. */
    SERVER,

    /** Invalid client request (400/404/422/...). Never retried. */
    CLIENT,

    /** Response was already started towards the client; retry is forbidden. */
    RESPONSE_STARTED,
}

/** Whether another attempt is allowed, and why. */
public enum class RetryDecision {
    /** Another key/provider may be attempted. */
    RETRY,

    /** Stop: the failure is deterministic for this request. */
    STOP,

    /** Stop: bytes were already sent to the client; never retry. */
    ABORT,
}

/**
 * Retry eligibility rules for the gateway.
 *
 * The rules are intentionally conservative: only authentication, rate limiting,
 * server errors, connect failures and timeouts are eligible. A partially sent
 * response always aborts.
 */
public object RetryPolicy {
    /** Classifies an HTTP status returned by an upstream. */
    public fun classify(statusCode: Int): FailureKind = when (statusCode) {
        401, 403 -> FailureKind.AUTH
        429 -> FailureKind.RATE_LIMIT
        in 500..599 -> FailureKind.SERVER
        in 400..499 -> FailureKind.CLIENT
        else -> FailureKind.SERVER
    }

    /**
     * Decides whether to retry after [kind].
     *
     * @param responseStarted `true` if any byte of the response has been sent to
     * the client; retrying is then impossible because the client already sees a
     * response.
     */
    public fun decide(kind: FailureKind, responseStarted: Boolean): RetryDecision = when {
        responseStarted -> RetryDecision.ABORT
        kind == FailureKind.RESPONSE_STARTED -> RetryDecision.ABORT
        kind == FailureKind.CLIENT -> RetryDecision.STOP
        else -> RetryDecision.RETRY
    }

    /** Convenience: should a status be retried (response not yet started)? */
    public fun isRetryable(statusCode: Int): Boolean =
        decide(classify(statusCode), responseStarted = false) == RetryDecision.RETRY
}
