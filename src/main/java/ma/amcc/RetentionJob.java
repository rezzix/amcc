package ma.amcc;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes closed cases, with their files and messages, once the retention period has passed. 0 days = keep. */
@Component
class RetentionJob {
    private final JdbcClient db;
    private final Audit audit;

    RetentionJob(JdbcClient db, Audit audit) {
        this.db = db;
        this.audit = audit;
    }

    @Scheduled(cron = "0 30 3 * * *")
    void run() {
        db.sql("delete from tokens where expires_at < datetime('now', '-30 days')").update();
        db.sql("""
                delete from cases where (select retention_days from settings) > 0 and status='CLOSED'
                  and closed_at < datetime('now', '-' || (select retention_days from settings) || ' days') returning code""")
                .query(String.class).list().forEach(code -> audit.log(null, "CASE_EXPIRED", null, code));
    }
}
