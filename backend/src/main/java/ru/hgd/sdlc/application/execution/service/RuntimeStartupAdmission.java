package ru.hgd.sdlc.application.execution.service;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.domain.shared.ConflictException;

/** Recovery runners must finish before HTTP or scheduled creation admits a new Run. */
@Component
public class RuntimeStartupAdmission {
    private volatile boolean ready;

    @EventListener(ApplicationReadyEvent.class)
    public void applicationReady() { ready = true; }

    public boolean isReady() { return ready; }

    public void requireReady() {
        if (!ready) throw new ConflictException("Runtime startup recovery is in progress");
    }
}
