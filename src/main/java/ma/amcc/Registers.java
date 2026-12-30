package ma.amcc;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.dhatim.fastexcel.reader.Cell;
import org.dhatim.fastexcel.reader.CellType;
import org.dhatim.fastexcel.reader.ReadableWorkbook;
import org.dhatim.fastexcel.reader.ReadingOptions;
import org.dhatim.fastexcel.reader.Row;

/** Reads the Crohn and RCH registers (.xlsx). Text is kept as written; only the code, sex and year of birth are interpreted. */
final class Registers {
    static final class Patient {
        String code, sex;
        Integer birthYear;
        final Map<String, String> data = new HashMap<>();
        /** What a person should look at: a corrected code, an unreadable value, or a second row that differs. */
        final List<String> notes = new ArrayList<>();
        boolean toCheck;
        int rows = 1;
    }
    record Skipped(int row, String code, String reason) {}
    record Register(String disease, List<Patient> patients, List<Skipped> skipped) {}

    private static final Pattern NO_VALUE = Pattern.compile("nd|nm|np|\\?+|non ment\\w*|non precise?e?|non dispo\\w*|(pas (de )?|sans )fiche(/numero.*)?");
    private static final Pattern FULL_DATE = Pattern.compile("\\d{1,2}[/.-]\\d{1,2}[/.-](\\d{4})");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private Registers() {}

    static Register read(byte[] file) {
        try (var book = new ReadableWorkbook(new ByteArrayInputStream(file), new ReadingOptions(true, true))) {
            for (var sheet : book.getSheets().toList()) {
                var rows = sheet.read();
                if (rows.isEmpty()) continue;
                if (text(rows.get(0), 0).equals("Code")) return merged(rows);
                for (var e : PatientForm.HEADERS.entrySet())
                    if (matches(rows.get(0), e.getValue())) return read(e.getKey(), rows.subList(1, rows.size()));
            }
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw ApiException.bad("Ce fichier n'est pas un classeur Excel (.xlsx) lisible.");
        }
        throw ApiException.bad("Registre non reconnu : les titres des colonnes ne correspondent ni au registre Crohn ni au registre RCH.");
    }

    private static boolean matches(Row row, List<String> expected) {
        for (int i = 0; i < expected.size(); i++) if (!plain(text(row, i)).equals(expected.get(i))) return false;
        return true;
    }

    private static Register read(String disease, List<Row> rows) {
        var byCode = new LinkedHashMap<String, Patient>();
        var skipped = new ArrayList<Skipped>();
        String previous = "";
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            String raw = text(row, 0);
            var p = patient(disease, row);
            boolean empty = p.sex == null && p.birthYear == null && p.data.isEmpty();
            if (empty) {
                if (!raw.isEmpty()) skipped.add(new Skipped(row.getRowNum(), raw, "ligne vide"));
            } else if (!code(disease, raw, previous, i + 1 < rows.size() ? text(rows.get(i + 1), 0) : "", p)) {
                skipped.add(new Skipped(row.getRowNum(), raw, "code illisible"));
            } else {
                var first = byCode.putIfAbsent(p.code, p);
                if (first != null) merge(first, p, row.getRowNum());
            }
            if (!raw.isEmpty()) previous = raw;
        }
        return new Register(disease, List.copyOf(byCode.values()), skipped);
    }

    /** The single file holding both registers: codes already have their prefix and the titles are the labels of PatientForm, in any order. */
    private static Register merged(List<Row> rows) {
        var labels = new HashMap<String, String>();
        PatientForm.FIELDS.values().forEach(f -> labels.put(f.label(), f.key()));
        var titles = new ArrayList<String>();
        for (int i = 0; i < rows.get(0).getCellCount(); i++) {
            String title = text(rows.get(0), i);
            if (!title.isEmpty() && !labels.containsKey(title) && !List.of("Code", "Maladie", "Sexe", "Année de naissance", "À vérifier", "Remarques").contains(title))
                throw ApiException.bad("Colonne inconnue : « " + title + " ».");
            titles.add(title);
        }
        var byCode = new LinkedHashMap<String, Patient>();
        var skipped = new ArrayList<Skipped>();
        for (var row : rows.subList(1, rows.size())) {
            var p = new Patient();
            String code = text(row, 0).toLowerCase(Locale.ROOT).replace(" ", "");
            for (int i = 1; i < titles.size(); i++) {
                String v = text(row, i);
                if (v.isEmpty()) continue;
                switch (titles.get(i)) {
                    case "Maladie", "" -> { } // the prefix of the code gives the disease
                    case "Sexe" -> sex(p, v);
                    case "Année de naissance" -> birth(p, v);
                    case "À vérifier" -> p.toCheck |= plain(v).equals("oui");
                    case "Remarques" -> p.notes.add(0, v);
                    default -> p.data.put(labels.get(titles.get(i)), v);
                }
            }
            if (code.isEmpty() && p.sex == null && p.birthYear == null && p.data.isEmpty()) continue;
            if (!code.matches("[cr][1-9]\\d{0,4}(bis)?")) skipped.add(new Skipped(row.getRowNum(), code, "code illisible"));
            else if (byCode.containsKey(code)) skipped.add(new Skipped(row.getRowNum(), code, "code en double"));
            else {
                p.code = code;
                byCode.put(code, p);
            }
        }
        return new Register("ALL", List.copyOf(byCode.values()), skipped);
    }

    private static Patient patient(String disease, Row row) {
        var p = new Patient();
        for (var f : PatientForm.FIELDS.values()) {
            String v = f.column(disease) < 0 ? "" : text(row, f.column(disease));
            if (!noValue(v)) p.data.put(f.key(), v);
        }
        sex(p, text(row, PatientForm.sexColumn(disease)));
        birth(p, text(row, PatientForm.birthColumn(disease)));
        return p;
    }

    private static void sex(Patient p, String sex) {
        String s = plain(sex);
        if (!noValue(sex)) {
            if (s.startsWith("f")) p.sex = "F";
            else if (s.startsWith("h") || s.startsWith("m")) p.sex = "M";
            else note(p, "Sexe illisible : " + sex);
        }
    }

    private static void birth(Patient p, String birth) {
        if (!noValue(birth) && !birth.equals("-")) {
            // Only the year is kept from a full date.
            var m = FULL_DATE.matcher(birth);
            String year = m.matches() ? m.group(1) : birth;
            if (year.matches("(19|20)\\d\\d") && Integer.parseInt(year) <= Year.now().getValue()) p.birthYear = Integer.valueOf(year);
            else note(p, "Année de naissance à vérifier : " + birth);
        }
    }

    /** 4 becomes c4 or r4. Returns false if no code can be deduced. */
    private static boolean code(String disease, String raw, String previous, String next, Patient p) {
        String prefix = disease.equals("CROHN") ? "c" : "r", s = plain(raw);
        var m = Pattern.compile("(\\d{1,5})\\s*(bis)?").matcher(s);
        if (m.matches()) return set(p, prefix, m.group(1), m.group(2));
        // Codes with a remark, such as "1250, ancienne CI 50" or "748/752": the first number is the code.
        m = Pattern.compile("(\\d{1,5})\\D.*").matcher(s);
        if (m.matches()) {
            note(p, "Code dans le registre : " + raw);
            return set(p, prefix, m.group(1), null);
        }
        // No number: the code is known only if the row sits in a numbered sequence.
        if (previous.matches("\\d{1,5}")) {
            int guess = Integer.parseInt(previous) + 1;
            if (next.equals("" + (guess + 1)) || !next.matches("\\d{1,5}")) {
                note(p, "Code déduit de la position dans le registre" + (raw.isEmpty() ? "" : " (écrit « " + raw + " »)"));
                return set(p, prefix, "" + guess, null);
            }
        }
        return false;
    }

    private static boolean set(Patient p, String prefix, String number, String bis) {
        p.code = prefix + Integer.parseInt(number) + (bis == null ? "" : bis);
        return true;
    }

    /** The first row wins; a second one fills the gaps, and its different values are kept in a note. */
    private static void merge(Patient a, Patient b, int row) {
        var different = new ArrayList<String>();
        if (a.sex == null) a.sex = b.sex;
        else if (b.sex != null && !b.sex.equals(a.sex)) different.add("sexe : " + b.sex);
        if (a.birthYear == null) a.birthYear = b.birthYear;
        else if (b.birthYear != null && !b.birthYear.equals(a.birthYear)) different.add("année de naissance : " + b.birthYear);
        for (var section : PatientForm.SECTIONS) for (var f : section.fields()) {
            String v = b.data.get(f.key());
            String kept = v == null ? null : a.data.putIfAbsent(f.key(), v);
            if (kept != null && !plain(kept).equals(plain(v))) different.add(f.label() + " : " + v);
        }
        a.rows++;
        b.notes.forEach(n -> note(a, n));
        if (!different.isEmpty()) note(a, "Deuxième ligne du registre (" + row + "), valeurs différentes :\n- " + String.join("\n- ", different));
    }

    private static void note(Patient p, String text) {
        p.notes.add(text);
        p.toCheck = true;
    }

    private static boolean noValue(String v) {
        return v.isEmpty() || NO_VALUE.matcher(plain(v)).matches();
    }

    static String text(Row row, int column) {
        Cell c = column < row.getCellCount() ? row.getCell(column) : null;
        if (c == null || c.getValue() == null || c.getType() == CellType.ERROR) return "";
        if (c.getType() == CellType.NUMBER) {
            if (isDate(c)) {
                LocalDateTime d = c.asDate();
                return d.format(DAY);
            }
            return c.asNumber().stripTrailingZeros().toPlainString();
        }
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
