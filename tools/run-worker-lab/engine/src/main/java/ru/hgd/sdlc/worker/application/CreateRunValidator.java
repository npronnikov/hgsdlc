package ru.hgd.sdlc.worker.application;

import org.springframework.stereotype.Component;
import ru.hgd.sdlc.worker.application.command.CreateRunCommand;
import ru.hgd.sdlc.worker.domain.LabException;
import ru.hgd.sdlc.worker.domain.TextValidator;

@Component
public final class CreateRunValidator {
    private final TextValidator textValidator;

    public CreateRunValidator(TextValidator textValidator) {
        this.textValidator = textValidator;
    }

    /** Invalid parameters throw LabException 400 before any Run writes and reach LabErrorHandlerAdapter.lab. */
    public void validate(CreateRunCommand command) {
        if (command.projectId() == null || command.sessionMode() == null) {
            throw new LabException(400, "Project and session mode required");
        }
        textValidator.requireNonBlankUtf8(command.feature());
    }
}
