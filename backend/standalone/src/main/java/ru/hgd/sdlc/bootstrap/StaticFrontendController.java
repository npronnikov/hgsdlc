package ru.hgd.sdlc.bootstrap;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Раздача интерфейса — не действие пользователя: журнал ведёт только контроллеры пакета REST, а этот вне его. */
@Controller
public class StaticFrontendController {
    @GetMapping("/")
    public String index() {
        return "forward:/index.html";
    }
}
