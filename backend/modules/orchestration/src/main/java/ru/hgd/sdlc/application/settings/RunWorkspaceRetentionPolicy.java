package ru.hgd.sdlc.application.settings;

/** Runtime cleanup limits resolved by configuration policy. */
public interface RunWorkspaceRetentionPolicy {
    int getDiskMinFreeGb();

    int getWorkspaceRetentionDaysTerminal();

    int getWorkspaceRetentionDaysActive();
}
