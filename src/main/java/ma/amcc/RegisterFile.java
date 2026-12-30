package ma.amcc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.time.Year;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.ReadingOptions;
import org.dhatim.fastexcel.reader.Row;

/**
 * Reads an Excel register (.xlsx). Columns are recognised by their title, in any order. A column that is not a field of the register is
 * never stored, only named in the report: this is what keeps patient names out.
 */
final class RegisterFile {
    static final class Entry {
        String code, sex;
        Integer birthYear;
        final Map<String, String> data = new HashMap<>();
        /** What a person should look at: a corrected code, an unreadable value, or a second row that differs. */
        final List<String> notes = new ArrayList<>();
        boolean toCheck;
        int rows = 1;
    }
    record Skipped(int row, String code, String reason) {}
    /** "numbered": the file had no codes, so the cases were numbered in the order of the file. */
    record Content(List<Entry> entries, boolean numbered, List<Skipped> skipped, List<String> ignored) {}
    private record Header(int row, Map<Integer, String> fields, int code, int sex, int birth, int titles) {
        int known() {
            return fields.size() + (code >= 0 ? 1 : 0) + (sex >= 0 ? 1 : 0) + (birth >= 0 ? 1 : 0);
        }
    }

    private static final Set<String> CODE = Set.of("code", "num de crohn", "num_crohn", "numero"), SEX = Set.of("sexe"),
            BIRTH = Set.of("annee de naissance", "date de naissance");
    private static final Pattern NO_VALUE = Pattern.compile("nd|nm|np|na|\\?+|non ?m[eo]n?t\\w*|non precise?e?|non dispo\\w*|(pas (de )?|sans )fiche(/numero.*)?");
    private static final Pattern NOT_DONE = Pattern.compile("nf|(non|pas) ?faite?s?");
    private static final Pattern FULL_DATE = Pattern.compile("\\d{1,2}[/.-]\\d{1,2}[/.-](\\d{4})");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private RegisterFile() {}

    static Content read(byte[] file, RegisterController.Register register, List<RegisterController.Register> all) {
        try (var book = new ReadableWorkbook(new ByteArrayInputStream(file), new ReadingOptions(true, true))) {
            Header best = null;
            List<Row> rows = List.of();
            for (var sheet : book.getSheets().toList()) {
                var candidate = sheet.read();
                var h = header(candidate, register);
                if (h != null && (best == null || h.known() > best.known())) {
                    best = h;
                    rows = candidate;
                }
            }
            if (best == null || best.fields().isEmpty() || best.known() * 2 < best.titles())
                throw ApiException.bad("Les titres des colonnes ne correspondent pas aux champs du registre « " + register.name() + " ».");
            for (var other : all) {
                var h = header(rows, other);
                if (h != null && h.known() > best.known())
                    throw ApiException.bad("Ce fichier ressemble au registre « " + other.name() + " », pas à « " + register.name() + " ».");
            }
            return read(rows, best, register);
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw ApiException.bad("Ce fichier n'est pas un classeur Excel (.xlsx) lisible.");
        }
    }

    /** The titles may sit below a row of group titles: takes the best of the first five rows. */
    private static Header header(List<Row> rows, RegisterController.Register register) {
        var names = new HashMap<String, String>();
        register.fields().forEach(f -> { if (!f.source().isEmpty()) names.put(f.source(), f.id()); });
        register.fields().forEach(f -> names.putIfAbsent(plain(f.label()), f.id()));
        int width = rows.stream().mapToInt(Row::getCellCount).max().orElse(0); // columns without a title count too
        Header best = null;
        for (int r = 0; r < Math.min(5, rows.size()); r++) {
            var fields = new LinkedHashMap<Integer, String>();
            var seen = new HashMap<String, Integer>();
            int code = -1, sex = -1, birth = -1, titles = 0;
            for (int i = 0; i < width; i++) {
                String title = plain(text(rows.get(r), i));
                int n = seen.merge(title, 1, Integer::sum);
                if (!title.isEmpty()) titles++;
                // A repeated or missing title is told apart by its rank: "anapath#2", "#1".
                String field = names.get(n == 1 && !title.isEmpty() ? title : title + "#" + n);
                if (code < 0 && CODE.contains(title)) code = i;
                else if (sex < 0 && SEX.contains(title)) sex = i;
                else if (birth < 0 && BIRTH.contains(title)) birth = i;
                else if (field != null && !fields.containsValue(field)) fields.put(i, field);
            }
            var h = new Header(r, fields, code, sex, birth, titles);
            if (best == null || h.known() > best.known()) best = h;
        }
        return best;
    }

    private static Content read(List<Row> all, Header h, RegisterController.Register register) {
        var rows = all.subList(h.row() + 1, all.size());
        var byCode = new LinkedHashMap<String, Entry>();
        var skipped = new ArrayList<Skipped>();
        String previous = "";
        int number = 0;
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String raw = h.code() < 0 ? "" : text(row, h.code());
            var e = entry(row, h);
            if (e.sex == null && e.birthYear == null && e.data.isEmpty()) {
                if (!raw.isEmpty()) skipped.add(new Skipped(row.getRowNum(), raw, "ligne vide"));
            } else if (h.code() < 0) {
                e.code = register.prefix() + ++number;
                byCode.put(e.code, e);
            } else if (!code(register.prefix(), raw, previous, i + 1 < rows.size() ? text(rows.get(i + 1), h.code()) : "", e)) {
                skipped.add(new Skipped(row.getRowNum(), raw, "code illisible"));
            } else {
                var first = byCode.putIfAbsent(e.code, e);
                if (first != null) merge(first, e, row.getRowNum(), register);
            }
            if (!raw.isEmpty()) previous = raw;
        }
        return new Content(List.copyOf(byCode.values()), h.code() < 0, skipped, ignored(all.get(h.row()), rows, h));
    }

    /** Titles only, never the content. */
    private static List<String> ignored(Row titles, List<Row> rows, Header h) {
        var out = new LinkedHashSet<String>();
        int width = rows.stream().mapToInt(Row::getCellCount).max().orElse(0);
        for (int i = 0; i < width; i++) {
            int column = i;
            if (h.fields().containsKey(i) || i == h.code() || i == h.sex() || i == h.birth() || rows.stream().allMatch(r -> text(r, column).isEmpty())) continue;
            String title = text(titles, i);
            out.add(title.isEmpty() ? "colonne " + (i + 1) + ", sans titre" : title);
        }
        return List.copyOf(out);
    }

    private static Entry entry(Row row, Header h) {
        var e = new Entry();
        h.fields().forEach((column, field) -> {
            String v = value(field, text(row, column));
            if (!v.isEmpty()) e.data.put(field, v);
        });
        if (h.sex() >= 0) sex(e, text(row, h.sex()));
        if (h.birth() >= 0) birth(e, text(row, h.birth()));
        else {
            // The coeliac register gives the age at diagnosis instead: the year of birth is exact to within a year.
            String year = e.data.getOrDefault("diagnosisYear", ""), age = e.data.getOrDefault("diagnosisAge", "");
            if (year.matches("(19|20)\\d\\d") && age.matches("\\d{1,2}")) e.birthYear = Integer.parseInt(year) - Integer.parseInt(age);
        }
        return e;
    }

    /** Text is kept as written, apart from the many ways to write "no", "not done" or "unknown". */
    private static String value(String field, String v) {
        String p = plain(v);
        if (noValue(v) || v.equals("-") && !field.startsWith("antiTnf")) return "";
        if (p.equals("nn") || p.equals("n n") || p.equals("no n") || p.equals("non") || p.equals("non.")) return "non";
        if (p.equals("oui") || p.equals("oui.")) return "oui";
        if (NOT_DONE.matcher(p).matches()) return "non fait";
        return p.matches("\\d+,\\d+") ? p.replace(',', '.') : v;
    }

    private static void sex(Entry e, String sex) {
        String s = plain(sex);
        if (!noValue(sex)) {
            if (s.startsWith("f")) e.sex = "F";
            else if (s.startsWith("h") || s.startsWith("m")) e.sex = "M";
            else note(e, "Sexe illisible : " + sex);
        }
    }

    private static void birth(Entry e, String birth) {
        if (!noValue(birth) && !birth.equals("-")) {
            // Only the year is kept from a full date.
            var m = FULL_DATE.matcher(birth);
            String year = m.matches() ? m.group(1) : birth;
            if (year.matches("(19|20)\\d\\d") && Integer.parseInt(year) <= Year.now().getValue()) e.birthYear = Integer.valueOf(year);
            else note(e, "Année de naissance à vérifier : " + birth);
        }
    }

    /** 4 becomes c4 or r4. Returns false if no code can be deduced. */
    private static boolean code(String prefix, String raw, String previous, String next, Entry e) {
        String s = plain(raw).replaceFirst("^" + prefix + "\\s*(?=\\d)", "");
        var m = Pattern.compile("0*([1-9]\\d{0,4})\\s*(bis)?").matcher(s);
        if (m.matches()) return set(e, prefix, m.group(1), m.group(2));
        // Codes with a remark, such as "1250, ancienne CI 50" or "748/752": the first number is the code.
        m = Pattern.compile("0*([1-9]\\d{0,4})\\D.*").matcher(s);
        if (m.matches()) {
            note(e, "Code dans le registre : " + raw);
            return set(e, prefix, m.group(1), null);
        }
        // No number: the code is known only if the row sits in a numbered sequence.
        if (previous.matches("\\d{1,5}")) {
            int guess = Integer.parseInt(previous) + 1;
            if (next.equals("" + (guess + 1)) || !next.matches("\\d{1,5}")) {
                note(e, "Code déduit de la position dans le registre" + (raw.isEmpty() ? "" : " (écrit « " + raw + " »)"));
                return set(e, prefix, "" + guess, null);
            }
        }
        return false;
    }

    private static boolean set(Entry e, String prefix, String number, String bis) {
        e.code = prefix + number + (bis == null ? "" : bis);
        return true;
    }

    /** The first row wins; a second one fills the gaps, and its different values are kept in a note. */
    private static void merge(Entry a, Entry b, int row, RegisterController.Register register) {
        var different = new ArrayList<String>();
        if (a.sex == null) a.sex = b.sex;
        else if (b.sex != null && !b.sex.equals(a.sex)) different.add("sexe : " + b.sex);
        if (a.birthYear == null) a.birthYear = b.birthYear;
        else if (b.birthYear != null && !b.birthYear.equals(a.birthYear)) different.add("année de naissance : " + b.birthYear);
        for (var f : register.fields()) {
            String v = b.data.get(f.id());
            String kept = v == null ? null : a.data.putIfAbsent(f.id(), v);
            if (kept != null && !plain(kept).equals(plain(v))) different.add(f.label() + " : " + v);
        }
        a.rows++;
        b.notes.forEach(n -> note(a, n));
        if (!different.isEmpty()) note(a, "Deuxième ligne du registre (" + row + "), valeurs différentes :\n- " + String.join("\n- ", different));
    }

    private static void note(Entry e, String text) {
        e.notes.add(text);
        e.toCheck = true;
    }

    private static boolean noValue(String v) {
        return v.isEmpty() || NO_VALUE.matcher(plain(v)).matches();
    }

    private static String text(Row row, int column) {
        Cell c = column < row.getCellCount() ? row.getCell(column) : null;
        if (c == null || c.getValue() == null || c.getType() == CellType.ERROR) return "";
        // Excel turned a typed "14.5" into the 14th of May, still shown as 14.5: read it as shown.
        if (c.getType() == CellType.NUMBER && "d.m".equals(c.getDataFormatString())) return c.asDate().getDayOfMonth() + "." + c.asDate().getMonthValue();
        if (c.getType() == CellType.NUMBER)
            return isDate(c) ? c.asDate().format(DAY) : c.asNumber().stripTrailingZeros().toPlainString();
        return c.getText().strip();
    }

    private static boolean isDate(Cell c) {
        Integer id = c.getDataFormatId();
        if (id != null && id >= 14 && id <= 17 || id != null && id == 22) return true;
        String f = c.getDataFormatString();
        return f != null && f.replaceAll("\\[[^\\]]*\\]|\"[^\"]*\"", "").toLowerCase(Locale.ROOT).matches(".*(yy|mmm|d/m|m/d).*");
    }

    /** Lower case, without accents or repeated spaces: for comparing and searching. */
    static String plain(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[\\s\\u00a0]+", " ").strip();
    }
}
