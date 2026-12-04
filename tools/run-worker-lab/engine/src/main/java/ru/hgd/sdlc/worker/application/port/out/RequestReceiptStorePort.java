package ru.hgd.sdlc.worker.application.port.out;

import java.util.UUID;
import java.util.function.Supplier;

/** Executes an idempotent action and saves its response in the caller's transaction. */
public interface RequestReceiptStorePort {
    <T> T once(String actor, UUID key, String scope, Object request, Class<T> type, Supplier<T> action);
}
