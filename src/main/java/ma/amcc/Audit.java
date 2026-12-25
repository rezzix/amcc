package ma.amcc;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Access log. Never put clinical content in {@code detail}. */
@Component
class Audit {
    private final JdbcClient db;

    Audit(JdbcClient db) {
        this.db = db;
    }

    void log(UUID userId, String action, UUID caseId, String detail) {
        db.sql("insert into audit_log(user_id, action, case_id, detail) values (?, ?, ?, ?)")
                .params(java.util.Arrays.asList(userId, action, caseId, detail)).update();
    }
}
