package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonInclude;

/** Display metadata only; values still come from the run environment. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FlowEnvFieldModel(String key, String title, String description) {}
