package ru.hgd.sdlc.application.execution.result;

/** Результат записи файла в workspace: новый hash содержимого. */
public record SaveRunFileResult(
        String contentHash
) {}
