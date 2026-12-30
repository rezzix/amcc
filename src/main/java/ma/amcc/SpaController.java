package ma.amcc;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Page addresses are handled by the Vue router, so they all return the same HTML file. */
@Controller
class SpaController {
    @GetMapping({"/connexion", "/mot-de-passe", "/oubli", "/dossiers/**", "/admin", "/notifications", "/registres/**"})
    String page() {
        return "forward:/index.html";
    }
}
