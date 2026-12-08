package ru.hgd.sdlc.adapters.plugin.shared;

/** Evidence for the OS process group. Java writers have a separate completion barrier. */
public record ExitEvidence(boolean groupExited, String diagnostic) {}
