package ru.hgd.sdlc.application.execution;

import ru.hgd.sdlc.application.execution.audit.ExecutionAuditUseCase;
import ru.hgd.sdlc.application.execution.find.ExecutionFindUseCase;
import ru.hgd.sdlc.application.execution.list.ExecutionListUseCase;

public interface ExecutionQueryUseCase extends ExecutionFindUseCase, ExecutionListUseCase, ExecutionAuditUseCase {
}
