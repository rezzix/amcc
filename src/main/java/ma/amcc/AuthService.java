package ma.amcc;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class AuthService {
    private static final int MAX_FAILURES = 5;

    record Account(UUID id, String email, String displayName, String role, String status, String passwordHash,
                   int sessionVersion, String totpSecret, boolean totpEnabled, long totpLastStep,
                   OffsetDateTime lockedUntil) {}

    /** status: OK, TOTP_REQUIRED or TOTP_SETUP. */
    record LoginResult(String status, User user, String secret, String uri,
                       @com.fasterxml.jackson.annotation.JsonIgnore int sessionVersion) {}

    private final JdbcClient db;
    private final PasswordEncoder encoder;
    private final MailService mail;
    private final Audit audit;
    private final AppProps props;
    private final String dummyHash;

    AuthService(JdbcClient db, PasswordEncoder encoder, MailService mail, Audit audit, AppProps props) {
        this.db = db;
        this.encoder = encoder;
        this.mail = mail;
        this.audit = audit;
        this.props = props;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
    }

    /** First start: creates the specialist's account and emails the activation link. */
    @EventListener(ApplicationReadyEvent.class)
    void createFirstAdmin() {
        if (props.adminEmail() == null || props.adminEmail().isBlank()) return;
        if (db.sql("select count(*) from users where role='ADMIN'").query(Integer.class).single() > 0) return;
        invite(props.adminEmail(), "Spécialiste", "ADMIN");
    }

    LoginResult login(String email, String password, String code) {
        var a = find(email);
        // Always run one hash comparison, so response time does not reveal which emails exist.
        boolean valid = encoder.matches(password, a == null || a.passwordHash() == null ? dummyHash : a.passwordHash());
        if (a != null && a.lockedUntil() != null && a.lockedUntil().isAfter(OffsetDateTime.now()))
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "Trop de tentatives. Réessayez dans 15 minutes.");
        if (a == null || !valid || !"ACTIVE".equals(a.status())) {
            if (a != null) fail(a);
            throw new ApiException(HttpStatus.UNAUTHORIZED, "E-mail ou mot de passe incorrect.");
        }
        if (props.adminTotp() && "ADMIN".equals(a.role())) {
            String secret = a.totpSecret();
            if (secret == null) {
                secret = Totp.newSecret();
                db.sql("update users set totp_secret=? where id=?").params(secret, a.id()).update();
            }
            if (code == null || code.isBlank()) {
                return a.totpEnabled() ? new LoginResult("TOTP_REQUIRED", null, null, null, 0)
                        : new LoginResult("TOTP_SETUP", null, secret, Totp.uri(secret, a.email()), 0);
            }
            long step = Totp.match(secret, code.replace(" ", ""), Instant.now().getEpochSecond());
            // The conditional update makes each code usable only once.
            if (step < 0 || db.sql("update users set totp_enabled=true, totp_last_step=? where id=? and totp_last_step<?")
                    .params(step, a.id(), step).update() == 0) {
                fail(a);
                throw new ApiException(HttpStatus.UNAUTHORIZED, "Code de vérification incorrect ou déjà utilisé.");
            }
        }
        db.sql("update users set failed_logins=0, locked_until=null where id=?").param(a.id()).update();
        audit.log(a.id(), "LOGIN", null, null);
        return new LoginResult("OK", new User(a.id(), a.email(), a.displayName(), a.role()), null, null, a.sessionVersion());
    }

    private void fail(Account a) {
        db.sql("""
                update users set failed_logins = case when failed_logins + 1 >= :max then 0 else failed_logins + 1 end,
                  locked_until = case when failed_logins + 1 >= :max then datetime('now', '+15 minutes') else locked_until end
                where id = :id""").param("max", MAX_FAILURES).param("id", a.id()).update();
        audit.log(a.id(), "LOGIN_FAILED", null, null);
    }

    /** Creates the account if needed and sends a new activation link. */
    @Transactional
    public void invite(String rawEmail, String displayName, String role) {
        String email = normalize(rawEmail);
        db.sql("insert into users(id, email, display_name, role) values (?, ?, ?, ?) on conflict (email) do nothing")
                .params(UUID.randomUUID(), email, displayName.strip(), role).update();
        var a = find(email);
        if (!"INVITED".equals(a.status())) throw ApiException.conflict("Un compte existe déjà pour cette adresse.");
        sendLink(a);
    }

    /** Same silent outcome whether or not the address is known. */
    @Transactional
    public void forgot(String email) {
        var a = find(email);
        if (a == null || "DISABLED".equals(a.status())) return;
        int recent = db.sql("select count(*) from tokens where user_id=? and created_at > datetime('now', '-1 hour')")
                .param(a.id()).query(Integer.class).single();
        if (recent < 3) sendLink(a);
    }

    private void sendLink(Account a) {
        boolean activation = "INVITED".equals(a.status());
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.sql("update tokens set used_at=datetime('now') where user_id=? and used_at is null").param(a.id()).update();
        db.sql("insert into tokens(hash, user_id, expires_at) values (?, ?, datetime('now', ?))").params(hash(token), a.id(), activation ? "+7 days" : "+1 hour").update();
        // The token sits after '#', so browsers never send it to a server or proxy log.
        String link = props.baseUrl() + "/mot-de-passe#" + token;
        if (activation) {
            mail.send(a.email(), "Votre invitation à AMCC", "Bonjour " + a.displayName() + ",\n\n"
                    + "Vous êtes invité(e) à utiliser AMCC pour demander un avis spécialisé en gastro-entérologie.\n"
                    + "Activez votre compte et choisissez votre mot de passe :\n\n" + link
                    + "\n\nCe lien est personnel, utilisable une seule fois et valable 7 jours.\n\nAMCC");
        } else {
            mail.send(a.email(), "Réinitialisation de votre mot de passe AMCC", "Bonjour,\n\nChoisissez un nouveau mot de passe :\n\n"
                    + link + "\n\nCe lien est valable 1 heure. Ignorez cet e-mail si vous n'êtes pas à l'origine de la demande.\n\nAMCC");
        }
    }

    @Transactional
    public void setPassword(String token, String password) {
        if (password.length() < 12) throw ApiException.bad("Le mot de passe doit contenir au moins 12 caractères.");
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) throw ApiException.bad("Le mot de passe est trop long.");
        UUID userId = db.sql("update tokens set used_at=datetime('now') where hash=? and used_at is null and expires_at>datetime('now') returning user_id")
                .param(hash(token)).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.bad("Ce lien a expiré ou a déjà été utilisé."));
        int updated = db.sql("""
                update users set password_hash=?, status='ACTIVE', session_version=session_version+1,
                  failed_logins=0, locked_until=null where id=? and status<>'DISABLED'""")
                .params(encoder.encode(password), userId).update();
        if (updated == 0) throw ApiException.bad("Ce compte est désactivé.");
        audit.log(userId, "PASSWORD_SET", null, null);
    }

    private Account find(String email) {
        return db.sql("select * from users where email=?").param(normalize(email)).query(Account.class).optional().orElse(null);
    }

    private static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
