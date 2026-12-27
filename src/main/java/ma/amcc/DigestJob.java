package ma.amcc;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** The specialist's summary email, at the time chosen in Administration > Réglages. */
@Component
class DigestJob {
    static final ZoneId ZONE = ZoneId.of("Africa/Casablanca");
    private static final DateTimeFormatter SQL_DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    record Schedule(String digestFrequency, int digestDay, String digestTime) {}
    record Line(String code, String status, String priority, boolean adminUnread) {}

    private final JdbcClient db;
    private final MailService mail;
    private final AppProps props;

    DigestJob(JdbcClient db, MailService mail, AppProps props) {
        this.db = db;
        this.mail = mail;
        this.props = props;
    }

    @Scheduled(cron = "0 * * * * *")
    void run() {
        run(ZonedDateTime.now(ZONE));
    }

    /** Compares with the last sending rather than the exact minute, so a summary missed while the server was off is sent at startup. */
    void run(ZonedDateTime now) {
        var s = db.sql("select digest_frequency, digest_day, digest_time from settings").query(Schedule.class).single();
        int due = db.sql("update settings set digest_last_sent=? where digest_last_sent < ?")
                .params(utc(now), utc(lastDue(now, s))).update();
        if (due == 0) return;
        String text = text();
        if (text == null) return;
        db.sql("select email from users where role='ADMIN' and status='ACTIVE'").query(String.class).list()
                .forEach(to -> mail.send(to, "AMCC : résumé de vos dossiers", text));
    }

    static ZonedDateTime lastDue(ZonedDateTime now, Schedule s) {
        boolean weekly = s.digestFrequency().equals("WEEKLY");
        var due = now.with(LocalTime.parse(s.digestTime()));
        if (weekly) due = due.with(TemporalAdjusters.previousOrSame(DayOfWeek.of(s.digestDay())));
        return !due.isAfter(now) ? due : weekly ? due.minusWeeks(1) : due.minusDays(1);
    }

    /** Null when nothing is waiting: no email is sent. */
    private String text() {
        var lines = db.sql("""
                select code, status, priority, admin_unread from cases
                where status='SUBMITTED' or (admin_unread and status<>'DRAFT')
                order by case priority when 'HIGH' then 0 when 'NORMAL' then 1 else 2 end, submitted_at""").query(Line.class).list();
        if (lines.isEmpty()) return null;
        var out = new ArrayList<String>(List.of("Bonjour,"));
        section(out, "En attente de votre avis", lines.stream().filter(l -> l.status().equals("SUBMITTED")).toList());
        section(out, "Nouveaux messages sur d'autres dossiers", lines.stream().filter(l -> !l.status().equals("SUBMITTED")).toList());
        out.add(props.baseUrl() + "/dossiers");
        out.add("Pour protéger les patients, aucun détail clinique ne figure dans cet e-mail.");
        out.add("AMCC");
        return String.join("\n\n", out);
    }

    private static void section(List<String> out, String title, List<Line> lines) {
        if (lines.isEmpty()) return;
        var sb = new StringBuilder(title + " (" + lines.size() + ") :");
        for (var l : lines) sb.append("\n- ").append(l.code()).append(l.priority().equals("HIGH") ? " (prioritaire)" : "")
                .append(l.adminUnread() && l.status().equals("SUBMITTED") ? " : nouveau" : "");
        out.add(sb.toString());
    }

    private static String utc(ZonedDateTime t) {
        return t.withZoneSameInstant(ZoneOffset.UTC).format(SQL_DATE);
    }
}
