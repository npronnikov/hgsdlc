package ru.hgd.sdlc.application.webhook.port.in;

/** Bounded recovery of committed, due notification work. Each delivery retains its own durable lease. */
public interface NotificationDeliveryUseCase {
    default Summary deliverDue(int limit) { return deliverDue(limit, () -> {}); }
    Summary deliverDue(int limit, Runnable admissionCheck);
    record Summary(long processed, long delivered, long deferred, long failed) {}
}
