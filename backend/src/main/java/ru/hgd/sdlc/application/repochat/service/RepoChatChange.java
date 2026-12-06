package ru.hgd.sdlc.application.repochat.service;

/**
 * Изменённый файл рабочей копии относительно базового коммита.
 *
 * @param status буква git name-status: A, M, D, R, C, T
 * @param additions строк добавлено; {@code null} для бинарных файлов
 * @param deletions строк удалено; {@code null} для бинарных файлов
 */
public record RepoChatChange(String path, String oldPath, String status, Integer additions, Integer deletions) {
}
