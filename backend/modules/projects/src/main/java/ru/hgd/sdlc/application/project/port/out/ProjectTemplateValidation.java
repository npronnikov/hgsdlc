package ru.hgd.sdlc.application.project.port.out;

/** Technical publication template syntax validation, using the same execution renderer. */
public interface ProjectTemplateValidation {
    void validateProjectTemplateSyntax(String fieldName, String template);
}
