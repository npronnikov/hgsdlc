package ru.hgd.sdlc.domain.auth;

public enum Role {
    ADMIN,
    FLOW_CONFIGURATOR,
    PRODUCT_OWNER,
    TEAM_MEMBER,
    @Deprecated
    TECH_APPROVER
}
