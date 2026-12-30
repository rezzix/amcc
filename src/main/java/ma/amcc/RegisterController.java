package ma.amcc;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** The disease registers and their fields. A field can be shared: renaming it changes it in every register that uses it. */
@RestController
@RequestMapping("/api/admin/registers")
class RegisterController {
    /** "source" is the column title in the Excel register, when it is known. */
    record Field(String id, String label, String choices, String section, String source) {}
    /** "next" is the number proposed for a new case: the highest of the register, plus one. */
    record Register(String id, String name, String prefix, int count, int next, List<Field> fields) {}
    record Attribute(String id, String label, String choices) {}
    record All(List<Register> registers, List<Attribute> attributes) {}
    record Row(String id, String name, String prefix, int count, int next) {}
    record Link(String registerId, String id, String label, String choices, String section, String source) {}
    record FieldInput(@Size(max = 40) String id, @NotBlank @Size(max = 100) String label, @NotNull @Size(max = 1000) String choices,
                      @NotBlank @Size(max = 100) String section) {}
    record Input(@NotBlank @Size(max = 60) String name, @NotNull @Pattern(regexp = "[a-z]{1,4}") String prefix,
                 @NotNull @Size(max = 300) List<@Valid @NotNull FieldInput> fields) {}

    private final JdbcClient db;
    private final Audit audit;

    RegisterController(JdbcClient db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    @GetMapping
    All all() {
        return new All(registers(db), db.sql("select id, label, choices from attributes order by label").query(Attribute.class).list());
    }

    static List<Register> registers(JdbcClient db) {
        var fields = new HashMap<String, List<Field>>();
        db.sql("""
                select l.register_id, a.id, a.label, a.choices, l.section, l.source from register_attributes l
                join attributes a on a.id=l.attribute_id order by l.register_id, l.position""").query(Link.class).list()
                .forEach(l -> fields.computeIfAbsent(l.registerId(), k -> new ArrayList<>()).add(new Field(l.id(), l.label(), l.choices(), l.section(), l.source())));
        return db.sql("""
                select g.id, g.name, g.prefix, count(r.id) as count, coalesce(max(r.number), 0) + 1 as next
                from registers g left join records r on r.register_id=g.id group by g.id order by g.position""").query(Row.class).list().stream()
                .map(r -> new Register(r.id(), r.name(), r.prefix(), r.count(), r.next(), fields.getOrDefault(r.id(), List.of()))).toList();
    }

    static Register register(JdbcClient db, String id) {
        return registers(db).stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(ApiException::notFound);
    }

    @PostMapping
    @Transactional
    public Map<String, String> create(@AuthenticationPrincipal User user, @Valid @RequestBody Input in) {
        String id = UUID.randomUUID().toString();
        checkUnique(id, in);
        db.sql("insert into registers(id, name, prefix, position) select ?, ?, ?, coalesce(max(position), 0) + 1 from registers")
                .params(id, in.name().strip(), in.prefix()).update();
        saveFields(id, in.fields());
        audit.log(user.id(), "REGISTER_CHANGED", null, in.name().strip());
        return Map.of("id", id);
    }

    @PutMapping("/{id}")
    @Transactional
    public void update(@AuthenticationPrincipal User user, @PathVariable String id, @Valid @RequestBody Input in) {
        var old = register(db, id);
        if (old.count() > 0 && !old.prefix().equals(in.prefix())) throw ApiException.conflict("Le préfixe ne peut plus changer : ce registre contient des cas.");
        checkUnique(id, in);
        db.sql("update registers set name=?, prefix=? where id=?").params(in.name().strip(), in.prefix(), id).update();
        saveFields(id, in.fields());
        audit.log(user.id(), "REGISTER_CHANGED", null, in.name().strip());
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@AuthenticationPrincipal User user, @PathVariable String id) {
        var old = register(db, id);
        if (old.count() > 0) throw ApiException.conflict("Ce registre contient des cas : il ne peut pas être supprimé.");
        db.sql("delete from registers where id=?").param(id).update();
        forgetUnused();
        audit.log(user.id(), "REGISTER_CHANGED", null, old.name());
    }

    private void checkUnique(String id, Input in) {
        if (in.prefix().equals("p")) throw ApiException.bad("Le préfixe « p » est réservé au code interne des patients.");
        for (var r : registers(db)) {
            if (r.id().equals(id)) continue;
            if (r.prefix().equals(in.prefix())) throw ApiException.conflict("Le préfixe « " + in.prefix() + " » est déjà utilisé par : " + r.name() + ".");
            if (RegisterFile.plain(r.name()).equals(RegisterFile.plain(in.name()))) throw ApiException.conflict("Un registre porte déjà ce nom.");
        }
    }

    /** A removed field disappears from the register only: the values already typed stay in the cases and come back with the field. */
    private void saveFields(String id, List<FieldInput> fields) {
        var sources = new HashMap<String, String>();
        register(db, id).fields().forEach(f -> sources.put(f.id(), f.source()));
        db.sql("delete from register_attributes where register_id=?").param(id).update();
        var labels = new HashSet<String>();
        int position = 0;
        for (var f : fields) {
            if (!labels.add(RegisterFile.plain(f.label()))) throw ApiException.bad("Deux champs portent le même nom : « " + f.label().strip() + " ».");
            String attribute = f.id();
            if (attribute == null) {
                attribute = UUID.randomUUID().toString();
                db.sql("insert into attributes(id, label, choices) values (?, ?, ?)").params(attribute, f.label().strip(), f.choices().strip()).update();
            } else if (db.sql("update attributes set label=?, choices=? where id=?").params(f.label().strip(), f.choices().strip(), attribute).update() == 0)
                throw ApiException.notFound();
            db.sql("insert into register_attributes(register_id, attribute_id, section, position, source) values (?, ?, ?, ?, ?)")
                    .params(id, attribute, f.section().strip(), ++position, sources.getOrDefault(attribute, "")).update();
        }
        // The new names must not repeat another field in the other registers either.
        for (var r : registers(db)) {
            var seen = new HashSet<String>();
            for (var f : r.fields()) if (!seen.add(RegisterFile.plain(f.label())))
                throw ApiException.bad("Le registre « " + r.name() + " » aurait deux champs nommés « " + f.label() + " ».");
        }
        forgetUnused();
    }

    /** Fields that no register uses and that hold no value. */
    private void forgetUnused() {
        db.sql("""
                delete from attributes where id not in (select attribute_id from register_attributes)
                and not exists (select 1 from records r, json_each(r.data) j where j.key=attributes.id)""").update();
    }
}
