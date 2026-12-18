package ru.hgd.sdlc.application.externalgate.service;

import java.util.UUID;

final class ExternalGateCallbackUrl {
    private ExternalGateCallbackUrl() {
    }

    /** URL generic-колбека /api/external-gates/callback/{runId}/{gateId} — тот, что UI показывает на адаптере. */
    static String forAttempt(String publicBaseUrl, UUID runId, UUID gateId) {
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/external-gates/callback/" + runId + "/" + gateId;
    }
}
