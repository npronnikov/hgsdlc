package ru.hgd.sdlc.domain.auth;

public enum Role {
    ADMIN,
    FLOW_CONFIGURATOR,
    // Парная запись для GlobalRole.AUDITOR: RoleAssignments сопоставляет роли по имени
    AUDITOR,
    PRODUCT_OWNER,
    DEV,
    QA,
    SA,
    TEAM_MEMBER,
    @Deprecated
    TECH_APPROVER
}
