package cn.icla.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * SPA history fallback for the packaged frontend. API and static asset paths are not matched.
 */
@Controller
public class SpaController {
    @GetMapping({"/", "/login", "/register", "/403", "/404", "/account/password",
            "/courses", "/courses/**", "/teacher/**", "/admin/**"})
    public String index() {
        return "forward:/index.html";
    }
}
