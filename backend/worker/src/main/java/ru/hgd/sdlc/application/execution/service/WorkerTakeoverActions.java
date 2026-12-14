package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.command.CompleteTakeoverCommand;
import ru.hgd.sdlc.application.execution.command.StartTakeoverCommand;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.result.TakeoverResult;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;

import java.util.UUID;
import java.util.function.Supplier;

@Service
public class WorkerTakeoverActions {
    private final OwnedHumanTakeover commands;
    private final ObjectProvider<RunActivityRegistry> activities;
    private final ObjectProvider<OwnedRunDispatcher> dispatcher;

    public WorkerTakeoverActions(OwnedHumanTakeover commands, ObjectProvider<RunActivityRegistry> activities,
            ObjectProvider<OwnedRunDispatcher> dispatcher) {
        this.commands = commands;
        this.activities = activities;
        this.dispatcher = dispatcher;
    }

    public TakeoverResult start(RunWork work, UUID gateId, StartTakeoverCommand command, User actor) {
        return TakeoverResult.from(withWriter(work.runId(), () -> commands.start(work, gateId, command, actor)));
    }

    public TakeoverResult complete(RunWork work, UUID gateId, CompleteTakeoverCommand command, User actor) {
        var result = withWriter(work.runId(), () -> commands.complete(work, gateId, command, actor));
        if (result.run().getStatus() == RunStatus.QUEUED) {
            dispatcher.ifAvailable(owner -> owner.wake(new Identity(work.workerId(), work.incarnationId()), work.runId()));
        }
        return TakeoverResult.from(result);
    }

    private <T> T withWriter(UUID runId, Supplier<T> action) {
        var writers = activities.getIfAvailable();
        if (writers == null) {
            throw new RunWorkerUnavailableException("The assigned Run worker is unavailable");
        }
        try (var writer = writers.enterWriter(runId)) {
            return action.get();
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ConflictException("workspace_busy: Run is stopping");
        }
    }
}
