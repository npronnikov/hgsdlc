package ru.hgd.sdlc.application.externalgate.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.externalgate.port.out.ExternalAdapterConfigRepository;
import ru.hgd.sdlc.application.externalgate.port.out.SecretStorePort;
import ru.hgd.sdlc.domain.externalgate.ExternalAdapterConfigEntity;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;
import java.nio.charset.StandardCharsets;

@Service
public class ExternalAdapterRuntimeAccess {
    private final ExternalAdapterConfigRepository adapters;
    private final SecretStorePort secrets;

    public ExternalAdapterRuntimeAccess(ExternalAdapterConfigRepository adapters, SecretStorePort secrets) {
        this.adapters = adapters;
        this.secrets = secrets;
    }

    public record Access(ExternalAdapterConfigEntity adapter, String secret) {
        @Override public String toString() { return "ExternalAdapterAccess[redacted]"; }
    }

    /** Resolve the current secret before a concurrent replacement can delete its reference. */
    @Transactional
    public Access read(String id, ExternalGateCompletionMode savedMode) {
        ExternalAdapterConfigEntity adapter = lock(id);
        requireCallbackToken(adapter, savedMode);
        try {
            return new Access(adapter, new String(secrets.resolve(adapter.getSecretRef()), StandardCharsets.UTF_8));
        } catch (RuntimeException ex) {
            throw new IllegalStateException("SECRET_UNAVAILABLE: adapter secret cannot be resolved", ex);
        }
    }

    @Transactional
    public void validateCallbackToken(String id, ExternalGateCompletionMode savedMode) {
        requireCallbackToken(lock(id), savedMode);
    }

    private ExternalAdapterConfigEntity lock(String id) {
        return adapters.lockById(id).filter(adapter -> adapter.getDeletedAt() == null)
                .orElseThrow(() -> new IllegalStateException("EXTERNAL_ADAPTER_MISSING: " + id));
    }

    private void requireCallbackToken(ExternalAdapterConfigEntity adapter, ExternalGateCompletionMode mode) {
        if (mode == ExternalGateCompletionMode.CALLBACK
                && (adapter.getCallbackTokenHash() == null || adapter.getCallbackTokenHash().isBlank())) {
            throw new IllegalStateException("CALLBACK_TOKEN_MISSING: callback-токен отсутствует");
        }
    }
}
