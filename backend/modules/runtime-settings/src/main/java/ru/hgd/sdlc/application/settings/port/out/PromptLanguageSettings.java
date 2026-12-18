package ru.hgd.sdlc.application.settings.port.out;

import ru.hgd.sdlc.application.assistant.port.out.AssistantPromptLanguage;

@FunctionalInterface
public interface PromptLanguageSettings extends AssistantPromptLanguage, RunPromptLanguage {
    String getPromptLanguage();
}
