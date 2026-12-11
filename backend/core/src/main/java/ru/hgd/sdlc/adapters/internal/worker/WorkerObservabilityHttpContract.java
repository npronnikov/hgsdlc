package ru.hgd.sdlc.adapters.internal.worker;

public final class WorkerObservabilityHttpContract {
    public static final String PATH = "/internal/worker/observability/";
    public static final String WORKER_HEADER = "X-HGSDLC-Worker-Id";
    public static final String INCARNATION_HEADER = "X-HGSDLC-Worker-Incarnation";

    private WorkerObservabilityHttpContract() {}
}
