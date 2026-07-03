package ru.hgd.sdlc.application.execution.result;

/** Результат записи файла в workspace: новый hash содержимого и обновлённый git-статус файла. */
public record SaveRunFileResult(
        String contentHash,
        GitChangeEntry change
) {}
