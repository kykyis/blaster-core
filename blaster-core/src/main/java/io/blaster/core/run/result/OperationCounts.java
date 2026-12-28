package io.blaster.core.run.result;

import java.util.Map;
import java.util.Set;

/** One final outcome per operation. Control cancellations do not contribute latency samples. */
public record OperationCounts(long started, long successes, long errors, long cancelled,
        Map<String, Long> reasons, LatencySummary latency) {
    private static final Set<String> CODES = Set.of(
            "PREPARATION_FAILED", "ACQUIRE_FAILED", "ACQUIRE_TIMEOUT", "TIMEOUT", "TRANSPORT_FAILED",
            "PROTOCOL_FAILED", "CODEC_FAILED", "CHECK_FAILED", "INVALID_CHECK_RESULT", "RUN_STOP",
            "VU_DEADLINE", "INTERRUPTED", "CANCELLED", "INVALID_REQUEST", "INVALID_FALLBACK_RESPONSE",
            "CONNECT_FAILED", "RESPONSE_INCOMPLETE", "INVALID_HTTP_RESPONSE", "UNSUPPORTED_PROTOCOL_SWITCH",
            "RESPONSE_TOO_LARGE", "WRITE_FAILED", "DNS_FAILED", "CONNECT_TIMEOUT", "TRANSPORT_CLOSED",
            "POOL_QUEUE_FULL", "ORIGIN_LIMIT_REACHED", "TLS_HANDSHAKE_FAILED", "TLS_HANDSHAKE_TIMEOUT",
            "INVALID_CHARSET", "INVALID_TEXT", "UNSUPPORTED_CONTENT_ENCODING", "EMPTY_JSON_BODY",
            "INVALID_JSON", "DTO_MAPPING_FAILED", "CANNOT_EXTRACT_DATA");

    /** Keep arbitrary adapter diagnostics out of aggregate labels and console output. */
    public static String reasonCode(String reason) {
        return CODES.contains(reason) ? reason : "OTHER";
    }

    public OperationCounts {
        reasons = Map.copyOf(reasons);
    }

    public long completed() {
        return successes + errors + cancelled;
    }

    public long unfinished() {
        return started - completed();
    }
}
