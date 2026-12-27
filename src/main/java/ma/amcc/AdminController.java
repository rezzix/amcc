package ma.amcc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin")
class AdminController {
    record Invitation(@NotBlank @Email String email, @NotBlank @Size(max = 100) String displayName) {}
    record Member(UUID id, String email, String displayName, String status, OffsetDateTime createdAt, long caseCount) {}
    record Active(boolean active) {}
    record Settings(@NotBlank @Size(max = 300) String responseTime, @Min(0) @Max(36500) int retentionDays,
                    @Size(max = 2_000) String aiModel, @Size(max = 8_000) String aiPrompt) {}
    record SettingsOut(String responseTime, int retentionDays, String aiModel, String aiPrompt, String defaultAiModel, String defaultAiPrompt) {}
    record LogEntry(OffsetDateTime at, String who, String action, String detail) {}

    private final JdbcClient db;
    private final AuthService auth;
    private final Audit audit;

    AdminController(JdbcClient db, AuthService auth, Audit audit) {
        this.db = db;
        this.auth = auth;
        this.audit = audit;
    }

    @GetMapping("/users")
    List<Member> users() {
        return db.sql("""
                select u.id, u.email, u.display_name, u.status, u.created_at,
                  (select count(*) from cases c where c.owner_id=u.id and c.status<>'DRAFT') as case_count
                from users u where u.role='COLLEAGUE' order by u.display_name""").query(Member.class).list();
    }

    @PostMapping("/invitations")
    void invite(@AuthenticationPrincipal User admin, @Valid @RequestBody Invitation in) {
        auth.invite(in.email(), in.displayName(), "COLLEAGUE");
        audit.log(admin.id(), "USER_INVITED", null, in.email());
    }

    @PutMapping("/users/{id}/active")
    void setActive(@AuthenticationPrincipal User admin, @PathVariable UUID id, @RequestBody Active body) {
        // An account that never chose a password goes back to "invited", not "active".
        String status = body.active() ? "case when password_hash is null then 'INVITED' else 'ACTIVE' end" : "'DISABLED'";
        var email = db.sql("update users set session_version=session_version+1, status=" + status
                        + " where id=? and role='COLLEAGUE' returning email")
                .param(id).query(String.class).optional().orElseThrow(ApiException::notFound);
        audit.log(admin.id(), body.active() ? "USER_ENABLED" : "USER_DISABLED", null, email);
    }

    @GetMapping("/settings")
    SettingsOut settings() {
        var ai = db.sql("select ai_model, ai_prompt from settings").query().singleRow();
        return new SettingsOut(
                db.sql("select response_time from settings").query(String.class).single(),
                db.sql("select retention_days from settings").query(Integer.class).single(),
                String.valueOf(ai.getOrDefault("ai_model", "")),
                String.valueOf(ai.getOrDefault("ai_prompt", "")),
                AiService.DEFAULT_MODEL, AiService.DEFAULT_PROMPT);
    }

    @PutMapping("/settings")
    void saveSettings(@AuthenticationPrincipal User admin, @Valid @RequestBody Settings s) {
        db.sql("update settings set response_time=?, retention_days=?, ai_model=coalesce(?, ''), ai_prompt=coalesce(?, '')")
                .params(s.responseTime(), s.retentionDays(), s.aiModel() == null ? null : s.aiModel().strip(), s.aiPrompt() == null ? null : s.aiPrompt().strip())
                .update();
        audit.log(admin.id(), "SETTINGS_CHANGED", null, "retention=" + s.retentionDays()
                + (s.aiModel() == null || s.aiModel().isBlank() ? "" : ", ai_model=" + s.aiModel().strip()));
    }

    @GetMapping("/log")
    List<LogEntry> log() {
        return db.sql("""
                select l.at, u.display_name as who, l.action, l.detail from audit_log l
                left join users u on u.id=l.user_id order by l.id desc limit 300""").query(LogEntry.class).list();
    }
}
