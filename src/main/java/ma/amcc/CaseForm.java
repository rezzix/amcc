package ma.amcc;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Single definition of the clinical form, used by the web page, validation and the AI prompt. */
final class CaseForm {
    /** type: text, textarea or checks (selected options joined with "; "). */
    record Field(String key, String label, String type, String hint, List<String> options, boolean required) {}
    record Section(String title, List<Field> fields) {}

    private CaseForm() {}

    static final List<Section> SECTIONS = List.of(
            new Section("Symptômes et signes d'alerte", List.of(
                    new Field("symptoms", "Symptômes", "textarea",
                            "Douleur (siège, type), pyrosis, nausées, ballonnements, nombre de selles par jour…", List.of(), true),
                    text("duration", "Durée et évolution", "Ex. : 3 mois, aggravation progressive"),
                    // Older cases hold free text under this key; it is kept and still displayed.
                    checks("transit", "Troubles du transit", "Diarrhée", "Constipation", "Alternance diarrhée-constipation",
                            "Selles impérieuses", "Glaires", "Selles grasses", "Faux besoins", "Incontinence fécale", "Arrêt des matières et des gaz"),
                    checks("redFlags", "Signes d'alerte", "Amaigrissement", "Rectorragies", "Méléna",
                            "Hématémèse", "Dysphagie", "Ictère", "Fièvre", "Vomissements persistants", "Masse abdominale",
                            "Symptômes nocturnes", "Anémie"),
                    area("exam", "Examen clinique", "Poids, IMC, palpation, toucher rectal…"))),
            new Section("Antécédents et traitements", List.of(
                    area("history", "Antécédents médicaux et chirurgicaux", ""),
                    area("familyHistory", "Antécédents familiaux", "Cancer digestif, MICI, maladie cœliaque…"),
                    area("treatments", "Traitements en cours", "Molécule, dose, durée ; AINS, IPP, anticoagulants…"),
                    text("allergies", "Allergies", ""),
                    text("lifestyle", "Alcool et tabac", ""))),
            new Section("Biologie", List.of(
                    text("bloodCount", "NFS", "Hb, VGM, leucocytes, plaquettes"),
                    text("liver", "Bilan hépatique", "ASAT, ALAT, GGT, PAL, bilirubine, TP"),
                    text("lipase", "Lipase", ""),
                    text("crp", "CRP", ""),
                    text("ferritin", "Ferritine et bilan martial", ""),
                    text("hepatitis", "Sérologies hépatites", "Ag HBs, Ac anti-HBc, Ac anti-VHC…"),
                    text("hpylori", "Helicobacter pylori", "Test, résultat, traitement reçu"),
                    text("calprotectin", "Calprotectine fécale", ""),
                    area("otherLabs", "Autres examens biologiques", ""))),
            new Section("Endoscopie et imagerie", List.of(
                    area("gastroscopy", "Gastroscopie", ""),
                    area("colonoscopy", "Coloscopie", "Qualité de la préparation, étendue, lésions"),
                    area("pathology", "Anatomopathologie", ""),
                    area("ultrasound", "Échographie", ""),
                    area("ctMri", "TDM et IRM", ""),
                    area("otherImaging", "Autres examens", ""))));

    static final Map<String, Field> FIELDS = SECTIONS.stream().flatMap(s -> s.fields().stream())
            .collect(Collectors.toMap(Field::key, f -> f));

    private static Field text(String key, String label, String hint) {
        return new Field(key, label, "text", hint, List.of(), false);
    }

    private static Field area(String key, String label, String hint) {
        return new Field(key, label, "textarea", hint, List.of(), false);
    }

    private static Field checks(String key, String label, String... options) {
        return new Field(key, label, "checks", "", List.of(options), false);
    }
}
