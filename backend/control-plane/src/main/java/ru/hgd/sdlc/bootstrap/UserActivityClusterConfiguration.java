package ru.hgd.sdlc.bootstrap;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import ru.hgd.sdlc.adapters.persistence.events.PostgresTransactionalNotifications;
import ru.hgd.sdlc.application.useractivity.model.UserActivitySettingsChangedEvent;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivitySettingsChangeNotifier;
import ru.hgd.sdlc.application.useractivity.service.UserActivitySettingsCache;
import ru.hgd.sdlc.eventstream.PostgresNotificationReceiver;

import java.util.Map;

/**
 * Настройки журнала действий между экземплярами Control Plane на PostgreSQL: изменение уходит другим
 * экземплярам уведомлением той же транзакцией, что и запись, а каждый экземпляр перечитывает настройки
 * по уведомлению и вслед за каждой подпиской. Импортируется только сборкой API. В Standalone (режим
 * LOCAL) экземпляр один — своего события после коммита достаточно, уведомитель не посылает ничего.
 */
@Configuration(proxyBeanMethods = false)
public class UserActivityClusterConfiguration {

    @Bean
    UserActivitySettingsChangeNotifier userActivitySettingsChangeNotifier(JdbcTemplate jdbc, Environment environment,
                                                                           ObjectMapper mapper) {
        if (!EventPublicationTopology.splitPostgres(jdbc, environment)) {
            return () -> { };
        }
        var postgres = new PostgresTransactionalNotifications(jdbc, mapper);
        return () -> postgres.publish(UserActivitySettingsChangedEvent.CHANNEL, Map.of("schemaVersion", 1));
    }

    /** Регистрируется при сборке контекста, до старта приёмника: и первая подписка будит обновление. */
    @Bean
    Subscription userActivitySettingsSubscription(PostgresNotificationReceiver receiver,
                                                  UserActivitySettingsCache settings) {
        return new Subscription(receiver, settings);
    }

    /** Подписка приёмника на канал настроек журнала: уведомление и каждая подписка будят фоновое обновление. */
    static final class Subscription {
        private Subscription(PostgresNotificationReceiver receiver, UserActivitySettingsCache settings) {
            receiver.addChannel(UserActivitySettingsChangedEvent.CHANNEL, new PostgresNotificationReceiver.ChannelListener() {
                @Override
                public void onNotification(String payload) {
                    settings.requestRefresh();
                }

                @Override
                public void onSubscribed() {
                    // подписка встала — снимок читается после неё: изменение между прежним снимком и подпиской не теряется
                    settings.requestRefresh();
                }
            });
        }
    }
}
