package ru.hgd.sdlc.adapters.http.useractivity;


import java.util.Optional;
import java.util.UUID;

/**
 * Сущность, к которой относится отказ в доступе или изменение: заголовок и проект. Чтение идёт через порты
 * репозиториев владельцев, поэтому реализация живёт там, где собраны все владельцы (control-plane).
 */
public interface ActivityEntityResolver {

    public record Reference(String title, UUID projectId) {
    }

    Optional<Reference> resolve(String entityType, String entityId);

    Optional<Reference> resolve(String entityType, String entityId, UUID projectId);
}
