package ru.hgd.sdlc.lab.control;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@SpringBootApplication
public class LabControlMain {
    public static void main(String[] args) {
        SpringApplication.run(LabControlMain.class, args);
    }

    @Bean
    ApplicationRunner startWorkers(LabSupervisorAdapter supervisor) {
        return args -> supervisor.start();
    }

    @Controller
    static class TracePage {
        @GetMapping("/trace.html")
        String trace(@RequestParam(name = "run", required = false) java.util.UUID run) {
            return "redirect:/" + (run == null ? "" : "?run=" + run) + "#journal";
        }
    }
}
