package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.adapters.http.useractivity.AccessDeniedRecorder;
import ru.hgd.sdlc.adapters.http.useractivity.ServletRequestContextAdapter;

/** Контекст запроса журнала действий и запись отказов в доступе: нужны цепочке безопасности в каждой роли. */
@Configuration(proxyBeanMethods = false)
@Import({ServletRequestContextAdapter.class, AccessDeniedRecorder.class})
public class UserActivityHttpConfiguration {
}
