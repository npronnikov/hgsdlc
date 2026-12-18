package ru.hgd.sdlc.bootstrap.scheduling;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.config.TaskManagementConfigUtils;
import org.springframework.scheduling.config.TaskSchedulerRouter;
import org.springframework.scheduling.support.CronTrigger;
import ru.hgd.sdlc.bootstrap.scheduling.SystemJobs.Job;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule;
import ru.hgd.sdlc.domain.serverstate.SystemJobSchedule.Timing;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

public final class JobRegistry implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(JobRegistry.class);
    private final ConfigurableApplicationContext context;
    private final TaskSchedulerRouter scheduler = new TaskSchedulerRouter();
    private final Map<String, Supplier<Runnable>> springJobs = new LinkedHashMap<>();
    private final Map<String, Registration> registrations = new LinkedHashMap<>();
    private final List<ScheduledFuture<?>> scheduled = new ArrayList<>();
    private final List<Runnable> dynamicStops = new ArrayList<>();
    private boolean started;
    private boolean ready;
    private boolean closed;

    public JobRegistry(ConfigurableApplicationContext context) {
        this.context = context;
        scheduler.setBeanName("jobRegistry");
        scheduler.setBeanFactory(context.getBeanFactory());
    }

    public <T> void cron(SystemJobs.Cron definition, Class<T> target, Function<T, Runnable> handler) {
        var job = definition.job();
        defer(job, target, handler, invocation -> {
            // выражение может задаваться настройкой (audit.user-activity.cleanup-cron), а не только константой
            var trigger = new CronTrigger(context.getEnvironment().resolveRequiredPlaceholders(definition.expression()));
            var zone = new AtomicReference<ZoneId>();
            return () -> activate(job, () -> Timing.cron(trigger.getExpression(), zone.get()),
                    scheduler.schedule(invocation, triggerContext -> {
                        zone.set(triggerContext.getClock().getZone());
                        return trigger.nextExecution(triggerContext);
                    }));
        });
    }

    public <T> void fixedDelay(SystemJobs.FixedDelay definition, Class<T> target, Function<T, Runnable> handler) {
        defer(definition.job(), target, handler, invocation -> prepareFixedDelay(definition, invocation));
    }

    public synchronized void fixedDelay(SystemJobs.FixedDelay definition, Runnable handler) {
        addSpringJob(definition.job(), () -> prepareFixedDelay(definition, monitorSpringJob(definition.job(), handler)));
    }

    public synchronized void fixedDelay(SystemJobs.FixedDelay definition, Step<?>... steps) {
        var job = definition.job();
        addSpringJob(job, () -> {
            var invocations = new ArrayList<Runnable>();
            for (var step : steps) {
                var invocation = step.resolve(context);
                if (invocation != null) {
                    invocations.add(() -> {
                        try {
                            invocation.run();
                        } catch (RuntimeException failure) {
                            log.warn("system_job_step_failed name={} target={}", job.name(),
                                    step.target().getSimpleName(), failure);
                        }
                    });
                }
            }
            return invocations.isEmpty() ? () -> {} : prepareFixedDelay(definition,
                    monitorSpringJob(job, () -> invocations.forEach(Runnable::run)));
        });
    }

    public record Step<T>(Class<T> target, Function<T, Runnable> handler) {
        private Runnable resolve(ConfigurableApplicationContext context) {
            var bean = context.getBeanProvider(target).getIfAvailable();
            return bean == null ? null : handler.apply(bean);
        }
    }

    private synchronized <T> void defer(Job job, Class<T> target, Function<T, Runnable> handler,
            Function<Runnable, Runnable> prepare) {
        addSpringJob(job, () -> {
            var bean = context.getBeanProvider(target).getIfAvailable();
            return bean == null ? () -> {} : prepare.apply(monitorSpringJob(job, handler.apply(bean)));
        });
    }

    private void addSpringJob(Job job, Supplier<Runnable> register) {
        requireAvailable(job);
        if (started) {
            throw new IllegalStateException("System jobs must be declared before context refresh");
        }
        springJobs.put(job.name(), register);
    }

    private Runnable prepareFixedDelay(SystemJobs.FixedDelay definition, Runnable invocation) {
        var environment = context.getEnvironment();
        var interval = definition.resolveInterval(environment);
        var initialDelay = definition.resolveInitialDelay(environment);
        return () -> activate(definition.job(), () -> Timing.fixedDelay(interval, initialDelay),
                scheduler.scheduleWithFixedDelay(invocation, scheduler.getClock().instant().plus(initialDelay), interval));
    }

    public void fixedDelay(ScheduledTaskRegistrar registrar, Job job, Duration delay, Runnable handler) {
        track(job, () -> Timing.fixedDelay(delay, null));
        registrar.addFixedDelayTask(monitor(job, handler), delay);
    }

    public void completionDelay(ScheduledTaskRegistrar registrar, Job job, Supplier<Duration> interval, Runnable handler) {
        var effective = new AtomicReference<Duration>();
        track(job, () -> Timing.fixedDelay(effective.get(), null));
        registrar.addTriggerTask(monitor(job, handler), trigger -> {
            var completed = trigger.lastCompletion();
            if (completed == null) {
                return trigger.getClock().instant();
            }
            var delay = interval.get();
            if (!delay.equals(effective.getAndSet(delay))) {
                log.info("system_job_schedule_changed name={} role={} executor={} source={} schedule={}",
                        job.name(), role(), job.executor(), job.scheduleSource(), delay);
            }
            return completed.plus(delay);
        });
    }

    public synchronized void track(Job job, Supplier<Timing> timing) {
        requireAvailable(job);
        var registration = new Registration(job, timing);
        registrations.put(job.name(), registration);
        log.info("system_job_registered name={} role={} executor={} source={} schedule={}", job.name(), role(),
                job.executor(), job.scheduleSource(), registration.effectiveSchedule().get());
    }

    public synchronized void track(Job job, Supplier<Timing> timing, Runnable stopOnClose) {
        track(job, timing);
        dynamicStops.add(stopOnClose);
    }

    private void activate(Job job, Supplier<Timing> timing, ScheduledFuture<?> future) {
        if (future == null) {
            throw new IllegalStateException("No next execution for system job " + job.name());
        }
        scheduled.add(future);
        var registration = new Registration(job, timing);
        registrations.put(job.name(), registration);
        log.info("system_job_registered name={} role={} executor={} schedule={}",
                job.name(), role(), job.executor(), registration.effectiveSchedule().get());
    }

    public synchronized List<Registration> registrations() {
        return List.copyOf(registrations.values());
    }

    public List<SystemJobSchedule> schedules() {
        return registrations().stream()
                .map(registration -> new SystemJobSchedule(registration.job().name(), registration.timing().get()))
                .toList();
    }

    private void requireAvailable(Job job) {
        if (closed) {
            throw new IllegalStateException("System job registry is closed");
        }
        if (springJobs.containsKey(job.name()) || registrations.containsKey(job.name())) {
            throw new IllegalStateException("Duplicate system job " + job.name());
        }
    }

    private String role() {
        return context.getEnvironment().getProperty("hgsdlc.application.role", "standalone");
    }

    public static Runnable monitor(Job job, Runnable handler) {
        return () -> {
            long startedAt = System.nanoTime();
            try {
                handler.run();
                log.trace("system_job_completed name={} duration_ms={}", job.name(), elapsedMillis(startedAt));
            } catch (RuntimeException failure) {
                log.warn("system_job_failed name={} duration_ms={}", job.name(), elapsedMillis(startedAt), failure);
            }
        };
    }

    private Runnable monitorSpringJob(Job job, Runnable handler) {
        var monitored = monitor(job, handler);
        return () -> {
            synchronized (this) {
                if (!ready || closed) {
                    return;
                }
            }
            monitored.run();
        };
    }

    private static long elapsedMillis(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }

    @EventListener
    public synchronized void start(ContextRefreshedEvent event) {
        if (event.getApplicationContext() != context || closed || started) {
            return;
        }
        started = true;
        // The separate API entry point enables scheduling. The API role of the standalone entry point does not.
        if (context.getBeanFactory().containsLocalBean(TaskManagementConfigUtils.SCHEDULED_ANNOTATION_PROCESSOR_BEAN_NAME)) {
            try {
                springJobs.values().stream().map(Supplier::get).toList().forEach(Runnable::run);
                ready = true;
            } catch (RuntimeException failure) {
                close();
                throw failure;
            }
        }
    }

    @EventListener
    public void stop(ContextClosedEvent event) {
        if (event.getApplicationContext() == context) {
            close();
        }
    }

    @Override
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        scheduled.forEach(future -> future.cancel(false));
        scheduled.clear();
        dynamicStops.forEach(Runnable::run);
        dynamicStops.clear();
        registrations.clear();
        scheduler.destroy();
    }

    public record Registration(Job job, Supplier<Timing> timing) {
        public Supplier<String> effectiveSchedule() {
            return () -> {
                var schedule = timing.get();
                return schedule == null ? null : schedule.description();
            };
        }
    }
}
