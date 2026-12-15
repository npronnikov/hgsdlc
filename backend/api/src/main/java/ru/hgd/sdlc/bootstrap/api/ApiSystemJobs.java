package ru.hgd.sdlc.bootstrap.api;

import ru.hgd.sdlc.application.auth.ApiKeyCleanupJob;
import ru.hgd.sdlc.bootstrap.scheduling.JobRegistry;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs;

public class ApiSystemJobs {
    public ApiSystemJobs(JobRegistry jobs) {
        jobs.cron(SystemJobs.API_KEY_CLEANUP, ApiKeyCleanupJob.class, job -> job::cleanupExpiredRevokedKeys);
    }
}
