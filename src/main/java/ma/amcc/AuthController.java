package ma.amcc;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
class AuthController {
    record Login(@NotBlank String email, @NotBlank @Size(max = 72) String password, String code) {}
    record Forgot(@NotBlank String email) {}
    record SetPassword(@NotBlank String token, @NotNull String password) {}

    private final AuthService auth;

    AuthController(AuthService auth) {
        this.auth = auth;
    }

    @GetMapping("/me")
    Map<String, Object> me(@AuthenticationPrincipal User user) {
        var out = new HashMap<String, Object>();
        out.put("user", user);
        return out;
    }

    @PostMapping("/login")
    AuthService.LoginResult login(@Valid @RequestBody Login body, HttpServletRequest req) {
        var result = auth.login(body.email(), body.password(), body.code());
        if (result.user() != null) {
            req.getSession(true);
            req.changeSessionId();
            req.getSession().setAttribute(SecurityConfig.UID, result.user().id());
            req.getSession().setAttribute(SecurityConfig.VERSION, result.sessionVersion());
        }
        return result;
    }

    @PostMapping("/logout")
    void logout(HttpServletRequest req) {
        var session = req.getSession(false);
        if (session != null) session.invalidate();
    }

    @PostMapping("/forgot")
    void forgot(@Valid @RequestBody Forgot body) {
        auth.forgot(body.email());
    }

    @PostMapping("/password")
    void setPassword(@Valid @RequestBody SetPassword body) {
        auth.setPassword(body.token(), body.password());
    }
}
