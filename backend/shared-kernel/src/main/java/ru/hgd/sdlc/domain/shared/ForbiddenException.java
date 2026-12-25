package ru.hgd.sdlc.domain.shared;

public class ForbiddenException extends RuntimeException {
    private final String requiredRole;

    public ForbiddenException(String message) {
        this(message, null);
    }

    /** {@code requiredRole} — роль, которой не хватило; null, если проверка не по роли. */
    public ForbiddenException(String message, String requiredRole) {
        super(message);
        this.requiredRole = requiredRole;
    }

    public String getRequiredRole() {
        return requiredRole;
    }
}
