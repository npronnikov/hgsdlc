package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import ru.hgd.sdlc.application.scheduling.SchedulerJobName;
import ru.hgd.sdlc.application.scheduling.SchedulerTimingDefaults;
import ru.hgd.sdlc.scheduler.SchedulerRuntimeConfiguration.SchedulerJobSelection;

import java.time.Duration;
import java.util.EnumMap;
import java.util.EnumSet;

@TestConfiguration(proxyBeanMethods = false)
public class TestSchedulerJobSelectionConfiguration {
    @Bean
    @Primary
    SchedulerJobSelection testSchedulerJobSelection(Environment environment) {
        var jobs = EnumSet.allOf(SchedulerJobName.class);
        String configured = environment.getProperty("test.scheduler.jobs");
        if (configured != null) {
            jobs.clear();
            for (String id : configured.split(",")) {
                if (!id.isBlank()) jobs.add(SchedulerJobName.of(id.trim()));
            }
        }
        var initialDelays = new EnumMap<SchedulerJobName, Duration>(SchedulerJobName.class);
        String calendar = environment.getProperty("test.scheduler.calendar-initial-delay");
        if (calendar != null) {
            initialDelays.put(SchedulerJobName.RUN_SCHEDULE_DISPATCH, SchedulerTimingDefaults.parseDuration(calendar));
        }
        String benchmarkDispatch = environment.getProperty("test.scheduler.benchmark-dispatch-initial-delay");
        if (benchmarkDispatch != null) {
            initialDelays.put(SchedulerJobName.BENCHMARK_DISPATCH, SchedulerTimingDefaults.parseDuration(benchmarkDispatch));
        }
        return new SchedulerJobSelection(jobs, initialDelays);
    }
}
