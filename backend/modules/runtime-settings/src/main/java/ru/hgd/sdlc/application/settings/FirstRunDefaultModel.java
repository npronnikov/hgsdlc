package ru.hgd.sdlc.application.settings;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.in.CodingAgentCheckQueries;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

@Service
public class FirstRunDefaultModel {
    private final SystemSettingStore settings;
    private final ObjectProvider<CodingAgentCheckQueries> checks;

    public FirstRunDefaultModel(SystemSettingStore settings, ObjectProvider<CodingAgentCheckQueries> checks) {
        this.settings = settings;
        this.checks = checks;
    }

    @Transactional
    public void save(UUID checkId, String model, String actor) {
        if (checkId == null || model == null || model.isBlank()) {
            throw new ValidationException("A successful agent check and a default model are required");
        }
        var revision = settings.lockExecutionRevision();
        var check = checks.getIfAvailable();
        if (check == null || !check.isSuccessful(checkId)) {
            throw new ConflictException("The saved agent configuration needs a successful check");
        }
        settings.updateDefaultCodingModel(model, actor);
        settings.advanceExecutionRevision(revision, actor);
    }
}
