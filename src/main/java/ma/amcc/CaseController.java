package ma.amcc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** Rules live in the services; this class adds notifications once the change is saved. */
@RestController
@RequestMapping("/api")
class CaseController {
    record Text(@NotBlank @Size(max = 5000) String text) {}
    record Answer(@NotNull @Size(max = 20000) String text, boolean publish) {}

    private final CaseService cases;
    private final AttachmentService files;
    private final AiService ai;
    private final MailService mail;
    private final JdbcClient db;

    CaseController(CaseService cases, AttachmentService files, AiService ai, MailService mail, JdbcClient db) {
        this.cases = cases;
        this.files = files;
        this.ai = ai;
        this.mail = mail;
        this.db = db;
    }

    @GetMapping("/form")
    Map<String, Object> form(@AuthenticationPrincipal User user) {
        String full = user.admin() ? null : cases.quota(user).problem();
        return Map.of("full", full == null ? "" : full, "sections", CaseForm.SECTIONS, "code", cases.newCode(),
                "responseTime", db.sql("select response_time from settings").query(String.class).single());
    }

    @GetMapping("/cases")
    List<CaseService.Item> list(@AuthenticationPrincipal User user) {
        return cases.list(user);
    }

    @PostMapping("/cases")
    Map<String, UUID> create(@AuthenticationPrincipal User user, @Valid @RequestBody CaseService.Input in) {
        return Map.of("id", cases.create(user, in));
    }

    @GetMapping("/cases/{id}")
    CaseService.Detail get(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        return cases.detail(user, id);
    }

    @PutMapping("/cases/{id}")
    void update(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody CaseService.Input in) {
        cases.update(user, id, in);
    }

    @DeleteMapping("/cases/{id}")
    void delete(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        cases.delete(user, id);
    }

    @PostMapping("/cases/{id}/submit")
    Map<String, Object> submit(@AuthenticationPrincipal User user, @PathVariable UUID id,
                               @RequestParam(defaultValue = "false") boolean confirmed) {
        var suspects = cases.submit(user, id, confirmed);
        if (suspects.isEmpty()) {
            ai.request(id);
            notifyAdmins(user, id, "Un dossier vous attend", "Le dossier %s vient d'être envoyé.");
        }
        return Map.of("suspects", suspects);
    }

    @PostMapping("/cases/{id}/messages")
    void message(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody Text body) {
        if (!cases.message(user, id, body.text())) return;
        if (user.admin()) notifyOwner(user, id, "Nouveau message", "Le spécialiste a écrit un message sur le dossier %s.");
        else notifyAdmins(user, id, "Nouveau message", "Un confrère a écrit un message sur le dossier %s.");
    }

    @PostMapping("/cases/{id}/close")
    void close(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        cases.close(user, id);
    }

    @PostMapping("/cases/{id}/reopen")
    void reopen(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        cases.reopen(user, id);
        if (!user.admin()) notifyAdmins(user, id, "Dossier rouvert", "Le dossier %s a été rouvert.");
    }

    @PostMapping("/cases/{id}/files")
    void upload(@AuthenticationPrincipal User user, @PathVariable UUID id, @RequestParam MultipartFile file,
                @RequestParam(defaultValue = "false") boolean anonymous) throws IOException {
        if (!anonymous) throw ApiException.bad("Confirmez qu'aucun nom ni élément identifiant n'est visible sur le fichier.");
        files.add(user, id, file.getBytes());
    }

    @GetMapping("/cases/{id}/files/{fileId}")
    ResponseEntity<byte[]> file(@AuthenticationPrincipal User user, @PathVariable UUID id, @PathVariable UUID fileId) {
        var f = files.get(user, id, fileId);
        boolean pdf = f.contentType().equals("application/pdf");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(f.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, pdf ? "attachment; filename=\"document.pdf\"" : "inline")
                .body(f.data());
    }

    @DeleteMapping("/cases/{id}/files/{fileId}")
    void deleteFile(@AuthenticationPrincipal User user, @PathVariable UUID id, @PathVariable UUID fileId) {
        files.delete(user, id, fileId);
    }

    // --- specialist only (enforced by the /api/admin rule in SecurityConfig) ---

    @PostMapping("/admin/cases/{id}/request-info")
    void requestInfo(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody Text body) {
        cases.requestInfo(user, id, body.text());
        notifyOwner(user, id, "Informations complémentaires demandées", "Le spécialiste a besoin de précisions sur le dossier %s.");
    }

    @PutMapping("/admin/cases/{id}/answer")
    void answer(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody Answer body) {
        if (!body.publish()) {
            cases.saveDraftAnswer(user, id, body.text());
            return;
        }
        cases.answer(user, id, body.text());
        notifyOwner(user, id, "Votre avis est disponible", "Le spécialiste a répondu au dossier %s.");
    }

    @PostMapping("/admin/cases/{id}/ai")
    void rerunAi(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        cases.load(user, id);
        ai.request(id);
    }

    /** Light endpoint for polling, so waiting for the AI does not fill the access log. */
    @GetMapping("/admin/cases/{id}/ai")
    CaseService.Ai aiStatus(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        cases.load(user, id);
        return cases.ai(id);
    }

    private void notifyOwner(User user, UUID id, String subject, String sentence) {
        var c = cases.load(user, id);
        mail.caseEvent(c.ownerEmail(), "AMCC : " + subject.toLowerCase(), sentence.formatted(c.code()), id);
    }

    private void notifyAdmins(User user, UUID id, String subject, String sentence) {
        var c = cases.load(user, id);
        String prefix = c.priority().equals("HIGH") ? "[Prioritaire] " : "";
        db.sql("select email from users where role='ADMIN' and status='ACTIVE'").query(String.class).list()
                .forEach(to -> mail.caseEvent(to, prefix + "AMCC : " + subject.toLowerCase(), sentence.formatted(c.code()), id));
    }
}
