package dev.ahmershah.chunkkeel.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;

@Controller
public class PageController {
    private final Map<String, String> pages;

    public PageController() throws IOException {
        pages = Map.of("home", read("home"), "docs", read("docs"), "login", read("login"), "console", read("console"));
    }

    @GetMapping(value = "/", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    String home(HttpServletRequest request) { return render("home", request); }

    @GetMapping(value = "/docs", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    String docs(HttpServletRequest request) { return render("docs", request); }

    @GetMapping(value = "/login", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    String login(HttpServletRequest request, CsrfToken csrf) {
        String notice = request.getParameter("error") != null ? "Sign-in failed. Check your credentials."
                : request.getParameter("logout") != null ? "You have been signed out." : "";
        return render("login", request).replace("{{csrf}}", csrf.getToken()).replace("{{notice}}", notice);
    }

    @GetMapping(value = "/console", produces = MediaType.TEXT_HTML_VALUE)
    @ResponseBody
    String console(HttpServletRequest request, CsrfToken csrf, Authentication authentication) {
        return render("console", request).replace("{{csrf}}", csrf.getToken())
                .replace("{{username}}", authentication.getName())
                .replace("{{role}}", request.isUserInRole("OPERATOR") ? "Operator" : "Storage client");
    }

    @GetMapping(value = "/health", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    Map<String, String> health() { return Map.of("status", "UP"); }

    private String render(String page, HttpServletRequest request) {
        return pages.get(page).replace("{{nonce}}", String.valueOf(request.getAttribute("cspNonce")));
    }

    private static String read(String page) throws IOException {
        try (var stream = new ClassPathResource("pages/" + page + ".html").getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
