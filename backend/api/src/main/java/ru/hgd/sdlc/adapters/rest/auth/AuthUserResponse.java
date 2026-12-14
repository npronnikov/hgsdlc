package ru.hgd.sdlc.adapters.rest.auth;

import java.util.Map;
import java.util.List;
import java.util.UUID;

public class AuthUserResponse {
    private UUID id;
    private String username;
    private String role;
    private String globalRole;
    private String teamRole;
    private UUID teamId;
    private String teamName;
    private List<String> roles;
    private Map<String, Boolean> permissions;

    public Map<String, Boolean> getPermissions() { return permissions; }

    public void setPermissions(Map<String, Boolean> permissions) { this.permissions = permissions; }

    public AuthUserResponse() {
    }

    public AuthUserResponse(UUID id, String username, String role) {
        this.id = id;
        this.username = username;
        this.role = role;
        this.roles = List.of();
    }

    public AuthUserResponse(UUID id, String username, String role, List<String> roles) {
        this.id = id;
        this.username = username;
        this.role = role;
        this.roles = roles;
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getRole() {
        return role;
    }

    public void setRole(String role) {
        this.role = role;
    }

    public String getGlobalRole() {
        return globalRole;
    }

    public void setGlobalRole(String globalRole) {
        this.globalRole = globalRole;
    }

    public String getTeamRole() {
        return teamRole;
    }

    public void setTeamRole(String teamRole) {
        this.teamRole = teamRole;
    }

    public UUID getTeamId() {
        return teamId;
    }

    public void setTeamId(UUID teamId) {
        this.teamId = teamId;
    }

    public String getTeamName() {
        return teamName;
    }

    public void setTeamName(String teamName) {
        this.teamName = teamName;
    }

    public List<String> getRoles() {
        return roles;
    }

    public void setRoles(List<String> roles) {
        this.roles = roles;
    }
}
