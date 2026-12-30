package ma.amcc;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.sun.net.httpserver.HttpServer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Runs the real application against a temporary SQLite file. */
@SpringBootTest
@AutoConfigureMockMvc
class FlowTest {
    /** Cheap hashing: the production cost would only slow the tests down. */
    @TestConfiguration
    static class FastHash {
        @Bean
        @Primary
        PasswordEncoder fastEncoder() {
            return new BCryptPasswordEncoder(4);
        }
    }

    static final String PASSWORD = "correct horse battery";
    @TempDir static Path folder;
    static HttpServer aiServer;
    static volatile String aiRequest;
    static volatile String aiFinish = "stop";
    static final java.util.Queue<String> pushed = new java.util.concurrent.ConcurrentLinkedQueue<>();
    static volatile int pushStatus = 201;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;
    @Autowired AuthService auth;
    @Autowired PasswordEncoder encoder;
    @Autowired Audit audit;
    @Autowired AppProps props;
    @Autowired RetentionJob retention;
    @Autowired DigestJob digest;
    @MockitoBean MailService mail;

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry r) throws Exception {
        aiServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        aiServer.createContext("/v1/chat/completions", ex -> {
            aiRequest = new String(ex.getRequestBody().readAllBytes(), "UTF-8");
            byte[] b = ("{\"choices\":[{\"finish_reason\":\"" + aiFinish + "\",\"message\":{\"content\":\"## Résumé\\nTEST-IA\"}}]}").getBytes("UTF-8");
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        aiServer.createContext("/push/", ex -> {
            boolean ok = ex.getRequestHeaders().getFirst("Authorization").startsWith("vapid t=")
                    && "aes128gcm".equals(ex.getRequestHeaders().getFirst("Content-Encoding")) && ex.getRequestBody().readAllBytes().length > 100;
            pushed.add(ex.getRequestURI().getPath() + (ok ? "" : " INVALID"));
            ex.sendResponseHeaders(pushStatus, -1);
            ex.close();
        });
        aiServer.start();
        String file = folder.resolve("test.db").toString();
        r.add("DB_FILE", () -> file);
        r.add("app.admin-email", () -> "");
        r.add("app.ai.base-url", () -> "http://127.0.0.1:" + aiServer.getAddress().getPort() + "/v1");
    }

    @AfterAll
    static void stop() {
        aiServer.stop(0);
    }

    MockHttpSession admin, alice, bob;

    @BeforeEach
    void accounts() throws Exception {
        for (String table : new String[] {"audit_log", "patients", "cases", "users"}) db.sql("delete from " + table).update(); // the rest cascades
        db.sql("update settings set retention_days=0, ai_model='', ai_prompt='', max_pending_per_colleague=3, max_pending_total=20, digest_frequency='DAILY', digest_day=6, digest_time='18:00', digest_last_sent=datetime('now')").update();
        pushed.clear();
        pushStatus = 201;
        aiFinish = "stop";
        auth.invite("admin@test.ma", "Spécialiste", "ADMIN");
        activate("admin@test.ma");
        admin = loginAdmin();
        alice = colleague("alice@test.ma");
        bob = colleague("bob@test.ma");
    }

    @Test
    void fullCaseLifecycle() throws Exception {
        phone("admin@test.ma");
        String id = create(alice, "WXYZ", "Douleurs");
        assertEquals(404, call(admin, "GET", "/api/cases/" + id, null).status, "drafts are invisible to the specialist");
        assertEquals(400, upload(alice, id, false).status);
        assertEquals(200, upload(alice, id, true).status);
        assertEquals(200, call(alice, "POST", "/api/cases/" + id + "/submit", null).status);
        awaitAi(id, "DONE");
        assertTrue(aiRequest.contains("Rectorragies") && aiRequest.contains("42 ans"));
        awaitPushes(1);

        var seen = call(admin, "GET", "/api/cases/" + id, null).json;
        assertTrue(seen.path("ai").path("content").asString().contains("TEST-IA"));
        var ownerView = call(alice, "GET", "/api/cases/" + id, null);
        assertFalse(ownerView.body.contains("TEST-IA"), "AI output is private to the specialist");

        assertEquals(409, call(alice, "PUT", "/api/cases/" + id, input("WXYZ", "x")).status, "locked after submission");
        assertEquals(200, call(admin, "POST", "/api/admin/cases/" + id + "/request-info", "{\"text\":\"Hb ?\"}").status);
        assertEquals(200, call(alice, "PUT", "/api/cases/" + id, input("WXYZ", "Hb 9")).status);
        assertEquals(200, call(alice, "POST", "/api/cases/" + id + "/submit", null).status);

        assertEquals(200, call(admin, "PUT", "/api/admin/cases/" + id + "/answer", "{\"text\":\"BROUILLON\",\"publish\":false}").status);
        assertFalse(call(alice, "GET", "/api/cases/" + id, null).body.contains("BROUILLON"));
        assertEquals(200, call(admin, "PUT", "/api/admin/cases/" + id + "/answer", "{\"text\":\"Mon avis\",\"publish\":true}").status);
        var answered = call(alice, "GET", "/api/cases/" + id, null).json;
        assertEquals("ANSWERED", answered.path("status").asString());
        assertEquals("Mon avis", answered.path("answer").asString());

        assertEquals(200, call(alice, "POST", "/api/cases/" + id + "/close", null).status);
        assertEquals(409, call(alice, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"?\"}").status);
        assertEquals(200, call(alice, "POST", "/api/cases/" + id + "/reopen", null).status);
        assertEquals("SUBMITTED", call(admin, "GET", "/api/cases/" + id, null).json.path("status").asString());
    }

    @Test
    void colleaguesAreIsolated() throws Exception {
        String id = create(alice, "WXYZ", "Douleurs");
        upload(alice, id, true);
        String file = call(alice, "GET", "/api/cases/" + id, null).json.path("files").path(0).path("id").asString();
        assertEquals(200, call(alice, "GET", "/api/cases/" + id + "/files/" + file, null).status);
        call(alice, "POST", "/api/cases/" + id + "/submit", null);

        assertEquals(0, call(bob, "GET", "/api/cases", null).json.size());
        assertEquals(404, call(bob, "GET", "/api/cases/" + id, null).status);
        assertEquals(404, call(bob, "GET", "/api/cases/" + id + "/files/" + file, null).status);
        assertEquals(404, call(bob, "PUT", "/api/cases/" + id, input("WXYZ", "x")).status);
        assertEquals(404, call(bob, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"x\"}").status);
        assertEquals(404, call(bob, "DELETE", "/api/cases/" + id, null).status);
        // A file must also belong to the case in the URL.
        String own = create(bob, "ABCD", "y");
        assertEquals(404, call(bob, "GET", "/api/cases/" + own + "/files/" + file, null).status);

        assertEquals(403, call(alice, "GET", "/api/admin/users", null).status);
        assertEquals(403, call(alice, "PUT", "/api/admin/cases/" + id + "/answer", "{\"text\":\"x\",\"publish\":true}").status);
        assertEquals(401, call(null, "GET", "/api/cases", null).status);
        assertEquals(409, call(alice, "DELETE", "/api/cases/" + id, null).status);
    }

    @Test
    void identifyingDetailsNeedConfirmationAndNeverReachTheAi() throws Exception {
        String id = create(alice, "WXYZ", "Mme Alaoui, douleurs, 0612345678");
        var first = call(alice, "POST", "/api/cases/" + id + "/submit", null);
        assertEquals(2, first.json.path("suspects").size());
        assertEquals("DRAFT", call(alice, "GET", "/api/cases/" + id, null).json.path("status").asString());
        call(alice, "POST", "/api/cases/" + id + "/submit?confirmed=true", null);
        awaitAi(id, "DONE");
        assertFalse(aiRequest.contains("Alaoui") || aiRequest.contains("0612345678"));
    }

    @Test
    void truncatedAiAnswerIsAFailureButCaseCanBeAnswered() throws Exception {
        aiFinish = "length";
        String id = create(alice, "WXYZ", "x");
        call(alice, "POST", "/api/cases/" + id + "/submit", null);
        awaitAi(id, "FAILED");
        assertEquals(200, call(admin, "PUT", "/api/admin/cases/" + id + "/answer", "{\"text\":\"ok\",\"publish\":true}").status);
    }

    @Test
    void linksAndSessionsAreRevoked() throws Exception {
        auth.forgot("alice@test.ma");
        String token = lastToken("alice@test.ma");
        assertEquals(400, postJson("/api/auth/password", "{\"token\":\"" + token + "\",\"password\":\"short\"}"));
        assertEquals(200, postJson("/api/auth/password", "{\"token\":\"" + token + "\",\"password\":\"another long password\"}"));
        assertEquals(400, postJson("/api/auth/password", "{\"token\":\"" + token + "\",\"password\":\"another long password\"}"), "single use");
        assertEquals(401, call(alice, "GET", "/api/cases", null).status, "old session ended by the reset");

        String bobId = db.sql("select id from users where email='bob@test.ma'").query(UUID.class).single().toString();
        assertEquals(200, call(admin, "PUT", "/api/admin/users/" + bobId + "/active", "{\"active\":false}").status);
        assertEquals(401, call(bob, "GET", "/api/cases", null).status);
        assertEquals(401, postJson("/api/auth/login", login("bob@test.ma", PASSWORD, null)));
    }

    @Test
    void pagesCarrySecurityHeaders() throws Exception {
        for (String url : new String[] {"/dossiers", "/connexion", "/api/auth/me"}) {
            var res = mvc.perform(get(url)).andReturn().getResponse();
            assertNotNull(res.getHeader("Content-Security-Policy"), url);
            assertEquals("nosniff", res.getHeader("X-Content-Type-Options"), url);
        }
    }

    @Test
    void secondFactorCanBeTurnedOff() {
        var off = new AppProps(props.baseUrl(), "", false, props.mailMode(), props.mailFrom(), props.ai());
        var service = new AuthService(db, encoder, mail, audit, off);
        assertEquals("OK", service.login("admin@test.ma", PASSWORD, null).status());
        assertThrows(ApiException.class, () -> service.login("admin@test.ma", "wrong", null));
        assertEquals("TOTP_REQUIRED", auth.login("admin@test.ma", PASSWORD, null).status(), "still asked when turned on");
    }

    @Test
    void loginIsProtected() throws Exception {
        assertEquals(200, postJson("/api/auth/login", login("admin@test.ma", PASSWORD, null)));
        var noCode = perform(post("/api/auth/login").with(csrf()).contentType("application/json").content(login("admin@test.ma", PASSWORD, null)));
        assertEquals("TOTP_REQUIRED", noCode.json.path("status").asString());
        assertFalse(noCode.body.contains("otpauth"), "the secret is never shown again once enabled");
        assertEquals(401, postJson("/api/auth/login", login("admin@test.ma", PASSWORD, currentCode())), "a code works once");
        for (int i = 0; i < 5; i++) assertEquals(401, postJson("/api/auth/login", login("alice@test.ma", "wrong", null)));
        assertEquals(429, postJson("/api/auth/login", login("alice@test.ma", PASSWORD, null)));
        assertEquals(403, perform(post("/api/auth/login").contentType("application/json").content(login("bob@test.ma", PASSWORD, null))).status, "CSRF");
    }

    String submitted(MockHttpSession s, String code) throws Exception {
        String id = create(s, code, "x");
        assertEquals(200, submit(s, id));
        return id;
    }

    int submit(MockHttpSession s, String id) throws Exception {
        return call(s, "POST", "/api/cases/" + id + "/submit", null).status;
    }

    @Test
    void colleagueCannotExceedPendingLimit() throws Exception {
        String a = submitted(alice, "AAAA");
        submitted(alice, "BBBB");
        submitted(alice, "CCCC");
        String extra = create(alice, "DDDD", "x");
        assertEquals(409, submit(alice, extra));
        assertEquals("DRAFT", call(alice, "GET", "/api/cases/" + extra, null).json.path("status").asString(), "the draft is kept");
        assertFalse(call(alice, "GET", "/api/form", null).json.path("full").asString().isEmpty());
        assertEquals("", call(bob, "GET", "/api/form", null).json.path("full").asString());
        submitted(bob, "AAAA");

        // Asking for details keeps the place, and sending them back is never blocked.
        call(admin, "POST", "/api/admin/cases/" + a + "/request-info", "{\"text\":\"?\"}");
        assertEquals(409, submit(alice, extra));
        assertEquals(200, submit(alice, a));

        String answer = "{\"text\":\"ok\",\"publish\":true}";
        call(admin, "PUT", "/api/admin/cases/" + a + "/answer", answer);
        assertEquals(200, submit(alice, extra), "advice frees a place");
        call(alice, "POST", "/api/cases/" + a + "/close", null);
        assertEquals(409, call(alice, "POST", "/api/cases/" + a + "/reopen", null).status, "reopening is not a way around");
        assertEquals(200, call(admin, "POST", "/api/cases/" + a + "/reopen", null).status);
    }

    @Test
    void totalQueueIsLimitedAndEditable() throws Exception {
        String settings = """
                {"responseTime":"x","retentionDays":0,"aiModel":"","aiPrompt":"","maxPendingPerColleague":%d,"maxPendingTotal":%d,
                 "digestFrequency":"WEEKLY","digestDay":7,"digestTime":"08:30"}""";
        assertEquals(400, call(admin, "PUT", "/api/admin/settings", settings.formatted(0, 20)).status);
        assertEquals(200, call(admin, "PUT", "/api/admin/settings", settings.formatted(2, 3)).status);
        assertEquals(3, call(admin, "GET", "/api/admin/settings", null).json.path("maxPendingTotal").asInt());
        submitted(alice, "AAAA");
        submitted(alice, "BBBB");
        submitted(bob, "CCCC");
        assertEquals(409, submit(bob, create(bob, "DDDD", "x")));
    }

    @Test
    void simultaneousSubmissionsCannotExceedTheLimit() throws Exception {
        var ids = new java.util.ArrayList<String>();
        for (char ch = 'A'; ch < 'I'; ch++) ids.add(create(alice, "AAA" + ch, "x"));
        int ok = 0;
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            var results = ids.stream().map(id -> pool.submit(() -> submit(alice, id))).toList();
            for (var r : results) if (r.get() == 200) ok++;
        }
        assertEquals(3, ok);
    }

    @Test
    void draftsMessagesAndNotificationsAreLimited() throws Exception {
        phone("admin@test.ma");
        String id = submitted(alice, "ZZZZ");
        for (int i = 0; i < 5; i++) assertEquals(200, call(alice, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"m\"}").status);
        assertEquals(409, call(alice, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"m\"}").status);
        awaitPushes(1);
        call(admin, "GET", "/api/cases/" + id, null);
        call(admin, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"ok\"}");
        assertEquals(200, call(alice, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"m\"}").status);
        awaitPushes(2);
        for (char ch = 'A'; ch < 'K'; ch++) create(alice, "AAA" + ch, "x");
        assertEquals(409, call(alice, "POST", "/api/cases", input("BBBB", "x")).status);
    }

    @Test
    void aiModelComesFromSettingsThenServerConfiguration() throws Exception {
        awaitAi(submitted(alice, "AAAA"), "DONE");
        assertEquals(props.ai().model(), json.readTree(aiRequest).path("model").asString());
        db.sql("update settings set ai_model='other-model', ai_prompt='MON PROMPT'").update();
        awaitAi(submitted(alice, "BBBB"), "DONE");
        assertEquals("other-model", json.readTree(aiRequest).path("model").asString());
        assertTrue(aiRequest.contains("MON PROMPT"));
    }

    @Test
    void duplicateCodesAreRefusedPerColleague() throws Exception {
        String id = create(alice, "WXYZ", "x");
        create(alice, "ABCD", "x");
        assertEquals(409, call(alice, "POST", "/api/cases", input("WXYZ", "x")).status);
        var renamed = call(alice, "PUT", "/api/cases/" + id, input("ABCD", "x"));
        assertEquals(409, renamed.status);
        assertTrue(renamed.body.contains("code"));
        create(bob, "WXYZ", "x");
    }

    @Test
    void simultaneousWritesAllSucceed() throws Exception {
        String id = create(alice, "WXYZ", "x");
        call(alice, "POST", "/api/cases/" + id + "/submit", null);
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(12)) {
            var results = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (int i = 0; i < 60; i++) results.add(pool.submit(() -> call(admin, "POST", "/api/cases/" + id + "/messages", "{\"text\":\"m\"}").status));
            for (var r : results) assertEquals(200, r.get());
        }
        assertEquals(60, db.sql("select count(*) from messages").query(Integer.class).single());
    }

    @Test
    void deletingACaseRemovesItsFiles() throws Exception {
        String id = create(alice, "WXYZ", "x");
        assertEquals(200, upload(alice, id, true).status);
        assertEquals(200, call(alice, "DELETE", "/api/cases/" + id, null).status);
        assertEquals(0, db.sql("select count(*) from attachments").query(Integer.class).single());
    }

    @Test
    void retentionDeletesOnlyExpiredClosedCases() throws Exception {
        String old = create(alice, "AAAA", "x"), recent = create(alice, "BBBB", "x"), open = create(alice, "CCCC", "x");
        db.sql("update cases set status='CLOSED', closed_at=datetime('now', '-40 days') where id=?").param(old).update();
        db.sql("update cases set status='CLOSED', closed_at=datetime('now', '-10 days') where id=?").param(recent).update();
        db.sql("update cases set created_at=datetime('now', '-400 days') where id=?").param(open).update();
        retention.run();
        assertEquals(3, count(), "0 means no deletion");
        db.sql("update settings set retention_days=30").update();
        retention.run();
        assertEquals(2, count());
        assertEquals(404, call(alice, "GET", "/api/cases/" + old, null).status);
    }

    @Test
    void colleaguesGetANotificationOrElseAnEmail() throws Exception {
        String id = submitted(alice, "AAAA");
        String ask = "{\"text\":\"Mon avis\",\"publish\":true}";
        call(admin, "PUT", "/api/admin/cases/" + id + "/answer", ask);
        verify(mail, timeout(3000).times(1)).caseEvent(eq("alice@test.ma"), any(), contains("AAAA"), any());

        phone("alice@test.ma");
        call(admin, "PUT", "/api/admin/cases/" + id + "/answer", ask);
        awaitPushes(1);
        verify(mail, after(300).times(1)).caseEvent(any(), any(), any(), any());

        pushStatus = 410; // the app was removed from the phone
        call(admin, "PUT", "/api/admin/cases/" + id + "/answer", ask);
        verify(mail, timeout(3000).times(2)).caseEvent(eq("alice@test.ma"), any(), any(), any());
        assertEquals(0, db.sql("select count(*) from push_subscriptions").query(Integer.class).single());
    }

    @Test
    void onlyRealPushServicesAreAccepted() throws Exception {
        String key = WebPush.B64.encodeToString(WebPush.encode((java.security.interfaces.ECPublicKey) WebPush.newKeys().getPublic()));
        String body = "{\"endpoint\":\"%s\",\"p256dh\":\"" + key + "\",\"auth\":\"BTBZMqHH6r4Tts7J_aSIgg\"}";
        for (String bad : new String[] {"http://fcm.googleapis.com/x", "https://localhost/x", "https://evil.test/?.push.apple.com",
                "https://fcm.googleapis.com.evil.test/x", "https://fcm.googleapis.com@evil.test/x", "https://fcm.googleapis.com:22/x"})
            assertEquals(400, call(alice, "POST", "/api/push/subscribe", body.formatted(bad)).status, bad);
        String good = body.formatted("https://fcm.googleapis.com/fcm/send/abc");
        assertEquals(400, call(alice, "POST", "/api/push/subscribe", good.replace(key, "AAAA")).status);
        assertEquals(401, call(null, "GET", "/api/push/key", null).status);
        assertEquals(200, call(alice, "POST", "/api/push/subscribe", good).status);
        assertEquals(200, call(bob, "POST", "/api/push/subscribe", good).status);
        assertEquals("bob@test.ma", db.sql("select u.email from push_subscriptions p join users u on u.id=p.user_id").query(String.class).single());
        call(alice, "POST", "/api/push/unsubscribe", "{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/abc\"}");
        assertEquals(1, db.sql("select count(*) from push_subscriptions").query(Integer.class).single(), "only the owner can remove it");
        for (int i = 0; i < 12; i++) call(alice, "POST", "/api/push/subscribe", body.formatted("https://fcm.googleapis.com/fcm/send/" + i));
        assertEquals(11, db.sql("select count(*) from push_subscriptions").query(Integer.class).single(), "10 devices each");
    }

    @Test
    void summaryEmailIsSentOnceAndOnlyWhenSomethingWaits() throws Exception {
        var evening = java.time.ZonedDateTime.now(DigestJob.ZONE).plusDays(2).with(java.time.LocalTime.of(18, 0));
        digest.run(evening);
        verify(mail, never()).send(any(), contains("résumé"), any());

        submitted(alice, "AAAA");
        create(alice, "BBBB", "x");
        digest.run(evening.plusHours(1));
        verify(mail, never()).send(any(), contains("résumé"), any());
        digest.run(evening.plusDays(1));
        digest.run(evening.plusDays(1).plusMinutes(1));
        var text = ArgumentCaptor.forClass(String.class);
        verify(mail, times(1)).send(eq("admin@test.ma"), contains("résumé"), text.capture());
        assertTrue(text.getValue().contains("AAAA (prioritaire)") && !text.getValue().contains("BBBB") && !text.getValue().contains("Rectorragies"), text.getValue());
        verify(mail, never()).caseEvent(eq("admin@test.ma"), any(), any(), any());
    }

    @Test
    void changingTheScheduleDoesNotSendAPastSummary() throws Exception {
        submitted(alice, "AAAA");
        db.sql("update settings set digest_last_sent='2020-01-01 00:00:00'").update();
        String body = """
                {"responseTime":"x","retentionDays":0,"aiModel":"","aiPrompt":"","maxPendingPerColleague":3,"maxPendingTotal":20,
                 "digestFrequency":"DAILY","digestDay":6,"digestTime":"%s"}""";
        assertEquals(400, call(admin, "PUT", "/api/admin/settings", body.formatted("25:00")).status);
        assertEquals(200, call(admin, "PUT", "/api/admin/settings", body.formatted("07:15")).status);
        digest.run(java.time.ZonedDateTime.now(DigestJob.ZONE));
        verify(mail, never()).send(any(), contains("résumé"), any());
    }

    @Test
    void symptomsAreRequiredAndOlderCasesStillWork() throws Exception {
        String id = create(alice, "AAAA", "");
        assertEquals(400, submit(alice, id));
        call(alice, "PUT", "/api/cases/" + id, input("AAAA", "Pyrosis"));
        assertEquals(200, submit(alice, id));
        awaitAi(id, "DONE");
        assertFalse(aiRequest.contains("Motif :"));
        assertEquals("Pyrosis", call(admin, "GET", "/api/cases", null).json.path(0).path("reason").asString());

        // Sent with the older form: a reason, and free text for "transit".
        db.sql("update cases set reason='Ancien motif', clinical='{\"transit\":\"5 selles par jour\"}' where id=?").param(id).update();
        assertEquals("Ancien motif", call(admin, "GET", "/api/cases", null).json.path(0).path("reason").asString());
        assertEquals("5 selles par jour", call(admin, "GET", "/api/cases/" + id, null).json.path("clinical").path("transit").asString());
        call(admin, "POST", "/api/admin/cases/" + id + "/ai", null);
        awaitAi(id, "DONE");
        assertTrue(aiRequest.contains("Ancien motif") && aiRequest.contains("5 selles par jour"));
    }

    /** Builds an Excel file from rows of cells; null leaves a cell empty. */
    byte[] excel(Object[]... rows) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var book = new org.dhatim.fastexcel.Workbook(out, "test", "1.0")) {
            var sheet = book.newWorksheet("Sheet1");
            for (int r = 0; r < rows.length; r++) for (int i = 0; i < rows[r].length; i++) switch (rows[r][i]) {
                case null -> { }
                case java.time.LocalDateTime d -> { sheet.value(r, i, d); sheet.style(r, i).format("d.m").set(); }
                case java.time.LocalDate d -> { sheet.value(r, i, d); sheet.style(r, i).format("dd/mm/yyyy").set(); }
                case Number n -> sheet.value(r, i, n);
                case Object o -> sheet.value(r, i, o.toString());
            }
        }
        return out.toByteArray();
    }

    Result importFile(MockHttpSession s, String register, byte[] file, boolean confirmed) throws Exception {
        return perform(multipart("/api/admin/records/import").file(new MockMultipartFile("file", "x.xlsx", null, file))
                .param("register", register).param("confirmed", "" + confirmed).session(s).with(csrf()));
    }

    JsonNode record(String code) throws Exception {
        var found = call(admin, "GET", "/api/admin/records?q=" + code, null).json.path("items").path(0);
        assertEquals(code, found.path("code").asString());
        return call(admin, "GET", "/api/admin/records/" + found.path("id").asString(), null).json;
    }

    int total(String query) throws Exception {
        return call(admin, "GET", "/api/admin/records" + query, null).json.path("total").asInt();
    }

    JsonNode register(String id) throws Exception {
        for (var r : call(admin, "GET", "/api/admin/registers", null).json.path("registers")) if (r.path("id").asString().equals(id)) return r;
        throw new AssertionError("no register " + id);
    }

    String newRecord(String register, String code, String patientId) {
        return """
                {"registerId":"%s","code":"%s","patientId":%s,"sex":"F","birthYear":1980,"data":{"evolution":"stable"}}"""
                .formatted(register, code, patientId == null ? "null" : '"' + patientId + '"');
    }

    @Test
    void registersAreImportedWithTheirOwnColumns() throws Exception {
        byte[] crohn = excel(
                new Object[] {"num de crohn", "Sexe", "année de naissance ", "localisation", "Hb initiale", "ferritine initiale", "anapath", "année chirurgie", "anapath", "CDAI", "Nom"},
                new Object[] {4, "Homme ", 1981, "iléo-colique", 11.5, "non mentioné", "granulome", java.time.LocalDate.of(2012, 3, 5), "HP +", "NN", "SECRET Nom"},
                new Object[] {5}, new Object[] {6, "pas de fiche"}, new Object[] {"378 bis", "f", 19888}, new Object[] {"1250,ancienne CI 50 ", "H"},
                new Object[] {1214, "F"}, new Object[] {"£%%", "F", "28ans"});
        assertEquals(403, importFile(alice, "crohn", crohn, true).status);
        assertEquals(400, importFile(admin, "rch", crohn, false).status, "another register fits better");
        var preview = importFile(admin, "crohn", crohn, false).json;
        assertEquals(5, preview.path("added").asInt());
        assertEquals(2, preview.path("skipped").size());
        assertEquals("[\"Nom\"]", preview.path("ignored").toString());
        assertEquals(0, total(""), "a preview saves nothing");
        assertEquals(5, importFile(admin, "crohn", crohn, true).json.path("added").asInt());
        assertEquals(0, db.sql("select count(*) from records where data || search || import_note like '%SECRET%'").query(Integer.class).single());

        byte[] rch = excel(new Object[] {"Num_Crohn", "sexe", "ville", "date de naissance", "traitement de fond", "calprotectine", "DPK", null},
                new Object[] {4, "H", null, 1963, "5asa", "ND"}, new Object[] {402, "F", null, null, null, null, null, "PDV"}, new Object[] {null, null, "rabat", "20/01/1994"},
                new Object[] {404, "F"}, new Object[] {4, "F", "salé", 1962, "5ASA", 250});
        assertEquals(1, importFile(admin, "rch", rch, true).json.path("merged").asInt());

        var c4 = record("c4");
        assertEquals("M", c4.path("sex").asString());
        assertEquals("11.5", c4.path("data").path("hb").asString());
        assertEquals("non", c4.path("data").path("cdai").asString());
        assertEquals("05/03/2012", c4.path("data").path("surgeryYear").asString());
        assertEquals("granulome", c4.path("data").path("pathology").asString());
        assertEquals("HP +", c4.path("data").path("gastroscopyPathology").asString(), "second column with the same title");
        assertTrue(c4.path("data").path("ferritin").isMissingNode() && !c4.path("toCheck").asBoolean());
        assertTrue(record("c378bis").path("importNote").asString().contains("19888"));
        assertTrue(record("c1250").path("importNote").asString().contains("CI 50"));
        assertTrue(record("c1215").path("toCheck").asBoolean());
        assertEquals("PDV", record("r402").path("data").path("followUp").asString(), "column without a title");
        assertEquals(1994, record("r403").path("birthYear").asInt(), "only the year of a full date is kept");

        var r4 = record("r4"); // the first row wins, gaps are filled, differences are noted
        assertEquals("M", r4.path("sex").asString());
        assertEquals(1963, r4.path("birthYear").asInt());
        assertEquals("250", r4.path("data").path("calprotectin").asString());
        assertTrue(r4.path("importNote").asString().contains("1962") && !r4.path("importNote").asString().contains("5ASA"));

        var again = importFile(admin, "rch", rch, true).json;
        assertEquals(0, again.path("added").asInt());
        assertEquals(4, again.path("existing").asInt());
        assertEquals(400, importFile(admin, "rch", "not excel".getBytes(), false).status);
        assertEquals(1, total("?register=crohn&q=ILEO"), "search ignores case and accents");
        assertEquals(4, total("?register=rch"));
    }

    @Test
    void casesWithoutCodesAreNumberedAndNamesAreNeverStored() throws Exception {
        byte[] file = excel(new Object[] {null, null, null, null, "Symptomes digestifs"},
                new Object[] {"N.P", "Année du diagnostic", "Sexe", "Age du diagnostic", "Diarrhée", "HLA DQ2", "Délai après régime2", "Hb (g/dl)"},
                new Object[] {"SECRET Un", 2020, "F", 30, "oui", "NF", 12, java.time.LocalDateTime.of(2026, 5, 14, 0, 0)}, new Object[] {"SECRET Deux"}, new Object[] {"SECRET Trois", 2011, "H", "ND", "non", "NA"});
        var report = importFile(admin, "coeliac", file, true).json;
        assertTrue(report.path("numbered").asBoolean());
        assertEquals(2, report.path("added").asInt());
        assertEquals("[\"N.P\"]", report.path("ignored").toString());
        var one = record("mc1");
        assertEquals(1990, one.path("birthYear").asInt(), "from the year of and the age at diagnosis");
        assertEquals("non fait", one.path("data").path("hlaDq2").asString());
        assertEquals("12", one.path("data").path("control1Delay").asString());
        assertEquals("14.5", one.path("data").path("hb").asString(), "a number that Excel took for a date");
        assertTrue(record("mc2").path("birthYear").isNull());
        assertEquals(3, register("coeliac").path("next").asInt());
        assertEquals(0, db.sql("select count(*) from records where data || search || import_note like '%secret%'").query(Integer.class).single());
        assertEquals(0, db.sql("select count(*) from audit_log where detail like '%secret%'").query(Integer.class).single());
    }

    @Test
    void aPatientHasOneCasePerRegister() throws Exception {
        String url = "/api/admin/records";
        assertEquals(400, call(admin, "POST", url, newRecord("rch", "c4", null)).status, "prefix of another register");
        String r = call(admin, "POST", url, newRecord("rch", "r700", null)).json.path("id").asString();
        assertEquals(409, call(admin, "POST", url, newRecord("rch", "r700", null)).status);
        assertEquals(701, register("rch").path("next").asInt());
        var first = record("r700");
        String patient = first.path("patientId").asString();
        assertEquals(409, call(admin, "POST", url, newRecord("rch", "r701", patient)).status, "one case per register");
        assertEquals(200, call(admin, "POST", url, newRecord("coeliac", "mc9", patient)).status);
        assertEquals("mc9", record("r700").path("others").path(0).path("code").asString());
        assertEquals(2, total("?q=P" + first.path("patientNumber").asInt()));

        // Sex and year of birth belong to the patient.
        assertEquals(200, call(admin, "PUT", url + "/" + r, "{\"sex\":\"M\",\"birthYear\":1981,\"data\":{},\"toCheck\":false}").status);
        assertEquals(1981, record("mc9").path("birthYear").asInt());

        // Two cases entered separately turn out to be the same person, then not.
        String c = call(admin, "POST", url, newRecord("crohn", "c1", null)).json.path("id").asString();
        assertEquals(2, db.sql("select count(*) from patients").query(Integer.class).single());
        assertEquals(400, call(admin, "POST", url + "/" + c + "/patient", "{\"code\":\"c99\"}").status);
        assertEquals(200, call(admin, "POST", url + "/" + c + "/patient", "{\"code\":\"R700\"}").status);
        assertEquals(1, db.sql("select count(*) from patients").query(Integer.class).single());
        assertEquals(2, record("c1").path("others").size());
        assertEquals(200, call(admin, "POST", url + "/" + c + "/patient", "{\"code\":null}").status);
        assertEquals(0, record("c1").path("others").size());
        String c2 = call(admin, "POST", url, newRecord("crohn", "c2", null)).json.path("id").asString();
        assertEquals(409, call(admin, "POST", url + "/" + c2 + "/patient", "{\"code\":\"c1\"}").status);

        for (String code : new String[] {"c1", "c2", "r700", "mc9"}) assertEquals(200, call(admin, "DELETE", url + "/" + record(code).path("id").asString(), null).status);
        assertEquals(0, db.sql("select count(*) from patients").query(Integer.class).single(), "deleted with the last case");
    }

    @Test
    void registersCanBeChanged() throws Exception {
        String url = "/api/admin/registers", field = "{\"id\":%s,\"label\":\"%s\",\"choices\":\"\",\"section\":\"Bilan\"}";
        String body = "{\"name\":\"%s\",\"prefix\":\"%s\",\"fields\":[%s]}";
        assertEquals(403, call(alice, "GET", url, null).status);
        assertEquals(409, call(admin, "POST", url, body.formatted("Pancréatite", "mc", "")).status);
        assertEquals(400, call(admin, "POST", url, body.formatted("Pancréatite", "p", "")).status);
        String id = call(admin, "POST", url, body.formatted("Pancréatite", "pa", field.formatted("\"hb\"", "Hb initiale") + "," + field.formatted("null", "Lipase"))).json.path("id").asString();
        try {
            assertEquals("Hb initiale", register(id).path("fields").path(0).path("label").asString());
            String lipase = register(id).path("fields").path(1).path("id").asString();
            String rec = newRecord(id, "pa1", null).replace("evolution", lipase);
            String r = call(admin, "POST", "/api/admin/records", rec).json.path("id").asString();
            assertEquals(400, call(admin, "POST", "/api/admin/records", newRecord(id, "pa2", null)).status, "not a field of this register");
            assertEquals(409, call(admin, "PUT", url + "/" + id, body.formatted("Pancréatite", "pb", "")).status);
            assertEquals(409, call(admin, "DELETE", url + "/" + id, null).status);

            // Removed field: hidden, but its values survive an edit and come back with it. A shared name changes everywhere.
            assertEquals(200, call(admin, "PUT", url + "/" + id, body.formatted("Pancréatite", "pa", field.formatted("\"hb\"", "Hémoglobine"))).status);
            assertEquals(200, call(admin, "PUT", "/api/admin/records/" + r, "{\"sex\":\"F\",\"birthYear\":1980,\"data\":{\"hb\":\"12\"},\"toCheck\":false}").status);
            assertEquals("stable", record("pa1").path("data").path(lipase).asString());
            boolean renamed = false;
            for (var f : register("crohn").path("fields")) renamed |= f.path("label").asString().equals("Hémoglobine");
            assertTrue(renamed);
            assertEquals(400, call(admin, "PUT", url + "/" + id, body.formatted("Pancréatite", "pa", field.formatted("\"hb\"", "CRP initiale"))).status, "two fields of Crohn would have this name");
            assertEquals(200, call(admin, "PUT", url + "/" + id, body.formatted("Pancréatite", "pa", field.formatted("\"hb\"", "Hb initiale"))).status);
            assertEquals(200, call(admin, "DELETE", "/api/admin/records/" + r, null).status);
        } finally {
            db.sql("delete from patients").update();
            assertEquals(200, call(admin, "DELETE", url + "/" + id, null).status);
        }
        assertEquals(0, db.sql("select count(*) from attributes where label='Lipase'").query(Integer.class).single());
        assertEquals("hb initiale", db.sql("select source from register_attributes where register_id='crohn' and attribute_id='hb'").query(String.class).single());
    }

    @Test
    void casesCanBeEditedAndFollowed() throws Exception {
        String id = call(admin, "POST", "/api/admin/records", newRecord("rch", "r700", null)).json.path("id").asString();
        String url = "/api/admin/records/" + id, body = "{\"sex\":\"F\",\"birthYear\":1980,\"data\":{\"%s\":\"Infliximab\"},\"toCheck\":false}";
        assertEquals(200, call(admin, "PUT", url, body.formatted("maintenance")).status);
        assertEquals(1, total("?q=inflix"));
        assertEquals(400, call(admin, "PUT", url, body.formatted("unknown")).status);
        assertEquals(200, call(admin, "POST", url + "/notes", "{\"day\":\"2026-12-01\",\"body\":\"Va bien\"}").status);
        var seen = call(admin, "GET", url, null).json;
        assertEquals("Va bien", seen.path("notes").path(0).path("body").asString());
        assertEquals(403, call(alice, "GET", url, null).status);
        assertEquals(403, call(alice, "GET", "/api/admin/records", null).status);
        assertEquals(200, call(admin, "DELETE", url + "/notes/" + seen.path("notes").path(0).path("id").asString(), null).status);
        assertEquals(200, call(admin, "DELETE", url, null).status);
        assertEquals(404, call(admin, "GET", url, null).status);
    }

    // --- helpers ---

    /** Registers a device whose push service is the local test server. */
    void phone(String email) throws Exception {
        db.sql("insert into push_subscriptions(id, user_id, endpoint, p256dh, auth) select ?, id, ?, ?, 'BTBZMqHH6r4Tts7J_aSIgg' from users where email=?")
                .params(UUID.randomUUID(), "http://127.0.0.1:" + aiServer.getAddress().getPort() + "/push/" + email,
                        WebPush.B64.encodeToString(WebPush.encode((java.security.interfaces.ECPublicKey) WebPush.newKeys().getPublic())), email).update();
    }

    /** Waits a little longer than needed, to notice notifications that should not have been sent. */
    void awaitPushes(int expected) throws Exception {
        for (int i = 0; i < 60 && pushed.size() < expected; i++) Thread.sleep(50);
        Thread.sleep(200);
        assertEquals(expected, pushed.size(), pushed.toString());
        assertTrue(pushed.stream().noneMatch(p -> p.contains("INVALID")));
    }

    record Result(int status, String body, JsonNode json) {}

    int count() {
        return db.sql("select count(*) from cases").query(Integer.class).single();
    }

    String input(String code, String symptoms) {
        return """
                {"code":"%s","priority":"HIGH","ageYears":42,"sex":"F","question":"Conduite à tenir ?",
                 "clinical":{"symptoms":"%s","redFlags":"Rectorragies"}}""".formatted(code, symptoms);
    }

    String create(MockHttpSession s, String code, String symptoms) throws Exception {
        var r = call(s, "POST", "/api/cases", input(code, symptoms));
        assertEquals(200, r.status, r.body);
        return r.json.path("id").asString();
    }

    Result upload(MockHttpSession s, String id, boolean anonymous) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(20, 10, BufferedImage.TYPE_INT_RGB), "png", out);
        return perform(multipart("/api/cases/" + id + "/files").file(new MockMultipartFile("file", "x.png", "image/png", out.toByteArray()))
                .param("anonymous", "" + anonymous).session(s).with(csrf()));
    }

    void awaitAi(String id, String status) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (db.sql("select status from ai_summaries where case_id=?").param(id).query(String.class).single().equals(status)) return;
            Thread.sleep(50);
        }
        fail("AI summary did not reach " + status);
    }

    String lastToken(String email) {
        var body = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(eq(email), any(), body.capture());
        var m = Pattern.compile("#(\\S+)").matcher(body.getValue());
        assertTrue(m.find());
        return m.group(1);
    }

    void activate(String email) throws Exception {
        assertEquals(200, postJson("/api/auth/password", "{\"token\":\"" + lastToken(email) + "\",\"password\":\"" + PASSWORD + "\"}"));
    }

    MockHttpSession colleague(String email) throws Exception {
        assertEquals(200, call(admin, "POST", "/api/admin/invitations", "{\"email\":\"" + email + "\",\"displayName\":\"Dr Test\"}").status);
        activate(email);
        return session(login(email, PASSWORD, null));
    }

    String currentCode() {
        String secret = db.sql("select totp_secret from users where role='ADMIN'").query(String.class).single();
        return Totp.code(secret, db.sql("select max(totp_last_step, ?) from users where role='ADMIN'")
                .param(Instant.now().getEpochSecond() / 30).query(Long.class).single());
    }

    MockHttpSession loginAdmin() throws Exception {
        assertEquals(200, postJson("/api/auth/login", login("admin@test.ma", PASSWORD, null))); // creates the secret
        return session(login("admin@test.ma", PASSWORD, currentCode()));
    }

    MockHttpSession session(String body) throws Exception {
        var res = mvc.perform(post("/api/auth/login").with(csrf()).contentType("application/json").content(body)).andReturn();
        assertEquals(200, res.getResponse().getStatus());
        return (MockHttpSession) res.getRequest().getSession(false);
    }

    String login(String email, String password, String code) {
        return json.createObjectNode().put("email", email).put("password", password).put("code", code).toString();
    }

    int postJson(String url, String body) throws Exception {
        return perform(post(url).with(csrf()).contentType("application/json").content(body)).status;
    }

    Result call(MockHttpSession s, String method, String url, String body) throws Exception {
        var req = request(HttpMethod.valueOf(method), url).with(csrf());
        if (s != null) req.session(s);
        if (body != null) req.contentType("application/json").content(body);
        return perform(req);
    }

    Result perform(org.springframework.test.web.servlet.RequestBuilder req) throws Exception {
        var res = mvc.perform(req).andReturn().getResponse();
        String body = res.getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        boolean isJson = res.getContentType() != null && res.getContentType().contains("json");
        return new Result(res.getStatus(), body, isJson ? json.readTree(body) : null);
    }
}
