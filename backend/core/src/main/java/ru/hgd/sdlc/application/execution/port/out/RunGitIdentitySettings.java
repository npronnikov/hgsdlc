package ru.hgd.sdlc.application.execution.port.out;

public interface RunGitIdentitySettings {
    String USERNAME_KEY = "git.local_identity.name";
    String EMAIL_KEY = "git.local_identity.email";

    Identity runtimeGitIdentity();

    record Identity(String username, String email) {
    }
}
