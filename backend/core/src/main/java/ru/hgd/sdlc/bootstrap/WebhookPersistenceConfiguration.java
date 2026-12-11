package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import ru.hgd.sdlc.adapters.persistence.webhook.OutboundHookJpaRepository;
import ru.hgd.sdlc.adapters.persistence.webhook.OutboundHookRecordJpaRepository;
import ru.hgd.sdlc.adapters.persistence.webhook.RunOutboundHookJpaRepository;
import ru.hgd.sdlc.adapters.persistence.webhook.WebhookRepositoryImpl;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;

@Configuration(proxyBeanMethods = false)
public class WebhookPersistenceConfiguration {
    @Bean
    public WebhookRepository webhookRepository(
            OutboundHookJpaRepository outboundHooks,
            RunOutboundHookJpaRepository runOutboundHooks,
            OutboundHookRecordJpaRepository outboundRecords
    ) {
        return new WebhookRepositoryImpl(outboundHooks, runOutboundHooks, outboundRecords);
    }
}
