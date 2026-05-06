package ru.hgd.sdlc.bootstrap;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "ru.hgd.sdlc")
@EnableScheduling
@EntityScan(basePackages = "ru.hgd.sdlc.domain")
@EnableJpaRepositories(basePackages = "ru.hgd.sdlc.adapters.persistence")
public class HgdSdlcApplication {
    public static void main(String[] args) {
        SpringApplication.run(HgdSdlcApplication.class, args);
    }
}
