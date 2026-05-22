package ru.hgd.sdlc.application.catalog.subagent.port.in;

import ru.hgd.sdlc.application.catalog.subagent.command.*;
import ru.hgd.sdlc.application.catalog.subagent.result.SubagentResult;

public interface SubagentCommandUseCase {
    SubagentResult approvePublication(ApproveSubagentPublicationCommand command);

    SubagentResult rejectPublication(RejectSubagentPublicationCommand command);

    void deleteDraft(DeleteSubagentDraftCommand command);

    SubagentResult requestDeprecation(RequestSubagentDeprecationCommand command);

    SubagentResult save(SaveSubagentCommand command);
}
