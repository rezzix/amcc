package ma.amcc;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;

/** Emails never contain clinical details, only the case code and a link. */
@Service
class MailService {
    private static final Logger log = LoggerFactory.getLogger(MailService.class);
    private final JavaMailSender sender;
    private final AppProps props;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory());

    MailService(JavaMailSender sender, AppProps props) {
        this.sender = sender;
        this.props = props;
        if (!"log".equals(props.mailMode()) && (props.mailFrom() == null || props.mailFrom().isBlank()))
            throw new IllegalStateException("MAIL_FROM is required when MAIL_MODE=smtp");
    }

    void send(String to, String subject, String body) {
        if ("log".equals(props.mailMode())) {
            log.info("EMAIL (not sent, MAIL_MODE=log) to={} subject={}\n{}", to, subject, body);
            return;
        }
        executor.submit(() -> {
            try {
                var m = new SimpleMailMessage();
                m.setFrom(props.mailFrom());
                m.setTo(to);
                m.setSubject(subject);
                m.setText(body);
                sender.send(m);
            } catch (Exception e) {
                // The body can hold a secret link, so only the subject is logged.
                log.error("Email '{}' could not be sent: {}", subject, e.getMessage());
            }
        });
    }

    void caseEvent(String to, String subject, String sentence, java.util.UUID caseId) {
        send(to, subject, "Bonjour,\n\n" + sentence + "\n\n" + props.baseUrl() + "/dossiers/" + caseId
                + "\n\nPour protéger les patients, aucun détail clinique ne figure dans cet e-mail.\n\nAMCC");
    }
}
