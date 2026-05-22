package ru.hgd.sdlc.application.catalog.workflow.port.in;

import ru.hgd.sdlc.application.catalog.workflow.command.DeleteFlowDraftCommand;
import ru.hgd.sdlc.application.catalog.workflow.command.RequestFlowDeprecationCommand;
import ru.hgd.sdlc.application.catalog.workflow.command.SaveFlowCommand;
import ru.hgd.sdlc.domain.catalog.workflow.FlowVersion;

public interface FlowCommandUseCase {
    void deleteDraft(DeleteFlowDraftCommand command);

    FlowVersion requestDeprecation(RequestFlowDeprecationCommand command);

    FlowVersion save(SaveFlowCommand command);
}
