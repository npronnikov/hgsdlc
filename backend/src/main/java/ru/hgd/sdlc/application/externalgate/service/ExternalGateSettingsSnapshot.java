package ru.hgd.sdlc.application.externalgate.service;

import ru.hgd.sdlc.domain.externalgate.*;

/** Explicit compatibility boundary: only a completely absent snapshot is legacy. */
public record ExternalGateSettingsSnapshot(ExternalGateCompletionMode mode, int timeoutSeconds, int pollSeconds) {
    public static boolean isLegacy(RunExternalGateBindingEntity binding) {
        return binding.getCompletionMode() == null && binding.getCompletionTimeoutSeconds() == null
                && binding.getPollIntervalSeconds() == null;
    }

    public static ExternalGateSettingsSnapshot from(RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter) {
        if (isLegacy(binding)) {
            if (adapter == null || adapter.getDeletedAt() != null) {
                throw new IllegalStateException("EXTERNAL_ADAPTER_MISSING: legacy binding requires adapter");
            }
            return new ExternalGateSettingsSnapshot(adapter.getCompletionMode(),
                    adapter.getCompletionTimeoutSeconds(), adapter.getPollIntervalSeconds());
        }
        if (binding.getCompletionMode() == null || binding.getCompletionTimeoutSeconds() == null
                || binding.getCompletionTimeoutSeconds() <= 0 || binding.getPollIntervalSeconds() == null
                || binding.getPollIntervalSeconds() <= 0) {
            throw new IllegalStateException("CONFIG_INVALID: incomplete External Gate settings snapshot");
        }
        return new ExternalGateSettingsSnapshot(binding.getCompletionMode(),
                binding.getCompletionTimeoutSeconds(), binding.getPollIntervalSeconds());
    }

    public static int pollSeconds(ExternalGateExecutionEntity execution, RunExternalGateBindingEntity binding,
            ExternalAdapterConfigEntity adapter) {
        from(binding, adapter); // Reject partial snapshots even if execution happens to be complete.
        if (execution.getPollIntervalSeconds() != null && execution.getPollIntervalSeconds() > 0) {
            return execution.getPollIntervalSeconds();
        }
        if (isLegacy(binding) && execution.getPollIntervalSeconds() == null) {
            return adapter.getPollIntervalSeconds();
        }
        throw new IllegalStateException("CONFIG_INVALID: missing execution poll interval");
    }
}
