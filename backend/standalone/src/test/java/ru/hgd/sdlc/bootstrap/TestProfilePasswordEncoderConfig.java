package ru.hgd.sdlc.bootstrap;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Тестовый профиль: BCrypt strength 4 вместо прод-10. Каждый логин/создание
 * пользователя — это BCrypt-сверка (~54ms на strength 10); интеграционные
 * сьюты логинятся в каждом тесте, и на полном прогоне набегали десятки секунд
 * чистого хэширования. Strength 4 (~3ms) не меняет контракт: формат хэша тот
 * же, никто из тестов не ассертит сложность.
 *
 * Обычная @Configuration (не @TestConfiguration): последний сознательно
 * исключён из компонентного сканирования, а этот бин должен подхватываться
 * всеми @SpringBootTest с профилем "test" без явного @Import.
 */
@Configuration
@org.springframework.context.annotation.Profile("test")
public class TestProfilePasswordEncoderConfig {

    @Bean
    @Primary
    public PasswordEncoder testPasswordEncoder() {
        return new BCryptPasswordEncoder(4);
    }
}
