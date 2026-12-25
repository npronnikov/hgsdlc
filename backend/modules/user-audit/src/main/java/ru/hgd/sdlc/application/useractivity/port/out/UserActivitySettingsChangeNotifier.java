package ru.hgd.sdlc.application.useractivity.port.out;

/**
 * Сообщает другим экземплярам, что настройки журнала изменились. Реализация кластера публикует уведомление
 * в той же транзакции, что и запись: оно уйдёт только при коммите и не уйдёт при откате. Без реализации
 * (Standalone — экземпляр один) события этого экземпляра после коммита достаточно.
 */
@FunctionalInterface
public interface UserActivitySettingsChangeNotifier {

    void settingsChanged();
}
