package ma.amcc;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
class CaseService {
    record Input(@NotNull @Pattern(regexp = "[A-Z]{4}") String code,
                 @NotNull @Pattern(regexp = "LOW|NORMAL|HIGH") String priority,
                 @Min(0) @Max(120) Integer ageYears,
                 @Pattern(regexp = "F|M|N") String sex,
                 @Size(max = 2000) String reason, // only on cases created before the form was rearranged
                 @NotNull @Size(max = 4000) String question,
                 @NotNull Map<String, String> clinical) {}

    record Row(UUID id, UUID ownerId, String ownerName, String ownerEmail, String code, String status, String priority,
               Integer ageYears, String sex, String reason, String question, String clinical, String answer,
               String answerDraft, boolean ownerUnread, boolean adminUnread, OffsetDateTime createdAt,
               OffsetDateTime updatedAt, OffsetDateTime submittedAt, OffsetDateTime answeredAt, OffsetDateTime closedAt) {}

    record Item(UUID id, String ownerName, String code, String status, String priority, Integer ageYears, String sex,
                String reason, boolean unread, OffsetDateTime createdAt, OffsetDateTime submittedAt) {}
    record Message(UUID id, String author, boolean mine, String body, OffsetDateTime createdAt) {}
    record File(UUID id, String contentType, int size) {}
    record Ai(String status, String content, String model, OffsetDateTime updatedAt) {}
    record Detail(UUID id, String ownerName, String code, String status, String priority, Integer ageYears, String sex,
                  String reason, String question, Map<String, String> clinical, String answer, String answerDraft,
                  OffsetDateTime createdAt, OffsetDateTime submittedAt, OffsetDateTime answeredAt,
                  OffsetDateTime closedAt, List<Message> messages, List<File> files, Ai ai) {}

    /** A case is pending until the advice is given, including while the colleague is adding details. */
    record Quota(int mine, int maxMine, int total, int maxTotal) {
        String problem() {
            if (mine >= maxMine) return "Vous avez déjà " + mine + " dossier(s) en attente d'avis (maximum " + maxMine
                    + "). Vous pourrez envoyer celui-ci dès qu'un avis sera rendu.";
            if (total >= maxTotal) return "La file d'attente du spécialiste est complète. Votre brouillon est conservé : réessayez plus tard.";
            return null;
        }
    }

    private static final int MAX_DRAFTS = 10;
    private static final int MAX_UNANSWERED_MESSAGES = 5;

    private static final String SELECT = """
            select c.id, c.owner_id, u.display_name as owner_name, u.email as owner_email, c.code, c.status, c.priority,
              c.age_years, c.sex, c.reason, c.question, c.clinical as clinical, c.answer, c.answer_draft,
              c.owner_unread, c.admin_unread, c.created_at, c.updated_at, c.submitted_at, c.answered_at, c.closed_at
            from cases c join users u on u.id = c.owner_id
            """;

    private final JdbcClient db;
    private final JsonMapper json;
    private final Audit audit;
    private final SecureRandom random = new SecureRandom();

    CaseService(JdbcClient db, JsonMapper json, Audit audit) {
        this.db = db;
        this.json = json;
        this.audit = audit;
    }

    String newCode() {
        while (true) {
            var sb = new StringBuilder();
            for (int i = 0; i < 4; i++) sb.append((char) ('A' + random.nextInt(26)));
            if (!db.sql("select exists(select 1 from cases where code=?)").param(sb.toString()).query(Boolean.class).single())
                return sb.toString();
        }
    }

    List<Item> list(User user) {
        return db.sql("""
                select c.id, u.display_name as owner_name, c.code, c.status, c.priority, c.age_years, c.sex,
                  substr(coalesce(nullif(c.reason, ''), json_extract(c.clinical, '$.symptoms'), ''), 1, 300) as reason,
                  case when :admin then c.admin_unread else c.owner_unread end as unread, c.created_at, c.submitted_at
                from cases c join users u on u.id = c.owner_id
                where (:admin and c.status <> 'DRAFT') or (not :admin and c.owner_id = :uid)
                order by case c.status when 'SUBMITTED' then 0 when 'DRAFT' then 1 when 'MORE_INFO' then 1 when 'ANSWERED' then 2 else 3 end,
                  case when c.status in ('SUBMITTED','DRAFT','MORE_INFO')
                    then case c.priority when 'HIGH' then 0 when 'NORMAL' then 1 else 2 end end,
                  case when c.status = 'SUBMITTED' then c.submitted_at end, c.updated_at desc""")
                .param("admin", user.admin()).param("uid", user.id()).query(Item.class).list();
    }

    /** The only way to load a case: colleagues get their own, the specialist gets everything but drafts. */
    Row load(User user, UUID id) {
        return db.sql(SELECT + "where c.id = :id and ((:admin and c.status <> 'DRAFT') or (not :admin and c.owner_id = :uid))")
                .param("id", id).param("admin", user.admin()).param("uid", user.id())
                .query(Row.class).optional().orElseThrow(ApiException::notFound);
    }

    Detail detail(User user, UUID id) {
        var c = load(user, id);
        db.sql("update cases set " + (user.admin() ? "admin_unread" : "owner_unread") + "=false where id=?").param(id).update();
        audit.log(user.id(), "CASE_VIEWED", id, c.code());
        var ai = user.admin() ? ai(id) : null;
        return new Detail(c.id(), c.ownerName(), c.code(), c.status(), c.priority(), c.ageYears(), c.sex(), c.reason(),
                c.question(), clinical(c), c.answer(), user.admin() ? c.answerDraft() : null, c.createdAt(),
                c.submittedAt(), c.answeredAt(), c.closedAt(), messages(user, id),
                db.sql("select id, content_type, size from attachments where case_id=? order by created_at, rowid").param(id)
                        .query(File.class).list(), ai);
    }

    Ai ai(UUID id) {
        return db.sql("select status, content, model, updated_at from ai_summaries where case_id=?")
                .param(id).query(Ai.class).optional().orElse(null);
    }

    List<Message> messages(User user, UUID id) {
        return db.sql("""
                select m.id, u.display_name as author, m.author_id = ? as mine, m.body, m.created_at
                from messages m join users u on u.id = m.author_id where m.case_id = ? order by m.created_at, m.rowid""")
                .params(user.id(), id).query(Message.class).list();
    }

    Map<String, String> clinical(Row c) {
        return parse(c.clinical());
    }

    Map<String, String> parse(String clinical) {
        return json.readValue(clinical, new TypeReference<>() {});
    }

    Quota quota(User user) {
        return db.sql("""
                select (select count(*) from cases where status in ('SUBMITTED','MORE_INFO') and owner_id=?) as mine,
                  max_pending_per_colleague as max_mine,
                  (select count(*) from cases where status in ('SUBMITTED','MORE_INFO')) as total,
                  max_pending_total as max_total
                from settings""").param(user.id()).query(Quota.class).single();
    }

    /** Must run in the same transaction as the status change, so simultaneous requests cannot both pass. */
    private void requireRoom(User user) {
        String problem = quota(user).problem();
        if (problem != null) throw ApiException.conflict(problem);
    }

    @Transactional
    public UUID create(User user, Input in) {
        if (user.admin()) throw new ApiException(HttpStatus.FORBIDDEN, "Seuls les confrères créent des dossiers.");
        if (db.sql("select count(*) from cases where owner_id=? and status='DRAFT'").param(user.id()).query(Integer.class).single() >= MAX_DRAFTS)
            throw ApiException.conflict("Vous avez déjà " + MAX_DRAFTS + " brouillons. Envoyez-en ou supprimez-en un.");
        try {
            UUID id = db.sql("""
                    insert into cases(id, owner_id, code, priority, age_years, sex, reason, question, clinical)
                    values (:id, :owner, :code, :priority, :age, :sex, :reason, :question, :clinical) returning id""")
                    .param("id", UUID.randomUUID()).param("owner", user.id()).params(values(in)).query(UUID.class).single();
            audit.log(user.id(), "CASE_CREATED", id, in.code());
            return id;
        } catch (DataAccessException e) {
            throw duplicateOr(e);
        }
    }

    void update(User user, UUID id, Input in) {
        requireOwner(user, load(user, id), "DRAFT", "MORE_INFO");
        try {
            int n = db.sql("""
                    update cases set code=:code, priority=:priority, age_years=:age, sex=:sex, reason=:reason,
                      question=:question, clinical=:clinical, updated_at=datetime('now')
                    where id=:id and status in ('DRAFT','MORE_INFO')""")
                    .param("id", id).params(values(in)).update();
            if (n == 0) throw stale();
        } catch (DataAccessException e) {
            throw duplicateOr(e);
        }
        audit.log(user.id(), "CASE_UPDATED", id, in.code());
    }

    private Map<String, Object> values(Input in) {
        var clean = new HashMap<String, String>();
        in.clinical().forEach((k, v) -> {
            if (!CaseForm.FIELDS.containsKey(k) || (v != null && v.length() > 5000))
                throw ApiException.bad("Un champ clinique est invalide ou trop long (5 000 caractères maximum).");
            if (v != null && !v.isBlank()) clean.put(k, v.strip());
        });
        var out = new HashMap<String, Object>();
        out.put("code", in.code());
        out.put("priority", in.priority());
        out.put("age", in.ageYears());
        out.put("sex", in.sex());
        out.put("reason", in.reason() == null ? "" : in.reason().strip());
        out.put("question", in.question().strip());
        out.put("clinical", json.writeValueAsString(clean));
        return out;
    }

    /** Returns suspected identifying details; the case is submitted only if there are none or the colleague confirmed. */
    @Transactional
    public List<String> submit(User user, UUID id, boolean confirmed) {
        var c = load(user, id);
        requireOwner(user, c, "DRAFT", "MORE_INFO");
        // A case sent back for details already holds its place in the queue.
        if (c.status().equals("DRAFT")) requireRoom(user);
        var clinical = clinical(c);
        if (c.ageYears() == null || c.sex() == null || c.question().isBlank()
                || CaseForm.FIELDS.values().stream().anyMatch(f -> f.required() && !clinical.containsKey(f.key())))
            throw ApiException.bad("Renseignez l'âge, le sexe, les symptômes et votre question avant d'envoyer.");
        var suspects = Identifiers.find(String.join("\n", c.reason(), c.question(), String.join("\n", clinical.values())));
        if (!suspects.isEmpty() && !confirmed) return suspects;
        move(id, "SUBMITTED", "submitted_at=datetime('now'), admin_unread=true", "DRAFT", "MORE_INFO");
        audit.log(user.id(), "CASE_SUBMITTED", id, c.code());
        return List.of();
    }

    /** Returns false when the recipient already has unread news on this case, so no new notification is needed. */
    @Transactional
    public boolean message(User user, UUID id, String body) {
        var c = load(user, id);
        if (c.status().equals("DRAFT") || c.status().equals("CLOSED"))
            throw ApiException.conflict("Rouvrez ou envoyez le dossier avant d'écrire un message.");
        if (!user.admin() && unanswered(c) >= MAX_UNANSWERED_MESSAGES)
            throw ApiException.conflict("Vous avez envoyé " + MAX_UNANSWERED_MESSAGES + " messages sans réponse. Attendez celle du spécialiste.");
        db.sql("insert into messages(id, case_id, author_id, body) values (?, ?, ?, ?)").params(UUID.randomUUID(), id, user.id(), body.strip()).update();
        db.sql("update cases set updated_at=datetime('now'), " + (user.admin() ? "owner_unread" : "admin_unread") + "=true where id=?")
                .param(id).update();
        audit.log(user.id(), "MESSAGE_SENT", id, c.code());
        return user.admin() ? !c.ownerUnread() : !c.adminUnread();
    }

    /** Colleague messages since the specialist last wrote or gave advice. */
    private int unanswered(Row c) {
        return db.sql("""
                select count(*) from messages m join cases c on c.id = m.case_id
                where c.id = :id and m.author_id = c.owner_id and (c.answered_at is null or m.created_at > c.answered_at)
                  and m.rowid > coalesce((select max(rowid) from messages where case_id = :id and author_id <> c.owner_id), 0)""")
                .param("id", c.id()).query(Integer.class).single();
    }

    @Transactional
    public void requestInfo(User admin, UUID id, String body) {
        message(admin, id, body);
        move(id, "MORE_INFO", "owner_unread=true", "SUBMITTED", "ANSWERED");
    }

    void saveDraftAnswer(User admin, UUID id, String text) {
        load(admin, id);
        db.sql("update cases set answer_draft=? where id=?").params(text, id).update();
    }

    @Transactional
    public void answer(User admin, UUID id, String text) {
        if (text.isBlank()) throw ApiException.bad("La réponse est vide.");
        var c = load(admin, id);
        move(id, "ANSWERED", "answered_at=datetime('now'), owner_unread=true", "SUBMITTED", "MORE_INFO", "ANSWERED");
        db.sql("update cases set answer=?, answer_draft=null where id=?").params(text.strip(), id).update();
        audit.log(admin.id(), "CASE_ANSWERED", id, c.code());
    }

    @Transactional
    public void close(User user, UUID id) {
        var c = load(user, id);
        move(id, "CLOSED", "closed_at=datetime('now')", "ANSWERED");
        audit.log(user.id(), "CASE_CLOSED", id, c.code());
    }

    @Transactional
    public void reopen(User user, UUID id) {
        var c = load(user, id);
        if (!user.admin()) requireRoom(user);
        move(id, "SUBMITTED", "closed_at=null, submitted_at=datetime('now'), " + (user.admin() ? "owner_unread" : "admin_unread") + "=true", "CLOSED");
        audit.log(user.id(), "CASE_REOPENED", id, c.code());
    }

    /** Colleagues can delete their drafts; the specialist can delete any case, e.g. one that identifies a patient. */
    @Transactional
    public void delete(User user, UUID id) {
        var c = load(user, id);
        if (!user.admin()) requireOwner(user, c, "DRAFT");
        db.sql("delete from cases where id=?").param(id).update();
        audit.log(user.id(), "CASE_DELETED", id, c.code());
    }

    void requireOwner(User user, Row c, String... statuses) {
        if (!c.ownerId().equals(user.id())) throw new ApiException(HttpStatus.FORBIDDEN, "Action réservée à l'auteur du dossier.");
        if (!List.of(statuses).contains(c.status())) throw stale();
    }

    private void move(UUID id, String to, String set, String... from) {
        int n = db.sql("update cases set status=:to, updated_at=datetime('now'), " + set + " where id=:id and status in (:from)")
                .param("to", to).param("id", id).param("from", List.of(from)).update();
        if (n == 0) throw stale();
    }

    private static ApiException stale() {
        return ApiException.conflict("Cette action n'est pas possible dans l'état actuel du dossier.");
    }

    /** Spring has no error mapping for SQLite, so the unique constraint is recognised by its message. */
    private static RuntimeException duplicateOr(DataAccessException e) {
        if (!String.valueOf(e.getMostSpecificCause().getMessage()).contains("UNIQUE constraint failed: cases")) return e;
        return ApiException.conflict("Vous avez déjà un dossier avec ce code. Choisissez-en un autre.");
    }
}
