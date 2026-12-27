package ma.amcc;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Who is told about a case, and how. The specialist gets a phone notification, and the summary email (DigestJob)
 * covers the rest. Colleagues get a phone notification, or an immediate email if none of their devices can receive it.
 */
@Service
class Notifier {
    private final JdbcClient db;
    private final PushService push;
    private final MailService mail;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    Notifier(JdbcClient db, PushService push, MailService mail) {
        this.db = db;
        this.push = push;
        this.mail = mail;
    }

    void owner(CaseService.Row c, String title, String sentence) {
        String text = sentence.formatted(c.code());
        executor.submit(() -> {
            if (!push.send(c.ownerId(), title, text, "/dossiers/" + c.id(), c.id()))
                mail.caseEvent(c.ownerEmail(), "AMCC : " + title.toLowerCase(), text, c.id());
        });
    }

    void specialist(CaseService.Row c, String title, String sentence) {
        String full = (c.priority().equals("HIGH") ? "[Prioritaire] " : "") + title, text = sentence.formatted(c.code());
        db.sql("select id from users where role='ADMIN' and status='ACTIVE'").query(UUID.class).list()
                .forEach(id -> executor.submit(() -> push.send(id, full, text, "/dossiers/" + c.id(), c.id())));
    }
}
