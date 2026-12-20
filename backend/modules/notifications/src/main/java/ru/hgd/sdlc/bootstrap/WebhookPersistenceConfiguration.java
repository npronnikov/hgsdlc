package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import ru.hgd.sdlc.adapters.persistence.webhook.NotificationOutbox;
import ru.hgd.sdlc.application.webhook.port.out.NotificationOutboxPort;
import ru.hgd.sdlc.adapters.persistence.webhook.OutboundHookJpaRepository;
import ru.hgd.sdlc.adapters.persistence.webhook.OutboundHookRecordJpaRepository;
import ru.hgd.sdlc.adapters.persistence.webhook.RunOutboundHookJpaRepository;
import ru.hgd.sdlc.adapters.persistence.webhook.WebhookRepositoryImpl;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.application.webhook.port.in.RunWebhookSelection;

@Configuration(proxyBeanMethods = false)
public class WebhookPersistenceConfiguration {
    @Bean
    NotificationOutboxPort notificationOutbox(JdbcTemplate jdbc, WebhookRepository hooks, PlatformTransactionManager transactions) {
        return new NotificationOutbox(jdbc, hooks, transactions);
    }

    @Bean
    RunWebhookSelection runWebhookSelection(WebhookRepository hooks) {
        return runId -> hooks.findRunOutboundHooks(runId).stream().map(hook -> hook.getHookId()).toList();
    }

    @Bean
    public WebhookRepository webhookRepository(
            OutboundHookJpaRepository outboundHooks,
            RunOutboundHookJpaRepository runOutboundHooks,
            OutboundHookRecordJpaRepository outboundRecords,
            ApplicationEventPublisher events
    ) {
        return new WebhookRepositoryImpl(outboundHooks, runOutboundHooks, outboundRecords, events);
    }
}
