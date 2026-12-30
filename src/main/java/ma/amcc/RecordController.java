package ma.amcc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * The specialist's own cases: one per patient and register. The patient is created with the first case and deleted with the last one.
 * The /api/admin rule in SecurityConfig keeps colleagues out; nothing here is sent to the AI.
 */
@RestController
@RequestMapping("/api/admin/records")
class RecordController {
    private static final int PAGE = 50;

    record Item(UUID id, String code, String register, String sex, Integer birthYear, String diagnosisYear, String summary, boolean toCheck) {}
    record Page(List<Item> items, int total) {}
    record Row(UUID id, String code, String registerId, UUID patientId, int patientNumber, String sex, Integer birthYear, String data,
               boolean toCheck, String importNote) {}
    record Note(UUID id, String day, String body) {}
    record Other(UUID id, String code, String register) {}
    record Detail(UUID id, String code, String registerId, UUID patientId, int patientNumber, String sex, Integer birthYear, Map<String, String> data,
                  boolean toCheck, String importNote, List<Note> notes, List<Other> others) {}
    /** With a patientId, the case is added to that patient, whose sex and year of birth are kept. */
    record NewRecord(@NotNull String registerId, @NotNull @Size(max = 20) String code, UUID patientId, @Pattern(regexp = "F|M") String sex,
                     @Min(1900) @Max(2200) Integer birthYear, @NotNull Map<String, String> data) {}
    record Update(@Pattern(regexp = "F|M") String sex, @Min(1900) @Max(2200) Integer birthYear, @NotNull Map<String, String> data, boolean toCheck) {}
    record NewNote(@NotNull LocalDate day, @NotBlank @Size(max = 10000) String body) {}
    record LinkInput(@Size(max = 20) String code) {}
    record Report(String register, int added, int merged, int toCheck, int existing, boolean numbered, List<RegisterFile.Skipped> skipped, List<String> ignored) {}

    private final JdbcClient db;
    private final JsonMapper json;
    private final Audit audit;

    RecordController(JdbcClient db, JsonMapper json, Audit audit) {
        this.db = db;
        this.json = json;
        this.audit = audit;
    }

    @GetMapping
    Page list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String register,
              @RequestParam(defaultValue = "false") boolean check, @RequestParam(defaultValue = "0") int page) {
        String from = """
                 from records r join patients p on p.id=r.patient_id join registers g on g.id=r.register_id
                where (:register='' or r.register_id=:register) and (not :check or r.to_check) and (instr(r.search, :q) > 0 or 'p' || p.number = :q)""";
        var params = Map.of("register", register, "check", check, "q", RegisterFile.plain(q));
        return new Page(db.sql("""
                select r.id, r.code, g.name as register, p.sex, p.birth_year, json_extract(r.data, '$.diagnosisYear') as diagnosis_year,
                  coalesce(json_extract(r.data, '$.location'), json_extract(r.data, '$.diagnosis'), json_extract(r.data, '$.revealing')) as summary, r.to_check"""
                + from + " order by r.code=:q desc, g.position, r.number, r.code limit " + PAGE + " offset :offset")
                .params(params).param("offset", Math.max(0, page) * (long) PAGE).query(Item.class).list(),
                db.sql("select count(*)" + from).params(params).query(Integer.class).single());
    }

    @GetMapping("/{id}")
    Detail get(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        var r = load(id);
        audit.log(user.id(), "PATIENT_VIEWED", null, r.code());
        return new Detail(r.id(), r.code(), r.registerId(), r.patientId(), r.patientNumber(), r.sex(), r.birthYear(), data(r), r.toCheck(), r.importNote(),
                db.sql("select id, day, body from record_notes where record_id=? order by day desc, created_at desc, rowid desc").param(id).query(Note.class).list(),
                db.sql("""
                        select r.id, r.code, g.name as register from records r join registers g on g.id=r.register_id
                        where r.patient_id=? and r.id<>? order by g.position""").params(r.patientId(), id).query(Other.class).list());
    }

    @PostMapping
    @Transactional
    public Map<String, UUID> create(@AuthenticationPrincipal User user, @Valid @RequestBody NewRecord in) {
        var register = RegisterController.register(db, in.registerId());
        if (!in.code().matches(register.prefix() + "[1-9]\\d{0,4}(bis)?"))
            throw ApiException.bad("Le code doit être « " + register.prefix() + " » suivi d'un numéro.");
        if (db.sql("select exists(select 1 from records where code=?)").param(in.code()).query(Boolean.class).single())
            throw ApiException.conflict("Le code " + in.code() + " existe déjà.");
        UUID patient = in.patientId();
        if (patient == null) patient = newPatient(in.sex(), in.birthYear());
        else if (!db.sql("select exists(select 1 from patients where id=?)").param(patient).query(Boolean.class).single()) throw ApiException.notFound();
        else checkFree(patient, register.id());
        UUID id = insert(patient, register.id(), in.code(), clean(register, in.data()), false, "");
        audit.log(user.id(), "PATIENT_CREATED", null, in.code());
        return Map.of("id", id);
    }

    /** The code cannot change: it links the case to the paper register. Sex and year of birth belong to the patient, so they change in all their cases. */
    @PutMapping("/{id}")
    @Transactional
    public void update(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody Update in) {
        var old = load(id);
        var register = RegisterController.register(db, old.registerId());
        // Values of fields removed from the register are kept.
        var data = new HashMap<>(data(old));
        register.fields().forEach(f -> data.remove(f.id()));
        data.putAll(clean(register, in.data()));
        db.sql("update records set data=:data, search=:search, to_check=:check, updated_at=datetime('now') where id=:id")
                .param("data", json.writeValueAsString(data)).param("search", search(old.code(), data)).param("check", in.toCheck()).param("id", id).update();
        db.sql("update patients set sex=:sex, birth_year=:year where id=:id").param("sex", in.sex()).param("year", in.birthYear()).param("id", old.patientId()).update();
        audit.log(user.id(), "PATIENT_UPDATED", null, old.code());
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        String code = load(id).code();
        db.sql("delete from records where id=?").param(id).update();
        forgetPatientsWithoutCase();
        audit.log(user.id(), "PATIENT_DELETED", null, code);
    }

    /** Two registers were filled in separately: says that this case and another one are the same person. Without a code, separates the case again. */
    @PostMapping("/{id}/patient")
    @Transactional
    public void link(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody LinkInput in) {
        var r = load(id);
        UUID patient;
        String code = in.code() == null ? "" : in.code().strip().toLowerCase();
        if (code.isEmpty()) patient = newPatient(r.sex(), r.birthYear());
        else {
            patient = db.sql("select patient_id from records where code=?").param(code).query(String.class).optional().map(UUID::fromString)
                    .orElseThrow(() -> ApiException.bad("Aucun cas ne porte le code " + code + "."));
            if (patient.equals(r.patientId())) return;
            checkFree(patient, r.registerId());
            db.sql("update patients set sex=coalesce(sex, :sex), birth_year=coalesce(birth_year, :year) where id=:id")
                    .param("sex", r.sex()).param("year", r.birthYear()).param("id", patient).update();
        }
        db.sql("update records set patient_id=? where id=?").params(patient, id).update();
        forgetPatientsWithoutCase();
        audit.log(user.id(), "PATIENT_LINKED", null, code.isEmpty() ? r.code() : r.code() + " + " + code);
    }

    @PostMapping("/{id}/notes")
    void addNote(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody NewNote note) {
        String code = load(id).code();
        db.sql("insert into record_notes(id, record_id, day, body) values (?, ?, ?, ?)")
                .params(UUID.randomUUID(), id, note.day().toString(), note.body().strip()).update();
        audit.log(user.id(), "PATIENT_NOTE_ADDED", null, code);
    }

    @DeleteMapping("/{id}/notes/{noteId}")
    void deleteNote(@AuthenticationPrincipal User user, @PathVariable UUID id, @PathVariable UUID noteId) {
        String code = load(id).code();
        if (db.sql("delete from record_notes where id=? and record_id=?").params(noteId, id).update() == 0) throw ApiException.notFound();
        audit.log(user.id(), "PATIENT_NOTE_DELETED", null, code);
    }

    /** Without confirmation, only reports what would happen. Cases already present are never overwritten. */
    @PostMapping("/import")
    @Transactional
    public Report importRegister(@AuthenticationPrincipal User user, @RequestParam MultipartFile file, @RequestParam String register,
                                 @RequestParam(defaultValue = "false") boolean confirmed) throws IOException {
        var target = RegisterController.register(db, register);
        var read = RegisterFile.read(file.getBytes(), target, RegisterController.registers(db));
        var known = new HashSet<>(db.sql("select code from records").query(String.class).list());
        var fresh = read.entries().stream().filter(e -> !known.contains(e.code)).toList();
        if (confirmed) {
            for (var e : fresh) insert(newPatient(e.sex, e.birthYear), target.id(), e.code, e.data, e.toCheck, String.join("\n", e.notes));
            audit.log(user.id(), "PATIENTS_IMPORTED", null, target.name() + " : " + fresh.size());
        }
        return new Report(target.name(), fresh.size(), (int) fresh.stream().filter(e -> e.rows > 1).count(), (int) fresh.stream().filter(e -> e.toCheck).count(),
                read.entries().size() - fresh.size(), read.numbered(), read.skipped(), read.ignored());
    }

    private Row load(UUID id) {
        return db.sql("""
                select r.id, r.code, r.register_id, r.patient_id, p.number as patient_number, p.sex, p.birth_year, r.data, r.to_check, r.import_note
                from records r join patients p on p.id=r.patient_id where r.id=?""").param(id).query(Row.class).optional().orElseThrow(ApiException::notFound);
    }

    private Map<String, String> data(Row r) {
        return json.readValue(r.data(), new TypeReference<>() {});
    }

    private void checkFree(UUID patient, String register) {
        db.sql("select code from records where patient_id=? and register_id=?").params(patient, register).query(String.class).optional()
                .ifPresent(code -> { throw ApiException.conflict("Ce patient a déjà un cas dans ce registre : " + code + "."); });
    }

    private UUID newPatient(String sex, Integer birthYear) {
        UUID id = UUID.randomUUID();
        db.sql("insert into patients(id, number, sex, birth_year) select :id, coalesce(max(number), 0) + 1, :sex, :year from patients")
                .param("id", id).param("sex", sex).param("year", birthYear).update();
        return id;
    }

    private void forgetPatientsWithoutCase() {
        db.sql("delete from patients where id not in (select patient_id from records)").update();
    }

    private UUID insert(UUID patient, String register, String code, Map<String, String> data, boolean toCheck, String note) {
        UUID id = UUID.randomUUID();
        db.sql("""
                insert into records(id, patient_id, register_id, code, number, data, search, to_check, import_note)
                values (:id, :patient, :register, :code, :number, :data, :search, :check, :note)""")
                .param("id", id).param("patient", patient).param("register", register).param("code", code)
                .param("number", Integer.valueOf(code.replaceAll("\\D", ""))).param("data", json.writeValueAsString(data))
                .param("search", search(code, data)).param("check", toCheck).param("note", note).update();
        return id;
    }

    private static String search(String code, Map<String, String> data) {
        return RegisterFile.plain(code + "\n" + String.join("\n", data.values()));
    }

    private static Map<String, String> clean(RegisterController.Register register, Map<String, String> data) {
        var allowed = register.fields().stream().map(RegisterController.Field::id).collect(Collectors.toSet());
        var out = new HashMap<String, String>();
        data.forEach((k, v) -> {
            if (!allowed.contains(k) || (v != null && v.length() > 5000)) throw ApiException.bad("Un champ est invalide ou trop long (5 000 caractères maximum).");
            if (v != null && !v.isBlank()) out.put(k, v.strip());
        });
        return out;
    }
}
