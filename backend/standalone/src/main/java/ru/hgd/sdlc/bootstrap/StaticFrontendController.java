package ru.hgd.sdlc.bootstrap;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import ru.hgd.sdlc.adapters.http.useractivity.ActivityJournal;

/** Раздача интерфейса — не действие пользователя: журнал не записывает эти вызовы (явное решение, его проверяет тест покрытия). */
@Controller
@ActivityJournal(disabled = true)
public class StaticFrontendController {
    @GetMapping("/")
    public String index() {
        return "forward:/index.html";
    }
}
