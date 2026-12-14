package ru.hgd.sdlc.bootstrap;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class StaticFrontendController {
    @GetMapping("/")
    public String index() {
        return "forward:/index.html";
    }
}
