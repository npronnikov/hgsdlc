package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Тестовый профиль: BCrypt strength 4 вместо прод-10. Каждый логин/создание
 * пользователя — это BCrypt-сверка (~54ms на strength 10); интеграционные
 * сьюты логинятся в каждом тесте, и на полном прогоне набегали десятки секунд
 * чистого хэширования. Strength 4 (~3ms) не меняет контракт: формат хэша тот
 * же, никто из тестов не ассертит сложность.
 *
 * Подключается явно через initializer из тестового application-test.yml.
 */
@TestConfiguration(proxyBeanMethods = false)
@Profile("test")
public class TestProfilePasswordEncoderConfig {

    @Bean
    @Primary
    public PasswordEncoder testPasswordEncoder() {
        return new BCryptPasswordEncoder(4);
    }

    public static final class Initializer implements ApplicationContextInitializer<GenericApplicationContext> {
        @Override
        public void initialize(GenericApplicationContext context) {
            new AnnotatedBeanDefinitionReader(context).register(TestProfilePasswordEncoderConfig.class);
        }
    }
}
