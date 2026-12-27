package ma.amcc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
                    @Size(max = 100) String aiModel, @Size(max = 8_000) String aiPrompt,
                    @Min(1) @Max(1000) int maxPendingPerColleague, @Min(1) @Max(1000) int maxPendingTotal,
                    @NotNull @Pattern(regexp = "DAILY|WEEKLY") String digestFrequency, @Min(1) @Max(7) int digestDay,
                    @NotNull @Pattern(regexp = "([01]\\d|2[0-3]):[0-5]\\d") String digestTime) {}
    record SettingsRow(String responseTime, int retentionDays, String aiModel, String aiPrompt,
                       int maxPendingPerColleague, int maxPendingTotal,
                       String digestFrequency, int digestDay, String digestTime) {}
    record SettingsOut(String responseTime, int retentionDays, String aiModel, String aiPrompt,
                       int maxPendingPerColleague, int maxPendingTotal,
                       String digestFrequency, int digestDay, String digestTime, String defaultAiModel, String defaultAiPrompt) {}
    record LogEntry(OffsetDateTime at, String who, String action, String detail) {}

    private final JdbcClient db;
    private final AuthService auth;
    private final Audit audit;
    private final AppProps props;

    AdminController(JdbcClient db, AuthService auth, Audit audit, AppProps props) {
        this.db = db;
        this.auth = auth;
        this.audit = audit;
        this.props = props;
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
        var s = db.sql("select * from settings").query(SettingsRow.class).single();
        return new SettingsOut(s.responseTime(), s.retentionDays(), s.aiModel(), s.aiPrompt(), s.maxPendingPerColleague(),
                s.maxPendingTotal(), s.digestFrequency(), s.digestDay(), s.digestTime(), props.ai().model(), AiService.DEFAULT_PROMPT);
    }

    @PutMapping("/settings")
    void saveSettings(@AuthenticationPrincipal User admin, @Valid @RequestBody Settings s) {
        db.sql("update settings set response_time=?, retention_days=?, ai_model=coalesce(?, ''), ai_prompt=coalesce(?, ''),"
                        + " max_pending_per_colleague=?, max_pending_total=?,"
                        // A new schedule starts from now: no summary for a time that has already passed.
                        + " digest_last_sent=case when (digest_frequency, digest_day, digest_time)=(?, ?, ?) then digest_last_sent else datetime('now') end,"
                        + " digest_frequency=?, digest_day=?, digest_time=?")
                .params(s.responseTime(), s.retentionDays(), s.aiModel() == null ? null : s.aiModel().strip(), s.aiPrompt() == null ? null : s.aiPrompt().strip(),
                        s.maxPendingPerColleague(), s.maxPendingTotal(), s.digestFrequency(), s.digestDay(), s.digestTime(),
                        s.digestFrequency(), s.digestDay(), s.digestTime())
                .update();
        audit.log(admin.id(), "SETTINGS_CHANGED", null, "retention=" + s.retentionDays()
                + ", limits=" + s.maxPendingPerColleague() + "/" + s.maxPendingTotal()
                + ", summary=" + s.digestFrequency() + " " + s.digestTime()
                + (s.aiModel() == null || s.aiModel().isBlank() ? "" : ", ai_model=" + s.aiModel().strip()));
    }

    @GetMapping("/log")
    List<LogEntry> log() {
        return db.sql("""
                select l.at, u.display_name as who, l.action, l.detail from audit_log l
                left join users u on u.id=l.user_id order by l.id desc limit 300""").query(LogEntry.class).list();
    }
}
