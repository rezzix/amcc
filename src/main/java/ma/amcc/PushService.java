package ma.amcc;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** Notifications on phones and browsers. Like emails, they never contain clinical details. */
@Service
class PushService {
    record Key(String publicKey, String privateKey) {}
    record Subscription(UUID id, String endpoint, String p256dh, String auth) {}

    private static final Logger log = LoggerFactory.getLogger(PushService.class);
    /** The browser supplies the address, so only known push services are accepted: the server must not call anything else. */
    private static final List<String> HOSTS = List.of("fcm.googleapis.com", ".push.apple.com", ".push.services.mozilla.com", ".notify.windows.com");
    private static final int MAX_DEVICES = 10;

    private final JdbcClient db;
    private final JsonMapper json;
    private final AppProps props;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private Key key;

    PushService(JdbcClient db, JsonMapper json, AppProps props) {
        this.db = db;
        this.json = json;
        this.props = props;
    }

    synchronized Key key() {
        if (key == null) key = db.sql("select public_key, private_key from push_key").query(Key.class).optional().orElseGet(this::createKey);
        return key;
    }

    private Key createKey() {
        try {
            var pair = WebPush.newKeys();
            var k = new Key(WebPush.B64.encodeToString(WebPush.encode((ECPublicKey) pair.getPublic())),
                    WebPush.B64.encodeToString(pair.getPrivate().getEncoded()));
            db.sql("insert into push_key(public_key, private_key) values (?, ?)").params(k.publicKey(), k.privateKey()).update();
            return k;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public void subscribe(User user, String endpoint, String p256dh, String auth) {
        if (!allowed(endpoint) || !validKeys(p256dh, auth)) throw ApiException.bad("Ce navigateur ne permet pas les notifications.");
        // The same browser used by someone else now belongs to the new person.
        db.sql("""
                insert into push_subscriptions(id, user_id, endpoint, p256dh, auth) values (?, ?, ?, ?, ?)
                on conflict(endpoint) do update set user_id=excluded.user_id, p256dh=excluded.p256dh, auth=excluded.auth,
                  created_at=datetime('now')""")
                .params(UUID.randomUUID(), user.id(), endpoint, p256dh, auth).update();
        db.sql("""
                delete from push_subscriptions where user_id=:u and id not in
                  (select id from push_subscriptions where user_id=:u order by created_at desc, rowid desc limit :max)""")
                .param("u", user.id()).param("max", MAX_DEVICES).update();
    }

    void unsubscribe(User user, String endpoint) {
        db.sql("delete from push_subscriptions where user_id=? and endpoint=?").params(user.id(), endpoint).update();
    }

    /** Waits for the push services. Returns true if at least one device's service accepted the message. */
    boolean send(UUID userId, String title, String body, String path, UUID topic) {
        var devices = db.sql("select id, endpoint, p256dh, auth from push_subscriptions where user_id=?").param(userId).query(Subscription.class).list();
        if (devices.isEmpty()) return false;
        byte[] message = json.writeValueAsBytes(Map.of("title", title, "body", body, "url", path));
        boolean sent = false;
        for (var d : devices) sent |= send(d, message, topic);
        return sent;
    }

    private boolean send(Subscription d, byte[] message, UUID topic) {
        var uri = URI.create(d.endpoint());
        try {
            PrivateKey signing = KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(WebPush.UNB64.decode(key().privateKey())));
            var req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                    .header("Authorization", WebPush.authorization(uri.getScheme() + "://" + uri.getAuthority(), props.baseUrl(),
                            Instant.now().plus(Duration.ofHours(12)).getEpochSecond(), key().publicKey(), signing))
                    .header("Content-Encoding", "aes128gcm").header("Content-Type", "application/octet-stream")
                    .header("TTL", "259200").header("Urgency", "high") // kept 3 days if the phone is off
                    .header("Topic", topic.toString().replace("-", "")) // an undelivered notification is replaced by a newer one
                    .POST(HttpRequest.BodyPublishers.ofByteArray(WebPush.encrypt(message, WebPush.UNB64.decode(d.p256dh()), WebPush.UNB64.decode(d.auth()))))
                    .build();
            var res = http.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() / 100 == 2) return true;
            if (res.statusCode() == 404 || res.statusCode() == 410) // app removed or permission withdrawn
                db.sql("delete from push_subscriptions where id=?").param(d.id()).update();
            else log.warn("Notification refused by {}: {} {}", uri.getHost(), res.statusCode(), res.body().substring(0, Math.min(200, res.body().length())));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("Notification could not be sent to {}: {}", uri.getHost(), e.toString());
        }
        return false;
    }

    static boolean allowed(String endpoint) {
        try {
            var u = URI.create(endpoint);
            return "https".equals(u.getScheme()) && u.getHost() != null && u.getPort() == -1 && u.getUserInfo() == null
                    && HOSTS.stream().anyMatch(h -> h.startsWith(".") ? u.getHost().endsWith(h) : u.getHost().equals(h));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static boolean validKeys(String p256dh, String auth) {
        try {
            WebPush.decode(WebPush.UNB64.decode(p256dh));
            return WebPush.UNB64.decode(auth).length == 16;
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }
}
