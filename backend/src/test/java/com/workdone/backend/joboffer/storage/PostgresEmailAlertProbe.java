package com.workdone.backend.joboffer.storage;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.workdone.backend.common.model.JobOfferRecord;
import com.workdone.backend.joboffer.ingestion.email.IndeedJobAlertParser;
import com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.CompletedAlert;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.Completion;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.ConflictCounts;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.MessageKey;
import com.workdone.backend.joboffer.storage.JdbcEmailAlertStore.ProcessingResult;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static com.workdone.backend.joboffer.ingestion.email.EmailAlertParser.Outcome.*;

public final class PostgresEmailAlertProbe {
    private static final String MAILBOX = "fixture-indeed";
    private static final String SENDER = "donotreply@jobalert.indeed.com";
    private static final String LISTING = "https://pl.indeed.com/viewjob?jk=";
    private static final String FIRST = "09b9000000000001";
    private static final IndeedJobAlertParser PARSER = new IndeedJobAlertParser();

    private final JdbcTemplate jdbc;
    private final JdbcEmailAlertStore alerts;
    private final JdbcOfferStore offers;
    private final TransactionTemplate transactions;

    private PostgresEmailAlertProbe(AnnotationConfigApplicationContext context) {
        jdbc = context.getBean(JdbcTemplate.class);
        alerts = context.getBean(JdbcEmailAlertStore.class);
        offers = context.getBean(JdbcOfferStore.class);
        transactions = new TransactionTemplate(context.getBean(JdbcTransactionManager.class));
    }

    public static void main(String[] args) throws Exception {
        var env = System.getenv();
        var source = new DriverManagerDataSource("jdbc:postgresql://" + env.get("DB_HOST") + ":"
                + env.get("DB_PORT") + "/" + env.get("DB_NAME"), env.get("DB_USERNAME"), env.get("DB_PASSWORD"));
        try (var context = new AnnotationConfigApplicationContext()) {
            var jdbc = new JdbcTemplate(source);
            context.registerBean(JdbcTemplate.class, () -> jdbc);
            context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(source));
            context.registerBean(JdbcOfferStore.class, () -> new JdbcOfferStore(jdbc, new ObjectMapper(), null));
            context.register(Transactions.class, JdbcEmailAlertStore.class);
            context.refresh();
            var probe = new PostgresEmailAlertProbe(context);
            if (args.length == 1 && args[0].equals("restart")) {
                probe.restart();
                System.out.println("Email alerts and incomplete leads survived restart.");
                return;
            }
            probe.outcomesAndReplay();
            probe.metadataAndHistory();
            probe.identityCollisions();
            probe.concurrentMessages();
            probe.rollback();
            probe.existingIdentities();
            probe.concurrentOffer();
            System.out.println("Email alert PostgreSQL probe passed (deduplication, concurrency, rollback and identities).");
        }
    }

    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    private void outcomesAndReplay() {
        var key = key("synthetic-alert-1");
        var parsed = alert(card(FIRST, "Java Engineer", "Demo", "Warsaw"));
        check(alerts.findProcessed(key).isEmpty(), "New message was already processed");
        check(PARSER.parseCompleted("other@example.test", null).isEmpty(), "Rejected sender produced a terminal result");
        check(alerts.complete(key, parsed).equals(new Completion(true, new ProcessingResult(PARSED, 1, 1, 0, 0, 0))),
                "First message did not save its lead");
        check(alerts.complete(key, alert(null)).equals(new Completion(false, new ProcessingResult(PARSED, 1, 1, 0, 0, 0))),
                "Duplicate message replaced the original result");
        check(count("""
                SELECT count(*) FROM email_alert_message WHERE mailbox_key=? AND parser_version=?
                AND message_id_sha256=encode(sha256(convert_to(?, 'UTF8')), 'hex') AND processed_at <= now()
                """, MAILBOX, IndeedJobAlertParser.VERSION, "synthetic-alert-1") == 1, "Message digest or timestamp was not saved");

        var replay = MessageKey.forGmail(MAILBOX, "synthetic-alert-1", IndeedJobAlertParser.VERSION + 1);
        check(alerts.findProcessed(replay).isEmpty() && alerts.complete(replay, parsed)
                .equals(new Completion(true, new ProcessingResult(PARSED, 1, 0, 1, 0, 0))), "Parser version did not allow replay");
        var otherMailbox = MessageKey.forGmail("fixture-other", "synthetic-alert-1", IndeedJobAlertParser.VERSION);
        check(alerts.complete(otherMailbox, parsed).equals(new Completion(true, new ProcessingResult(PARSED, 1, 0, 1, 0, 0))),
                "Mailbox was not part of the message identity or leads were scoped to one mailbox");
        check(alerts.complete(key("synthetic-no-leads"), alert("<p>Empty alert</p>")).result()
                .equals(new ProcessingResult(NO_LEADS, 0, 0, 0, 0, 0)), "Empty HTML got the wrong outcome");
        check(alerts.complete(key("synthetic-unsupported"), alert(null)).result()
                .equals(new ProcessingResult(UNSUPPORTED_MIME, 0, 0, 0, 0, 0)), "Unsupported MIME got the wrong outcome");

        check(alerts.complete(key("synthetic-conflicting-lead"), alert(card(FIRST, "Java Engineer", "Other", "Warsaw")))
                .result().equals(new ProcessingResult(PARSED, 1, 0, 0, 0, 1, new ConflictCounts(0, 0, 1, 0, 0))), "Contradictory observation was accepted");
        check(count("""
                SELECT count(*) FROM email_alert_lead WHERE external_id=? AND canonical_url=? AND title='Java Engineer'
                AND company='Demo' AND location='Warsaw' AND state='UNVERIFIED_INCOMPLETE'
                """, FIRST, LISTING + FIRST) == 1, "Initial observation or canonical URL was lost");
    }

    private void metadataAndHistory() {
        String id = "09b9000000000010";
        jdbc.update("""
                INSERT INTO email_alert_lead(provider_namespace, external_id, canonical_url, title)
                VALUES ('indeed', ?, ?, 'Java Engineer')
                """, id, LISTING + id);
        var company = alert(card(id, "Java Engineer", "Demo", ""));
        check(alerts.complete(key("company"), company).result().duplicateCount() == 1, "Missing company");
        check(count("""
                SELECT count(*) FROM email_alert_lead WHERE external_id=? AND company='Demo' AND location IS NULL
                    AND first_observed_at=last_observed_at
                """, id) == 1, "First observation of historical lead");
        var partial = alerts.complete(key("location"), alert(card(id, "Java Engineer", "Other", "Warsaw")));
        check(partial.result().reasons().equals(new ConflictCounts(0, 0, 1, 0, 0)), "Company conflict");
        for (String name : List.of("missing", "same")) {
            var parsed = name.equals("missing") ? alert(card(id, "Java Engineer", null, null))
                    : alert(card(id, "Java Engineer", "Demo", "Warsaw"));
            check(alerts.complete(key(name), parsed).result().duplicateCount() == 1, "Compatible metadata");
        }
        var changed = alerts.complete(key("changed"), alert(card(id, "Kotlin", "Other", "Paris")));
        check(changed.result().equals(new ProcessingResult(PARSED, 1, 0, 0, 0, 1,
                new ConflictCounts(0, 1, 1, 1, 0))), "Reasons counted as separate leads");
        var snapshot = jdbc.queryForMap("SELECT * FROM email_alert_lead WHERE external_id=?", id);
        check(alerts.complete(key("changed"), company).equals(new Completion(false, changed.result()))
                && snapshot.equals(jdbc.queryForMap("SELECT * FROM email_alert_lead WHERE external_id=?", id)),
                "Replay changed history or counters");
        check(count("""
                SELECT count(*) FROM email_alert_lead l JOIN (
                    SELECT obs.provider_namespace, obs.external_id, min(m.processed_at) AS first_seen, max(m.processed_at) AS last_seen
                    FROM email_alert_observation obs JOIN email_alert_message m USING (mailbox_key, message_id_sha256, parser_version)
                    GROUP BY obs.provider_namespace, obs.external_id HAVING count(*)=5
                ) o USING (provider_namespace, external_id)
                WHERE external_id=? AND title='Java Engineer' AND company='Demo' AND location='Warsaw'
                    AND first_observed_at=first_seen AND last_observed_at=last_seen AND last_seen>first_seen
                """, id) == 1, "History, identity or metadata changed");
        jdbc.update("UPDATE email_alert_lead SET last_observed_at='2100-01-01 UTC' WHERE external_id=?", id);
        alerts.complete(key("older"), company);
        check(count("SELECT count(*) FROM email_alert_lead WHERE external_id=? AND last_observed_at='2100-01-01 UTC'", id) == 1,
                "Last observation moved backwards");
    }

    private void identityCollisions() {
        String id = "09b9000000000011", other = "09b9000000000012";
        jdbc.update("""
                INSERT INTO email_alert_lead(provider_namespace, external_id, canonical_url, title)
                VALUES ('indeed', ?, ?, 'Java Engineer')
                """, id, LISTING + other);
        var collision = alerts.complete(key("collision"), alert(card(id, "Java Engineer", "Demo", "Warsaw")
                + card(other, "Java Engineer", "Demo", "Warsaw")));
        check(collision.result().conflictCount() == 2 && collision.result().reasons().identity() == 2
                && count("SELECT count(*) FROM email_alert_observation WHERE external_id IN (?, ?)", id, other) == 0
                && count("SELECT count(*) FROM email_alert_lead WHERE external_id=? AND company IS NULL AND last_observed_at IS NULL", id) == 1,
                "ID or URL collision attached to an unrelated lead");
    }

    private void concurrentMessages() throws Exception {
        String id = "09b9000000000002";
        var start = new CountDownLatch(1);
        List<Future<Completion>> attempts = new ArrayList<>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var message : List.of("synthetic-race-a", "synthetic-race-a", "synthetic-race-b")) {
                attempts.add(workers.submit(() -> {
                    start.await();
                    var parsed = message.endsWith("a") ? alert(card(id, "Concurrent lead", "Demo", ""))
                            : alert(card(id, "Concurrent lead", "", "Warsaw"));
                    return alerts.complete(key(message), parsed);
                }));
            }
            start.countDown();
            var results = new ArrayList<ProcessingResult>();
            for (var attempt : attempts) {
                var completion = attempt.get(10, TimeUnit.SECONDS);
                if (completion.newlyProcessed()) results.add(completion.result());
            }
            check(results.size() == 2 && results.stream().mapToInt(ProcessingResult::insertedCount).sum() == 1
                    && results.stream().mapToInt(ProcessingResult::duplicateCount).sum() == 1,
                    "Concurrent attempts did not complete two messages with one lead");
        }
        check(count("SELECT count(*) FROM email_alert_lead WHERE external_id=? AND company='Demo' AND location='Warsaw'", id) == 1
                && count("SELECT count(*) FROM email_alert_observation WHERE external_id=?", id) == 2,
                "Concurrent lead or optional fields were not saved correctly");
    }

    private void rollback() {
        var key = MessageKey.forGmail("fixture-rollback", "synthetic-alert-rollback", IndeedJobAlertParser.VERSION);
        String first = "09b9000000000003", second = "09b9000000000004";
        String known = "09b9000000000013";
        jdbc.update("""
                INSERT INTO email_alert_lead(provider_namespace, external_id, canonical_url, title)
                VALUES ('indeed', ?, ?, 'Known')
                """, known, LISTING + known);
        var alert = alert(card(known, "Known", "Demo", "Warsaw") + card(first, "First lead", null, null) + card(second, "Second lead", null, null));
        jdbc.execute("ALTER TABLE email_alert_message ADD CONSTRAINT fixture_reject_completion CHECK (mailbox_key <> 'fixture-rollback')");
        try {
            alerts.complete(key, alert);
            throw new AssertionError("Forced completion failure did not occur");
        } catch (DataIntegrityViolationException expected) {
            check(alerts.findProcessed(key).isEmpty(), "Failed completion remained processed");
            check(count("SELECT count(*) FROM email_alert_observation WHERE mailbox_key=?", key.mailboxKey()) == 0
                    && count("""
                        SELECT count(*) FROM email_alert_lead WHERE external_id=? AND company IS NULL AND location IS NULL
                        AND first_observed_at IS NULL AND last_observed_at IS NULL
                        """, known) == 1, "History or enrichment survived rollback");
            check(count("SELECT count(*) FROM email_alert_lead WHERE external_id IN (?, ?)", first, second) == 0,
                    "Lead writes survived failed message completion");
        } finally {
            jdbc.execute("ALTER TABLE email_alert_message DROP CONSTRAINT fixture_reject_completion");
        }
        check(alerts.complete(key, alert).equals(new Completion(true, new ProcessingResult(PARSED, 3, 2, 1, 0, 0))),
                "Failed message could not be retried");
    }

    private void existingIdentities() {
        String byId = "09b9000000000005", byUrl = "09b9000000000006", split = "09b9000000000007";
        var existing = offers.observe(fullOffer(byId, "https://pl.indeed.com/rc/clk/dl?jk=" + byId));
        offers.observe(fullOffer(null, "https://PL.Indeed.com/viewjob?jk=" + byUrl));
        offers.observe(fullOffer(split, "https://pl.indeed.com/rc/clk/dl?jk=" + split));
        offers.observe(fullOffer("09b9000000000008", LISTING + split));
        String ambiguous = "09b9000000000009", wrongId = "09b900000000000a";
        var oneAlias = offers.observe(fullOffer(null, LISTING + ambiguous));
        var otherAlias = offers.observe(fullOffer(null, "https://jobs.test/email-fixture/other-alias"));
        jdbc.update("INSERT INTO offer_url_alias VALUES (?, ?, ?)", "HTTPS://PL.INDEED.COM/viewjob?jk=" + ambiguous,
                LISTING + ambiguous, otherAlias.offerId());
        offers.observe(fullOffer("09b900000000000b", LISTING + wrongId));

        long revisions = count("SELECT count(*) FROM offer_content_revision");
        long aliases = count("SELECT count(*) FROM offer_url_alias");
        long offersBefore = count("SELECT count(*) FROM offer_lifecycle");
        long providerKeys = count("SELECT count(*) FROM offer_provider_identity");
        var parsed = alert(card(byId, "Incomplete title", null, null) + card(byUrl, "URL alias", null, null)
                + card(split, "Split ownership", null, null) + card(ambiguous, "Ambiguous alias", null, null)
                + card(wrongId, "Conflicting provider ID", null, null));
        check(alerts.complete(key("synthetic-full-offers"), parsed).result()
                .equals(new ProcessingResult(PARSED, 5, 0, 0, 2, 3, new ConflictCounts(3, 0, 0, 0, 0))), "Full offer identities or conflicts were misclassified");
        check(count("SELECT count(*) FROM offer_content_revision") == revisions
                && count("SELECT count(*) FROM offer_url_alias") == aliases
                && count("SELECT count(*) FROM offer_provider_identity") == providerKeys
                && count("SELECT count(*) FROM offer_lifecycle") == offersBefore
                && count("SELECT count(*) FROM offer_lifecycle WHERE offer_id IN (?, ?)", existing.offerId(), oneAlias.offerId()) == 2,
                "Alert modified full offer storage");
    }

    private void concurrentOffer() throws Exception {
        String id = "09b900000000000c";
        var message = key("synthetic-concurrent-full");
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempt = transactions.execute(status -> {
                offers.observe(fullOffer(id, LISTING + id));
                var completion = workers.submit(() -> alerts.complete(message, alert(card(id, "Incomplete", null, null))));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (System.nanoTime() < deadline && !completion.isDone()) {
                    if (count("SELECT count(*) FROM pg_locks WHERE locktype='advisory' AND NOT granted") > 0) return completion;
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
                }
                throw new AssertionError("Alert did not wait for the full offer transaction");
            });
            check(attempt.get(10, TimeUnit.SECONDS).result().equals(new ProcessingResult(PARSED, 1, 0, 0, 1, 0)),
                    "Concurrent alert missed the newly committed full offer");
        }
    }

    private void restart() {
        check(alerts.findProcessed(key("synthetic-no-leads")).orElseThrow().outcome() == NO_LEADS
                && alerts.findProcessed(key("synthetic-unsupported")).orElseThrow().outcome() == UNSUPPORTED_MIME,
                "Terminal results were lost after restart");
        var parsed = alert(card(FIRST, "Java Engineer", "Demo", "Warsaw"));
        check(alerts.complete(key("synthetic-alert-1"), parsed)
                .equals(new Completion(false, new ProcessingResult(PARSED, 1, 1, 0, 0, 0))), "Original result was lost after restart");
        check(alerts.complete(key("synthetic-after-restart"), parsed)
                .equals(new Completion(true, new ProcessingResult(PARSED, 1, 0, 1, 0, 0))), "Lead was lost after restart");
    }

    private static JobOfferRecord fullOffer(String id, String url) {
        return JobOfferRecord.builder().externalId(id).sourcePlatform("Indeed").sourceUrl(url)
                .title("Full synthetic offer").rawDescription("A full description from another source.").build();
    }

    private static MessageKey key(String id) { return MessageKey.forGmail(MAILBOX, id, IndeedJobAlertParser.VERSION); }

    private static CompletedAlert alert(String html) { return PARSER.parseCompleted(SENDER, html).orElseThrow(); }

    private static String card(String id, String title, String company, String location) {
        String metadata = company == null ? "" : "<tr><td><p>" + company + "</p><p>" + location + "</p></td></tr>";
        return "<table><tr><td><h2><a class='strong-text-link' href='https://pl.indeed.com/rc/clk/dl?jk="
                + id + "&amp;tracking=discarded'>" + title + "</a></h2></td></tr>" + metadata + "</table>";
    }

    private long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }

    private static void check(boolean passed, String message) { if (!passed) throw new AssertionError(message); }
}
