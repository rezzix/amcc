package ma.amcc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/push")
class PushController {
    record Device(@NotBlank @Size(max = 2000) String endpoint, @NotBlank @Size(max = 200) String p256dh, @NotBlank @Size(max = 100) String auth) {}
    record Endpoint(@NotBlank @Size(max = 2000) String endpoint) {}

    private final PushService push;

    PushController(PushService push) {
        this.push = push;
    }

    @GetMapping("/key")
    Map<String, String> key() {
        return Map.of("key", push.key().publicKey());
    }

    @PostMapping("/subscribe")
    void subscribe(@AuthenticationPrincipal User user, @Valid @RequestBody Device d) {
        push.subscribe(user, d.endpoint(), d.p256dh(), d.auth());
    }

    @PostMapping("/unsubscribe")
    void unsubscribe(@AuthenticationPrincipal User user, @Valid @RequestBody Endpoint e) {
        push.unsubscribe(user, e.endpoint());
    }

    @PostMapping("/test")
    Map<String, Boolean> test(@AuthenticationPrincipal User user) {
        return Map.of("sent", push.send(user.id(), "AMCC", "Les notifications fonctionnent sur cet appareil.", "/dossiers", user.id()));
    }
}
