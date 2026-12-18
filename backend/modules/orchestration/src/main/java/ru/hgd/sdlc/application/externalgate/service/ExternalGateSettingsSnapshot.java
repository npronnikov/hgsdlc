package ru.hgd.sdlc.application.externalgate.service;

import ru.hgd.sdlc.domain.externalgate.*;

/** Explicit compatibility boundary: only a completely absent snapshot is legacy. */
public record ExternalGateSettingsSnapshot(ExternalGateCompletionMode mode, int timeoutSeconds) {
    public static boolean isLegacy(RunExternalGateBindingEntity binding) {
        return binding.getCompletionMode() == null && binding.getCompletionTimeoutSeconds() == null;
    }

    public static ExternalGateSettingsSnapshot from(RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter) {
        if (isLegacy(binding)) {
            if (adapter == null || adapter.getDeletedAt() != null) {
                throw new IllegalStateException("EXTERNAL_ADAPTER_MISSING: legacy binding requires adapter");
            }
            return new ExternalGateSettingsSnapshot(adapter.getCompletionMode(),
                    adapter.getCompletionTimeoutSeconds());
        }
        if (binding.getCompletionMode() == null || binding.getCompletionTimeoutSeconds() == null
                || binding.getCompletionTimeoutSeconds() <= 0) {
            throw new IllegalStateException("CONFIG_INVALID: incomplete External Gate settings snapshot");
        }
        return new ExternalGateSettingsSnapshot(binding.getCompletionMode(),
                binding.getCompletionTimeoutSeconds());
    }
}
