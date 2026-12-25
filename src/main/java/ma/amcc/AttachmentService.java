package ma.amcc;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Stores files in the database after removing metadata. Original file names are never kept: they often hold patient names. */
@Service
class AttachmentService {
    private static final int MAX_FILES = 10;
    private static final long MAX_PIXELS = 40_000_000;

    record Data(String contentType, byte[] data) {}

    private final JdbcClient db;
    private final CaseService cases;
    private final Audit audit;

    AttachmentService(JdbcClient db, CaseService cases, Audit audit) {
        this.db = db;
        this.cases = cases;
        this.audit = audit;
    }

    void add(User user, UUID caseId, byte[] raw) {
        var c = cases.load(user, caseId);
        cases.requireOwner(user, c, "DRAFT", "MORE_INFO");
        if (db.sql("select count(*) from attachments where case_id=?").param(caseId).query(Integer.class).single() >= MAX_FILES)
            throw ApiException.bad("Un dossier peut contenir au maximum " + MAX_FILES + " fichiers.");
        var clean = clean(raw);
        db.sql("insert into attachments(id, case_id, content_type, size, data) values (?, ?, ?, ?, ?)")
                .params(UUID.randomUUID(), caseId, clean.contentType(), clean.data().length, clean.data()).update();
        audit.log(user.id(), "FILE_ADDED", caseId, c.code());
    }

    Data get(User user, UUID caseId, UUID fileId) {
        var c = cases.load(user, caseId);
        var file = db.sql("select content_type, data from attachments where id=? and case_id=?").params(fileId, caseId)
                .query((rs, n) -> new Data(rs.getString(1), rs.getBytes(2))).optional().orElseThrow(ApiException::notFound);
        audit.log(user.id(), "FILE_VIEWED", caseId, c.code());
        return file;
    }

    void delete(User user, UUID caseId, UUID fileId) {
        var c = cases.load(user, caseId);
        cases.requireOwner(user, c, "DRAFT", "MORE_INFO");
        db.sql("delete from attachments where id=? and case_id=?").params(fileId, caseId).update();
        audit.log(user.id(), "FILE_DELETED", caseId, c.code());
    }

    /** The type is decided from the content, never from what the browser claims. */
    static Data clean(byte[] raw) {
        try {
            if (raw.length > 4 && raw[0] == '%' && raw[1] == 'P' && raw[2] == 'D' && raw[3] == 'F') return pdf(raw);
            return image(raw);
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException a) throw a;
            throw ApiException.bad("Fichier illisible. Formats acceptés : JPEG, PNG et PDF non protégé.");
        }
    }

    private static Data pdf(byte[] raw) throws IOException {
        try (PDDocument doc = Loader.loadPDF(raw)) {
            if (doc.isEncrypted()) throw ApiException.bad("Ce PDF est protégé par un mot de passe.");
            doc.setDocumentInformation(new PDDocumentInformation());
            var catalog = doc.getDocumentCatalog();
            catalog.setMetadata(null);
            // Drop scripts, automatic actions and embedded files.
            for (String key : new String[] {"OpenAction", "AA", "Names", "AF"}) catalog.getCOSObject().removeItem(COSName.getPDFName(key));
            for (var page : doc.getPages()) {
                page.setMetadata(null);
                page.getCOSObject().removeItem(COSName.AA);
            }
            var out = new ByteArrayOutputStream();
            doc.save(out);
            return new Data("application/pdf", out.toByteArray());
        }
    }

    /** Re-encoding the pixels drops EXIF, GPS and any other embedded data. */
    private static Data image(byte[] raw) throws IOException {
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(raw))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("unknown format");
            var reader = readers.next();
            try {
                String format = reader.getFormatName().toLowerCase();
                if (!format.equals("jpeg") && !format.equals("png")) throw new IOException("unsupported format");
                reader.setInput(in, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS)
                    throw ApiException.bad("Image trop grande (40 mégapixels maximum).");
                var source = reader.read(0);
                boolean png = format.equals("png");
                var copy = new BufferedImage(source.getWidth(), source.getHeight(),
                        png ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
                var g = copy.createGraphics();
                g.drawImage(source, 0, 0, png ? null : Color.WHITE, null);
                g.dispose();
                var out = new ByteArrayOutputStream();
                if (!ImageIO.write(copy, png ? "png" : "jpeg", out)) throw new IOException("cannot encode");
                return new Data(png ? "image/png" : "image/jpeg", out.toByteArray());
            } finally {
                reader.dispose();
            }
        }
    }
}
