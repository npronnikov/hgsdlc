package ru.hgd.sdlc.application.scheduling;

/** Current global Run retention purge cron, read from the shared settings store. */
@FunctionalInterface
public interface RunRetentionCronPolicy {
    String cron();
}
