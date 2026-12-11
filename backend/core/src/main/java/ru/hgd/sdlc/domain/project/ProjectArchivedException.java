package ru.hgd.sdlc.domain.project;

import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.UUID;

public class ProjectArchivedException extends ValidationException {
    public static final String CODE = "PROJECT_ARCHIVED";

    public ProjectArchivedException(UUID projectId) {
        super("Project is archived and cannot be launched: " + projectId);
    }
}
