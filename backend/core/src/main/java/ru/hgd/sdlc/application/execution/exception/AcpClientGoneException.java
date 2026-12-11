package ru.hgd.sdlc.application.execution.exception;

/**
 * Marker signalling that the HTTP client of a streaming ACP assistant turn has
 * disconnected (the {@code OutputStream} write failed with an IOException).
 *
 * <p>Thrown from the streaming controller's {@code onMessage} when a chunk write
 * hits a dead socket. It propagates up to {@link
 * ru.hgd.sdlc.adapters.plugin.agent.acp.AcpJsonRpcClient}, which recognises the
 * marker and downgrades the per-chunk log from WARN to DEBUG (otherwise every
 * late chunk during teardown would emit a "ACP JSON-RPC handler failed" WARN).
 * The cancel bridge is unaffected: {@code completePendingExceptionally} still
 * runs unconditionally, so the pending {@code session/prompt} future completes
 * exceptionally and the turn slot frees at sub-chunk latency.
 *
 * <p>Intentionally a plain {@link RuntimeException} (not an
 * {@link AcpRuntimeException}): it is never surfaced to the HTTP client (the
 * client is, by definition, already gone) and carries no error code — its only
 * role is the {@code instanceof} branch in the JSON-RPC reader.
 */
public class AcpClientGoneException extends RuntimeException {
    public AcpClientGoneException(Throwable cause) {
        super(cause);
    }
}
