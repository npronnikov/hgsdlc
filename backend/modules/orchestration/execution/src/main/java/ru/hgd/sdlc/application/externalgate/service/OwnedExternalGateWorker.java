package ru.hgd.sdlc.application.externalgate.service;

import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedExternalGateAction;
import ru.hgd.sdlc.application.externalgate.config.ExternalGateProperties;
import ru.hgd.sdlc.application.externalgate.model.RequestParameterException;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpRequest;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ExternalGateHttpResponse;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProviderConfig;
import ru.hgd.sdlc.application.externalgate.port.ExternalGateProviderPort.ProtocolException;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort;
import ru.hgd.sdlc.application.externalgate.port.ExternalHttpTransportPort.ExternalGateTransportException;
import ru.hgd.sdlc.application.externalgate.port.out.RunExternalGateBindingRepository;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork.Candidate;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork.Delivery;
import ru.hgd.sdlc.application.externalgate.service.OwnedExternalGateWork.TriggerObservation;
import ru.hgd.sdlc.domain.externalgate.ExternalGateCompletionMode;

import java.util.Map;
import java.util.Objects;

/** Provider work under the owned dispatcher reservation. No provider request runs within a transaction. */
@Service
@RequiredArgsConstructor
public class OwnedExternalGateWorker implements OwnedExternalGateAction {
    private static final Logger log = LoggerFactory.getLogger(OwnedExternalGateWorker.class);

    private final OwnedExternalGateWork gates;
    private final OwnedExternalGateCallbackResolver resolver;
    private final RunExternalGateBindingRepository bindings;
    private final ExternalAdapterRuntimeAccess access;
    private final ExternalGateProviderRegistry providers;
    private final ExternalHttpTransportPort transport;
    private final ExternalGateRequestParameterService parameters;
    private final ExternalGateProperties properties;

    @Override
    public void process(RunWork work) {
        gates.findDue(work).ifPresent(candidate -> {
            switch (candidate.action()) {
                case APPLY_RESULT -> resolver.apply(work);
                case TRIGGER -> trigger(work, candidate);
                // The dispatcher reserves this Run until the triggering invocation returns.
                case RECOVER_DISPATCH -> gates.recoverDispatch(work, candidate);
                case POLL -> { /* The External Gate timer owns polling. */ }
                case TIMEOUT -> gates.timeout(work);
            }
        });
    }

    public void poll(RunWork work) {
        gates.findDue(work).filter(candidate -> candidate.action() == OwnedExternalGateWork.Action.POLL)
                .ifPresent(candidate -> poll(work, candidate));
    }

    private void trigger(RunWork work, Candidate candidate) {
        var gate = candidate.gate();
        if (gate.getDispatchAttempts() >= properties.getMaxDispatchAttempts()) {
            gates.fail(work, candidate, "DISPATCH_EXHAUSTED", "The trigger retry limit was reached", null, null);
            return;
        }
        var prepared = prepare(work, candidate);
        if (prepared == null) return;
        ExternalGateHttpRequest request;
        try {
            ExternalGateRequestParameters.validateCompletion(prepared.config(), gate.getCompletionMode());
            String callbackUrl = gate.getCompletionMode() == ExternalGateCompletionMode.CALLBACK ? gate.getCallbackUrl() : null;
            var run = candidate.run();
            request = prepared.provider().buildTriggerRequest(prepared.config(), prepared.secret(),
                    new ExternalGateProviderPort.TriggerContext(gate.getId(), gate.getCompletionMode(), callbackUrl,
                            new ExternalGateProviderPort.RunContextParams(run.getId(), run.getWorkBranch(), Map.of()),
                            parameters.resolve(prepared.config(), run, gate.getId(), callbackUrl)));
            var crumb = prepared.provider().buildCrumbRequest(prepared.config(), prepared.secret());
            if (crumb.isPresent() && gates.isDue(work, candidate)) {
                try {
                    var received = transport.execute(crumb.get(), properties.getHttpTimeout());
                    if (received.statusCode() == 200) {
                        request = prepared.provider().applyCrumb(prepared.config(), request, received);
                    }
                } catch (ExternalGateTransportException ignored) {
                    log.debug("Optional External Gate crumb lookup unavailable for Run {}", work.runId());
                }
            }
        } catch (RequestParameterException failure) {
            gates.fail(work, candidate, failure.code(), failure.getMessage(), null, null);
            return;
        } catch (ProtocolException failure) {
            if (!failure.isRetryable()) gates.fail(work, candidate, failure.code(), failure.getMessage(), null, null);
            return;
        }
        var claim = gates.claimTrigger(work, candidate, ExternalGateRedactor.redactRequest(request));
        if (claim.isEmpty() || !gates.canDeliver(work, claim.get())) {
            applySavedIfDue(work);
            return;
        }
        var observed = sendTrigger(prepared, request);
        try {
            gates.finishTrigger(work, claim.get(), observed);
        } catch (RuntimeException failure) {
            // A response or commit acknowledgement may have been lost. The already-claimed POST cannot be replayed.
            log.warn("External Gate trigger observation deferred for Run {} ({})", work.runId(),
                    failure.getClass().getSimpleName());
            gates.finishTrigger(work, claim.get(), new TriggerObservation(Delivery.UNKNOWN, observed.response(),
                    null, "DELIVERY_UNKNOWN", "Could not commit trigger observation", observed.durationMs()));
        }
        applySavedIfDue(work);
    }

    private TriggerObservation sendTrigger(Setup prepared, ExternalGateHttpRequest request) {
        var start = System.nanoTime();
        ExternalGateHttpResponse response = null;
        try {
            response = transport.execute(request, properties.getHttpTimeout());
            // A failed GET after 303 says nothing about whether the server accepted the POST.
            if (response.followedSeeOther() && response.statusCode() >= 300) {
                return new TriggerObservation(Delivery.UNKNOWN, response, null, "DELIVERY_UNKNOWN",
                        "GET after trigger redirect returned HTTP " + response.statusCode(), elapsedMs(start));
            }
            var outcome = prepared.provider().parseTriggerResponse(prepared.config(), response);
            boolean accepted = outcome.accepted() && outcome.queueUrl() != null && !outcome.queueUrl().isBlank();
            if (accepted) {
                return new TriggerObservation(Delivery.ACCEPTED, response, outcome.queueUrl(), null, null, elapsedMs(start));
            }
            var status = response.statusCode();
            var delivery = status >= 500 || (status >= 200 && status < 300) ? Delivery.UNKNOWN : Delivery.REJECTED;
            return new TriggerObservation(delivery, response, null,
                    delivery == Delivery.UNKNOWN ? "DELIVERY_UNKNOWN" : Objects.requireNonNullElse(outcome.errorCode(), "TRIGGER_REJECTED"),
                    Objects.requireNonNullElse(outcome.errorMessage(), "The trigger response did not confirm delivery"),
                    elapsedMs(start));
        } catch (ExternalGateTransportException failure) {
            boolean unknown = failure.isRequestPossiblySent();
            return new TriggerObservation(unknown ? Delivery.UNKNOWN : Delivery.DEFINITELY_UNSENT, response, null,
                    unknown ? "DELIVERY_UNKNOWN" : "TRANSPORT_UNREACHABLE", failure.getMessage(), elapsedMs(start));
        } catch (RuntimeException failure) {
            return new TriggerObservation(Delivery.UNKNOWN, response, null, "DELIVERY_UNKNOWN",
                    "The provider response could not be verified", elapsedMs(start));
        }
    }

    private void poll(RunWork work, Candidate candidate) {
        var prepared = prepare(work, candidate);
        if (prepared == null || !gates.isDue(work, candidate)) return;
        var gate = candidate.gate();
        ExternalGateHttpRequest request;
        try {
            request = prepared.provider().buildPollRequest(prepared.config(),
                    new ExternalGateProviderPort.ProviderExecutionState(gate.getExternalPhase(), gate.getExternalLocator()),
                    prepared.secret());
        } catch (ProtocolException failure) {
            // An invalid saved locator cannot recover like a temporarily missing queue item (HTTP 404).
            gates.savePollError(work, candidate, failure.code(), failure.getMessage(), null, null);
            return;
        }
        ExternalGateHttpResponse response = null;
        try {
            response = transport.execute(request, properties.getHttpTimeout());
            var outcome = prepared.provider().parsePollResponse(prepared.config(), response);
            if (outcome instanceof ExternalGateProviderPort.PollPending pending) {
                gates.reschedulePoll(work, candidate, pending, ExternalGateProperties.POLL_INTERVAL,
                        request, response, null);
            } else if (outcome instanceof ExternalGateProviderPort.PollTerminal terminal) {
                gates.saveTerminalPoll(work, candidate, terminal.terminal(), request, response);
            }
        } catch (ExternalGateTransportException failure) {
            gates.reschedulePoll(work, candidate, null, ExternalGateProperties.POLL_INTERVAL,
                    request, null, "TRANSPORT_UNREACHABLE");
        } catch (ProtocolException failure) {
            boolean missingLocator = "LOCATOR_LOST".equals(failure.code());
            if (failure.isRetryable() || missingLocator) {
                gates.reschedulePoll(work, candidate, null,
                        ExternalGateProperties.POLL_INTERVAL.multipliedBy(missingLocator ? 2 : 1),
                        request, response, failure.code());
            } else {
                gates.savePollError(work, candidate, failure.code(), failure.getMessage(), request, response);
            }
        }
    }

    private Setup prepare(RunWork work, Candidate candidate) {
        var gate = candidate.gate();
        try {
            var binding = bindings.findById(gate.getBindingId()).orElseThrow(() ->
                    new ProtocolException("BINDING_MISSING", "The External Gate binding is missing", false));
            var provider = providers.require(gate.getProviderType());
            var config = provider.parseAndValidate(binding.getConfigYaml());
            var credentials = access.read(gate.getAdapterId(), gate.getCompletionMode());
            ExternalGateSettingsSnapshot.from(binding, credentials.adapter());
            return new Setup(provider, config, credentials.secret());
        } catch (RuntimeException failure) {
            if (failure instanceof DataAccessException || failure instanceof TransactionException
                    || failure.getCause() instanceof DataAccessException || failure.getCause() instanceof TransactionException) {
                throw failure;
            }
            if (failure instanceof ProtocolException protocol && protocol.isRetryable()) return null;
            String message = Objects.requireNonNullElse(failure.getMessage(), "Invalid External Gate setup");
            String code = failure instanceof ProtocolException protocol ? protocol.code()
                    : message.contains(":") && message.substring(0, message.indexOf(':')).matches("[A-Z_]{1,64}")
                            ? message.substring(0, message.indexOf(':')) : "CONFIG_INVALID";
            if (candidate.action() == OwnedExternalGateWork.Action.POLL) {
                gates.savePollError(work, candidate, code, message, null, null);
            } else {
                gates.fail(work, candidate, code, message, null, null);
            }
            return null;
        }
    }

    private void applySavedIfDue(RunWork work) {
        gates.findDue(work).filter(candidate -> candidate.action() == OwnedExternalGateWork.Action.APPLY_RESULT)
                .ifPresent(candidate -> resolver.apply(work));
    }

    private static long elapsedMs(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    private record Setup(ExternalGateProviderPort provider, ProviderConfig config, String secret) {
        @Override public String toString() { return "External Gate setup"; }
    }
}
