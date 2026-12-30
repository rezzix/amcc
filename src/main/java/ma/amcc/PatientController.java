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

/** The specialist's own patients. The /api/admin rule in SecurityConfig keeps colleagues out; nothing here is sent to the AI. */
@RestController
@RequestMapping("/api/admin/patients")
class PatientController {
    private static final int PAGE = 50;

    /** "next" is the number proposed for a new patient: the highest of the register, plus one. */
    record RegisterView(String disease, String prefix, int next) {}
    record FieldView(String key, String label, List<String> diseases) {}
    record SectionView(String title, List<FieldView> fields) {}
    record Form(List<RegisterView> registers, List<SectionView> sections) {}
    record Highest(String disease, int number) {}
    record Item(UUID id, String code, String disease, String sex, Integer birthYear, String diagnosisYear, String location, boolean toCheck) {}
    record Page(List<Item> items, int total) {}
    record Row(UUID id, String code, String disease, String sex, Integer birthYear, String data, boolean toCheck, String importNote) {}
    record Note(UUID id, String day, String body) {}
    record Detail(UUID id, String code, String disease, String sex, Integer birthYear, Map<String, String> data, boolean toCheck,
                  String importNote, List<Note> notes) {}
    record Input(@NotNull @Pattern(regexp = PatientForm.CODE) String code, @Pattern(regexp = "F|M") String sex,
                 @Min(1900) @Max(2200) Integer birthYear, @NotNull Map<String, String> data, boolean toCheck) {}
    record NewNote(@NotNull LocalDate day, @NotBlank @Size(max = 10000) String body) {}
    record Report(String disease, int added, int merged, int toCheck, int existing, List<Registers.Skipped> skipped) {}

    private final JdbcClient db;
    private final JsonMapper json;
    private final Audit audit;

    PatientController(JdbcClient db, JsonMapper json, Audit audit) {
        this.db = db;
        this.json = json;
        this.audit = audit;
    }

    @GetMapping("/form")
    Form form() {
        var highest = db.sql("select disease, max(number) as number from patients group by disease").query(Highest.class).list().stream()
                .collect(Collectors.toMap(Highest::disease, Highest::number));
        return new Form(PatientForm.REGISTERS.stream().map(r -> new RegisterView(r.disease(), r.prefix(), highest.getOrDefault(r.disease(), 0) + 1)).toList(),
                PatientForm.SECTIONS.stream().map(s -> new SectionView(s.title(), s.fields().stream().map(f -> new FieldView(f.key(), f.label(),
                        PatientForm.REGISTERS.stream().map(PatientForm.Register::disease).filter(f::appliesTo).toList())).toList())).toList());
    }

    @GetMapping
    Page list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String disease,
              @RequestParam(defaultValue = "false") boolean check, @RequestParam(defaultValue = "0") int page) {
        String text = Registers.plain(q);
        String where = " from patients where (:disease='' or disease=:disease) and (not :check or to_check) and instr(search, :q) > 0";
        var params = Map.of("disease", disease, "check", check, "q", text);
        return new Page(db.sql("""
                select id, code, disease, sex, birth_year, json_extract(data, '$.diagnosisYear') as diagnosis_year,
                  json_extract(data, '$.location') as location, to_check""" + where
                + " order by code=:q desc, disease, number, code limit " + PAGE + " offset :offset")
                .params(params).param("offset", Math.max(0, page) * (long) PAGE).query(Item.class).list(),
                db.sql("select count(*)" + where).params(params).query(Integer.class).single());
    }

    @GetMapping("/{id}")
    Detail get(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        var p = load(id);
        audit.log(user.id(), "PATIENT_VIEWED", null, p.code());
        return new Detail(p.id(), p.code(), p.disease(), p.sex(), p.birthYear(), json.readValue(p.data(), new TypeReference<>() {}), p.toCheck(),
                p.importNote(), db.sql("select id, day, body from patient_notes where patient_id=? order by day desc, created_at desc, rowid desc")
                .param(id).query(Note.class).list());
    }

    @PostMapping
    @Transactional
    public Map<String, UUID> create(@AuthenticationPrincipal User user, @Valid @RequestBody Input in) {
        if (db.sql("select exists(select 1 from patients where code=?)").param(in.code()).query(Boolean.class).single())
            throw ApiException.conflict("Le code " + in.code() + " existe déjà.");
        UUID id = insert(in.code(), in.sex(), in.birthYear(), clean(in.data()), in.toCheck(), "");
        audit.log(user.id(), "PATIENT_CREATED", null, in.code());
        return Map.of("id", id);
    }

    /** The code cannot change: it links the record to the paper register. */
    @PutMapping("/{id}")
    @Transactional
    public void update(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody Input in) {
        String code = load(id).code();
        var data = clean(in.data());
        db.sql("update patients set sex=:sex, birth_year=:year, data=:data, search=:search, to_check=:check, updated_at=datetime('now') where id=:id")
                .param("sex", in.sex()).param("year", in.birthYear()).param("data", json.writeValueAsString(data)).param("search", search(code, data))
                .param("check", in.toCheck()).param("id", id).update();
        audit.log(user.id(), "PATIENT_UPDATED", null, code);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@AuthenticationPrincipal User user, @PathVariable UUID id) {
        String code = load(id).code();
        db.sql("delete from patients where id=?").param(id).update();
        audit.log(user.id(), "PATIENT_DELETED", null, code);
    }

    @PostMapping("/{id}/notes")
    void addNote(@AuthenticationPrincipal User user, @PathVariable UUID id, @Valid @RequestBody NewNote note) {
        String code = load(id).code();
        db.sql("insert into patient_notes(id, patient_id, day, body) values (?, ?, ?, ?)")
                .params(UUID.randomUUID(), id, note.day().toString(), note.body().strip()).update();
        audit.log(user.id(), "PATIENT_NOTE_ADDED", null, code);
    }

    @DeleteMapping("/{id}/notes/{noteId}")
    void deleteNote(@AuthenticationPrincipal User user, @PathVariable UUID id, @PathVariable UUID noteId) {
        String code = load(id).code();
        if (db.sql("delete from patient_notes where id=? and patient_id=?").params(noteId, id).update() == 0) throw ApiException.notFound();
        audit.log(user.id(), "PATIENT_NOTE_DELETED", null, code);
    }

    /** Without confirmation, only reports what would happen. Patients already present are never overwritten. */
    @PostMapping("/import")
    @Transactional
    public Report importRegister(@AuthenticationPrincipal User user, @RequestParam MultipartFile file,
                                 @RequestParam(defaultValue = "false") boolean confirmed) throws IOException {
        var register = Registers.read(file.getBytes());
        var known = new HashSet<>(db.sql("select code from patients").query(String.class).list());
        var fresh = register.patients().stream().filter(p -> !known.contains(p.code)).toList();
        if (confirmed) {
            for (var p : fresh) insert(p.code, p.sex, p.birthYear, p.data, p.toCheck, String.join("\n", p.notes));
            audit.log(user.id(), "PATIENTS_IMPORTED", null, register.disease() + " : " + fresh.size());
        }
        return new Report(register.disease(), fresh.size(), (int) fresh.stream().filter(p -> p.rows > 1).count(),
                (int) fresh.stream().filter(p -> p.toCheck).count(), register.patients().size() - fresh.size(), register.skipped());
    }

    private Row load(UUID id) {
        return db.sql("select id, code, disease, sex, birth_year, data, to_check, import_note from patients where id=?")
                .param(id).query(Row.class).optional().orElseThrow(ApiException::notFound);
    }

    private UUID insert(String code, String sex, Integer birthYear, Map<String, String> data, boolean toCheck, String note) {
        UUID id = UUID.randomUUID();
        db.sql("""
                insert into patients(id, code, number, disease, sex, birth_year, data, search, to_check, import_note)
                values (:id, :code, :number, :disease, :sex, :year, :data, :search, :check, :note)""")
                .param("id", id).param("code", code).param("number", Integer.valueOf(code.replaceAll("\\D", "")))
                .param("disease", PatientForm.disease(code)).param("sex", sex).param("year", birthYear)
                .param("data", json.writeValueAsString(data)).param("search", search(code, data)).param("check", toCheck).param("note", note).update();
        return id;
    }

    private static String search(String code, Map<String, String> data) {
        return Registers.plain(code + "\n" + String.join("\n", data.values()));
    }

    private static Map<String, String> clean(Map<String, String> data) {
        var out = new HashMap<String, String>();
        data.forEach((k, v) -> {
            if (!PatientForm.FIELDS.containsKey(k) || (v != null && v.length() > 5000)) throw ApiException.bad("Un champ est invalide ou trop long (5 000 caractères maximum).");
            if (v != null && !v.isBlank()) out.put(k, v.strip());
        });
        return out;
    }
}
