package ru.hgd.sdlc.domain.auth;

public enum Role {
    ADMIN,
    FLOW_CONFIGURATOR,
    PRODUCT_OWNER,
    DEV,
    QA,
    SA,
    TEAM_MEMBER,
    @Deprecated
    TECH_APPROVER
}
