package ru.hgd.sdlc.adapters.internal.worker;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Conditional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ru.hgd.sdlc.application.execution.port.out.WorkerModelCatalogRefresh;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.execution.support.CodingAgents;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.RuntimeModelSelection;

@RestController
@ConditionalOnProperty(name = "hgsdlc.application.role", havingValue = "worker")
@Conditional(WorkerExecutionMode.V2Schema.class)
public class WorkerModelCatalogController {
    private final WorkerModelCatalogRefresh refresh;
    private final WorkerRegistrationSession session;
    private final RuntimeModelSelection selections;

    public WorkerModelCatalogController(WorkerModelCatalogRefresh refresh, WorkerRegistrationSession session,
            RuntimeModelSelection selections) {
        this.refresh = refresh;
        this.session = session;
        this.selections = selections;
    }

    @PostMapping(WorkerModelCatalogRequest.PATH)
    ResponseEntity<Void> refresh(@RequestBody WorkerModelCatalogRequest request) {
        if (!CodingAgents.isSupported(request.codingAgent()) || request.checkId() == null) {
            return ResponseEntity.badRequest().build();
        }
        var target = session.identity();
        var selection = selections.forAgent(request.codingAgent());
        if (!target.workerId().equals(request.workerId()) || !target.incarnationId().equals(request.incarnationId())
                || selection.settingsRevision() != request.settingsRevision() || !refresh.refresh(selection, request.checkId())) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        return ResponseEntity.noContent().build();
    }
}
