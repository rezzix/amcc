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

    /** Builds a register with the real column titles. Cells: column number, then value. */
    byte[] register(String disease, Object[]... rows) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var book = new org.dhatim.fastexcel.Workbook(out, "test", "1.0")) {
            var sheet = book.newWorksheet("Sheet1");
            var titles = PatientForm.HEADERS.get(disease);
            for (int i = 0; i < titles.size(); i++) sheet.value(0, i, titles.get(i).toUpperCase());
            for (int r = 0; r < rows.length; r++) for (int i = 0; i < rows[r].length; i += 2) {
                int col = (Integer) rows[r][i];
                switch (rows[r][i + 1]) {
                    case java.time.LocalDate d -> { sheet.value(r + 1, col, d); sheet.style(r + 1, col).format("dd/mm/yyyy").set(); }
                    case Number n -> sheet.value(r + 1, col, n);
                    case Object o -> sheet.value(r + 1, col, o.toString());
                }
            }
        }
        return out.toByteArray();
    }

    Result importFile(MockHttpSession s, byte[] file, boolean confirmed) throws Exception {
        return perform(multipart("/api/admin/patients/import").file(new MockMultipartFile("file", "x.xlsx", null, file))
                .param("confirmed", "" + confirmed).session(s).with(csrf()));
    }

    JsonNode patient(String code) throws Exception {
        var found = call(admin, "GET", "/api/admin/patients?q=" + code, null).json.path("items").path(0);
        assertEquals(code, found.path("code").asString());
        return call(admin, "GET", "/api/admin/patients/" + found.path("id").asString(), null).json;
    }

    @Test
    void registersAreImportedWithPrefixes() throws Exception {
        byte[] crohn = register("CROHN",
                new Object[] {0, 4, 1, "Homme ", 3, 1981, 16, "iléo-colique", 19, 11.5, 20, "non mentioné", 35, java.time.LocalDate.of(2012, 3, 5)},
                new Object[] {0, 5}, new Object[] {0, 6, 1, "pas de fiche"},
                new Object[] {0, "378 bis", 1, "f", 3, 19888}, new Object[] {0, "1250,ancienne CI 50 ", 1, "H"},
                new Object[] {0, 1214, 1, "F"}, new Object[] {0, "£%%", 1, "F", 3, "28ans"});
        assertEquals(403, importFile(alice, crohn, true).status);
        var preview = importFile(admin, crohn, false).json;
        assertEquals("CROHN", preview.path("disease").asString());
        assertEquals(5, preview.path("added").asInt());
        assertEquals(2, preview.path("skipped").size());
        assertEquals(0, call(admin, "GET", "/api/admin/patients", null).json.path("total").asInt(), "a preview saves nothing");
        assertEquals(5, importFile(admin, crohn, true).json.path("added").asInt());

        byte[] rch = register("RCH",
                new Object[] {0, 4, 2, "H", 5, 1963, 24, "5asa", 17, "ND"}, new Object[] {0, 402, 2, "F"}, new Object[] {3, "rabat", 5, "20/01/1994"},
                new Object[] {0, 404, 2, "F"}, new Object[] {0, 4, 2, "F", 5, 1962, 24, "5ASA", 17, 250, 3, "salé"});
        assertEquals(1, importFile(admin, rch, true).json.path("merged").asInt());

        var c4 = patient("c4");
        assertEquals("M", c4.path("sex").asString());
        assertEquals("11.5", c4.path("data").path("hb").asString());
        assertEquals("05/03/2012", c4.path("data").path("surgeryYear").asString());
        assertTrue(c4.path("data").path("ferritin").isMissingNode() && !c4.path("toCheck").asBoolean());
        assertTrue(patient("c378bis").path("importNote").asString().contains("19888"));
        assertTrue(patient("c1250").path("importNote").asString().contains("CI 50"));
        assertTrue(patient("c1215").path("toCheck").asBoolean());
        assertEquals(1994, patient("r403").path("birthYear").asInt(), "only the year of a full date is kept");

        var r4 = patient("r4"); // the first row wins, gaps are filled, differences are noted
        assertEquals("M", r4.path("sex").asString());
        assertEquals(1963, r4.path("birthYear").asInt());
        assertEquals("250", r4.path("data").path("calprotectin").asString());
        assertTrue(r4.path("importNote").asString().contains("1962") && !r4.path("importNote").asString().contains("5ASA"));

        var again = importFile(admin, rch, true).json;
        assertEquals(0, again.path("added").asInt());
        assertEquals(4, again.path("existing").asInt());
        assertEquals(400, importFile(admin, "not excel".getBytes(), false).status);
        assertEquals(1, call(admin, "GET", "/api/admin/patients?disease=CROHN&q=ILEO", null).json.path("total").asInt(), "search ignores case and accents");
    }

    @Test
    void mergedFileIsImported() throws Exception {
        var out = new ByteArrayOutputStream();
        Object[][] cells = {{"Code", "Maladie", "Sexe", "Année de naissance", "À vérifier", "Remarques", "Hb initiale"},
                {"c4", "Crohn", "F", 1981, "", "", 11.5}, {"r20", "RCH", "M", 1990, "oui", "à revoir", null}, {"r20", "RCH", "M", 1991, "", "", null}, {"20", "RCH", "M", 1991, "", "", null}};
        try (var book = new org.dhatim.fastexcel.Workbook(out, "test", "1.0")) {
            var sheet = book.newWorksheet("Patients");
            for (int r = 0; r < cells.length; r++) for (int c = 0; c < cells[r].length; c++) {
                if (cells[r][c] instanceof Number n) sheet.value(r, c, n);
                else if (cells[r][c] != null) sheet.value(r, c, cells[r][c].toString());
            }
        }
        var report = importFile(admin, out.toByteArray(), true).json;
        assertEquals(2, report.path("added").asInt());
        assertEquals(2, report.path("skipped").size(), "repeated or missing prefix");
        assertEquals("11.5", patient("c4").path("data").path("hb").asString());
        assertFalse(patient("c4").path("toCheck").asBoolean());
        assertTrue(patient("r20").path("toCheck").asBoolean());
        assertEquals("à revoir", patient("r20").path("importNote").asString());
    }

    @Test
    void newPatientsGetTheNextNumberOfTheirRegister() throws Exception {
        String body = """
                {"code":"%s","sex":"F","birthYear":1980,"data":{"diagnosis":"x"},"toCheck":false}""";
        for (String code : new String[] {"c9", "c12bis", "ci50", "mc3", "s7", "d1"})
            assertEquals(200, call(admin, "POST", "/api/admin/patients", body.formatted(code)).status, code);
        assertEquals(400, call(admin, "POST", "/api/admin/patients", body.formatted("cr4")).status);
        assertEquals("CI", patient("ci50").path("disease").asString());
        var next = new java.util.HashMap<String, Integer>();
        for (var r : call(admin, "GET", "/api/admin/patients/form", null).json.path("registers")) {
            next.put(r.path("prefix").asString(), r.path("next").asInt());
            String code = r.path("prefix").asString() + "900";
            assertTrue(code.matches(PatientForm.CODE), code);
            assertEquals(r.path("disease").asString(), PatientForm.disease(code));
        }
        assertEquals(java.util.Map.of("c", 13, "r", 1, "ci", 51, "mc", 4, "pv", 1, "mo", 1, "s", 8, "ei", 1, "d", 2), next);
    }

    @Test
    void patientsCanBeEditedAndFollowed() throws Exception {
        String body = """
                {"code":"%s","sex":"F","birthYear":1980,"data":{"maintenance":"%s"},"toCheck":false}""";
        assertEquals(400, call(admin, "POST", "/api/admin/patients", body.formatted("x4", "a")).status);
        String id = call(admin, "POST", "/api/admin/patients", body.formatted("r700", "Imurel")).json.path("id").asString();
        assertEquals(409, call(admin, "POST", "/api/admin/patients", body.formatted("r700", "a")).status);
        String url = "/api/admin/patients/" + id;
        assertEquals(200, call(admin, "PUT", url, body.formatted("r700", "Infliximab")).status);
        assertEquals(1, call(admin, "GET", "/api/admin/patients?q=inflix", null).json.path("total").asInt());
        assertEquals(400, call(admin, "PUT", url, body.replace("maintenance", "unknown").formatted("r700", "a")).status);
        assertEquals(200, call(admin, "POST", url + "/notes", "{\"day\":\"2026-12-01\",\"body\":\"Va bien\"}").status);
        var seen = call(admin, "GET", url, null).json;
        assertEquals("Va bien", seen.path("notes").path(0).path("body").asString());
        assertEquals(403, call(alice, "GET", url, null).status);
        assertEquals(403, call(alice, "GET", "/api/admin/patients", null).status);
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
