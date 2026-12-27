package ma.amcc;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Finds likely identifying details in free text: emails, phone numbers, Moroccan ID card numbers, birth dates, titled names.
 * This is a safety net, not a guarantee: a bare name in a sentence is not detected.
 */
final class Identifiers {
    private static final List<Pattern> PATTERNS = List.of(
            Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.-]+"),
            Pattern.compile("(?<!\\d)(?:\\+212|00212|0)[ .-]?[5-8](?:[ .-]?\\d){8}(?!\\d)"),
            Pattern.compile("\\b[A-Z]{1,2}\\d{5,6}\\b"),
            Pattern.compile("(?iu)\\bn[ée]+(?:\\(e\\))?\\s+le\\s+\\d{1,2}[ /.-][\\p{L}\\d]+[ /.-]\\d{2,4}"),
            Pattern.compile("\\b(?:M\\.|Mr|Mme|Mlle|Monsieur|Madame)\\h+\\p{Lu}[\\p{L}'-]+(?:\\h+\\p{Lu}[\\p{L}'-]+)?"));

    private Identifiers() {}

    static List<String> find(String text) {
        var found = new LinkedHashSet<String>();
        for (var p : PATTERNS) p.matcher(text).results().forEach(m -> found.add(m.group()));
        return List.copyOf(found);
    }

    static String redact(String text) {
        for (var p : PATTERNS) text = p.matcher(text).replaceAll("[masqué]");
        return text;
    }
}
