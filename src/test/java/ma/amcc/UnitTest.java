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
