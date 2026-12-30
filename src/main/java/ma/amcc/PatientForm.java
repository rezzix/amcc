package ma.amcc;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The disease registers, the fields of a patient record, and the column each one comes from in the two registers (-1: not in that register). */
final class PatientForm {
    record Field(String key, String label, int crohn, int rch) {
        int column(String disease) {
            return disease.equals("CROHN") ? crohn : rch;
        }

        boolean appliesTo(String disease) {
            return switch (disease) {
                case "CROHN" -> crohn >= 0;
                case "RCH" -> rch >= 0;
                case "CI" -> crohn >= 0 || rch >= 0; // may turn out to be either
                default -> !IBD_ONLY.contains(key);
            };
        }
    }
    record Register(String disease, String prefix) {}
    record Section(String title, List<Field> fields) {}

    private PatientForm() {}

    static final List<Register> REGISTERS = List.of(new Register("CROHN", "c"), new Register("RCH", "r"), new Register("CI", "ci"),
            new Register("COELIAC", "mc"), new Register("PLUMMER_VINSON", "pv"), new Register("MEGAESOPHAGUS", "mo"),
            new Register("STENOSIS", "s"), new Register("ENDOSCOPY", "ei"), new Register("OTHER", "d"));
    /** A patient's code: the prefix of the register, then a number. */
    static final String CODE = "(c|r|ci|mc|pv|mo|s|ei|d)[1-9]\\d{0,4}(bis)?";

    private static final Set<String> IBD_ONLY = Set.of("phenotype", "montreal", "cdai", "mayoClinical", "perianal", "calprotectinAfter", "antiTnfLevel",
            "antiTnfAntibodies", "cdeis", "rutgeerts", "mayoEndoscopic", "flareTreatment", "digestiveCancer", "dpk", "cag", "otherTreatment");

    static String disease(String code) {
        String prefix = code.replaceAll("\\d.*", "");
        return REGISTERS.stream().filter(r -> r.prefix().equals(prefix)).findFirst().orElseThrow().disease();
    }

    static final List<Section> SECTIONS = List.of(
            section("Profil", f("profession", "Profession", 2, 1), f("coverage", "Couverture sociale", 4, 4),
                    f("city", "Ville", 5, 3), f("smoking", "Tabac", 8, 8)),
            section("Antécédents", f("appendectomy", "Appendicectomie", 9, 9), f("familyIbd", "Familiaux : MICI", 10, 10),
                    f("familyCancer", "Familiaux : cancer", 11, -1), f("personalCancer", "Personnels : cancer", 12, -1),
                    f("digestiveCancer", "Cancer digestif", -1, 11), f("otherHistory", "Autres antécédents", 13, 12)),
            section("Maladie", f("diagnosis", "Diagnostic", -1, -1), f("symptomYear", "Début des symptômes", 6, 6), f("diagnosisYear", "Année du diagnostic", 7, 7),
                    f("location", "Localisation", 16, 15), f("phenotype", "Phénotype", 17, -1), f("montreal", "Classification de Montréal", 18, -1),
                    f("cdai", "CDAI", 15, -1), f("mayoClinical", "Mayo clinique", -1, 14),
                    f("extraintestinal", "Manifestations extradigestives", 14, 13), f("perianal", "MAP (Cardiff)", 31, -1)),
            section("Biologie", f("hb", "Hb initiale", 19, 19), f("ferritin", "Ferritine initiale", 20, -1), f("crp", "CRP initiale", 21, 18),
                    f("albumin", "Albumine initiale", 22, 20), f("calprotectin", "Calprotectine initiale", 39, 17),
                    f("calprotectinAfter", "Calprotectine après traitement", 40, -1), f("serology", "Profil sérologique", -1, 16),
                    f("antiTnfLevel", "Taux résiduel anti-TNF", 37, -1), f("antiTnfAntibodies", "Anticorps anti-TNF", 38, -1)),
            section("Endoscopie, histologie et imagerie", f("colonoscopy", "Endoscopie basse initiale", 23, 21), f("cdeis", "CDEIS", 24, -1),
                    f("rutgeerts", "Rutgeerts", 25, -1), f("mayoEndoscopic", "Mayo endoscopique", -1, 22), f("pathology", "Anatomopathologie", 26, 23),
                    f("gastroscopy", "FOGD", 27, -1), f("gastroscopyPathology", "Anatomopathologie (FOGD)", 28, -1),
                    f("enteroCt", "Entéroscanner", 29, -1), f("pelvicMri", "IRM pelvienne", 30, -1)),
            section("Traitements et chirurgie", f("flareTreatment", "Traitement de poussée", 32, 25), f("maintenance", "Traitement de fond", 33, 24),
                    f("sideEffects", "Effets secondaires", 34, 26), f("surgeryYear", "Année de chirurgie", 35, -1), f("surgery", "Chirurgie", 36, 27)),
            section("Évolution", f("evolution", "Évolution", 41, 30), f("followUp", "Suivi", -1, 28), f("dpk", "DPK", -1, 29),
                    f("complications", "Complications", 42, 31), f("degeneration", "Dégénérescence", 44, 32), f("cag", "CAG", 43, -1),
                    f("other", "Autres", 45, 33), f("otherTreatment", "Autre remarque", -1, 35)));

    static final Map<String, Field> FIELDS = SECTIONS.stream().flatMap(s -> s.fields().stream()).collect(Collectors.toMap(Field::key, x -> x));

    /** Expected titles of the columns, used to recognise a register and refuse a file whose columns were moved. Simplified by Registers.plain. */
    static final Map<String, List<String>> HEADERS = Map.of(
            "CROHN", headers("num de crohn|sexe|profession|annee de naissance|couverture sociale|ville de residence|annee debut sympt|annee diagnostic|tabac"
                    + "|appendicectomie|atcd f mici|atcd f kc|atcd p kc|autres atcd|manif extradig|cdai|localisation|phenotype|class montreal|hb initiale"
                    + "|ferritine initiale|crp initiale|alb initiale|colo initiale|cdeis|rutgerts|anapath|fogd|anapath|enteroscanner|irm pelvienne"
                    + "|map (cardiff)|ttt de poussee|ttt de fond|effets secondaires|annee chirurgie|type chirurgie|taux residuel antitnf|anticorps antitnf"
                    + "|calprotectine initiale|calprotectine post trt|evolution ss trt|complications|cag|degenerescence|autres"),
            "RCH", headers("num_crohn|profession|sexe|ville|couverture|date de naissance|debut de sympt|annee de dc|tabac|appendicectomie|atcd fam"
                    + "|cancer digestif|autres atcd|manif extradig|mayo clinique|localisation|profil serologique|calprotectine|crp|hb|alb|endoscopie"
                    + "|mayo endoscopique|anapath|traitement de fond|traitement de pousssee|effets secondaire|chirurgie||dpk|evolution|complications|degenerescence"));

    static int sexColumn(String disease) {
        return disease.equals("CROHN") ? 1 : 2;
    }

    static int birthColumn(String disease) {
        return disease.equals("CROHN") ? 3 : 5;
    }

    private static List<String> headers(String s) {
        return Arrays.asList(s.split("\\|"));
    }

    private static Section section(String title, Field... fields) {
        return new Section(title, List.of(fields));
    }

    private static Field f(String key, String label, int crohn, int rch) {
        return new Field(key, label, crohn, rch);
    }
}
