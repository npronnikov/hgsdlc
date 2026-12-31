package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Ускоряет вход в интеграционных тестах. Автоконфигурация доступна только в тестовом classpath.
 */
@AutoConfiguration
@Profile("test")
public class TestProfilePasswordEncoderConfig {

    @Bean
    @Primary
    public PasswordEncoder testPasswordEncoder() {
        return new BCryptPasswordEncoder(4);
    }

}
