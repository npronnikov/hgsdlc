package ru.hgd.sdlc.application.catalog.workflow.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonAlias;

/** Declares a launch input and its label and placeholder; values belong to the run. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FlowEnvFieldModel(String key, String title, @JsonAlias("description") String hint) {}
