package ma.amcc;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;

class UnitTest {
    /** The worked example in RFC 8291, appendix A. */
    @Test
    void notificationEncryptionMatchesRfc8291() throws Exception {
        var d = WebPush.UNB64;
        var secret = java.security.KeyFactory.getInstance("EC").generatePrivate(new java.security.spec.ECPrivateKeySpec(
                new java.math.BigInteger(1, d.decode("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")), WebPush.curve()));
        var oneTime = new java.security.KeyPair(WebPush.decode(d.decode(
                "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")), secret);
        byte[] out = WebPush.encrypt("When I grow up, I want to be a watermelon".getBytes(),
                d.decode("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"),
                d.decode("BTBZMqHH6r4Tts7J_aSIgg"), oneTime, d.decode("DGv6ra1nlYgDCS1FRnbzlw"));
        assertEquals("DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_"
                + "yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN", WebPush.B64.encodeToString(out));
    }

    @Test
    void summaryScheduleFindsTheLastDueTime() {
        var daily = new DigestJob.Schedule("DAILY", 1, "18:00");
        var weekly = new DigestJob.Schedule("WEEKLY", 6, "18:00");
        // 2026-12-27 is a Sunday, 2026-12-26 a Saturday.
        assertEquals(at(26, 18), DigestJob.lastDue(at(27, 17), daily));
        assertEquals(at(27, 18), DigestJob.lastDue(at(27, 18), daily));
        assertEquals(at(26, 18), DigestJob.lastDue(at(27, 17), weekly));
        assertEquals(at(19, 18), DigestJob.lastDue(at(26, 17), weekly));
        assertEquals(at(26, 18), DigestJob.lastDue(at(26, 19), weekly));
    }

    private static java.time.ZonedDateTime at(int day, int hour) {
        return java.time.ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, DigestJob.ZONE);
    }

    @Test
    void totpMatchesRfc6238Vectors() {
        String secret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"; // "12345678901234567890"
        assertEquals("287082", Totp.code(secret, 59 / 30));
        assertEquals("081804", Totp.code(secret, 1111111109L / 30));
        assertEquals(1111111109L / 30, Totp.match(secret, "081804", 1111111109L + 30));
        assertEquals(-1, Totp.match(secret, "081804", 1111111109L + 90));
    }

    @Test
    void findsIdentifiersButNotClinicalValues() {
        assertEquals(5, Identifiers.find("Mme Alaoui, née le 12/03/1980, tel 06 12 34 56 78, CIN AB123456, a@b.ma").size());
        assertEquals(List.of(), Identifiers.find("Hb 9,8 g/dL, ALAT 120 UI/L, plaquettes 150000, coloscopie le 12/03/2026, vitamine B12 basse"));
        assertEquals(List.of("Mme Exemple"), Identifiers.find("IPP, Mme Exemple\nHb 10"), "a name stops at the end of its line");
        assertFalse(Identifiers.redact("Contact : a@b.ma").contains("a@b.ma"));
    }

    @Test
    void imageMetadataIsRemoved() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        byte[] jpeg = out.toByteArray();
        // Insert a comment segment (FF FE) right after the start marker.
        byte[] secret = "PATIENT-NAME".getBytes();
        var tagged = new ByteArrayOutputStream();
        tagged.write(jpeg, 0, 2);
        tagged.write(new byte[] {(byte) 0xFF, (byte) 0xFE, 0, (byte) (secret.length + 2)});
        tagged.write(secret);
        tagged.write(jpeg, 2, jpeg.length - 2);
        assertTrue(ascii(tagged.toByteArray()).contains("PATIENT-NAME"));
        var clean = AttachmentService.clean(tagged.toByteArray());
        assertEquals("image/jpeg", clean.contentType());
        assertFalse(ascii(clean.data()).contains("PATIENT-NAME"));
    }

    @Test
    void pdfMetadataIsRemoved() throws Exception {
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.getDocumentInformation().setAuthor("PATIENT-NAME");
            doc.save(out);
        }
        try (var doc = Loader.loadPDF(AttachmentService.clean(out.toByteArray()).data())) {
            assertNull(doc.getDocumentInformation().getAuthor());
            assertEquals(1, doc.getNumberOfPages());
        }
    }

    @Test
    void otherFilesAreRejected() {
        assertThrows(ApiException.class, () -> AttachmentService.clean("<html><script>".getBytes()));
        assertThrows(ApiException.class, () -> AttachmentService.clean("%PDF-broken".getBytes()));
    }

    private static String ascii(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }
}
