package io.pulseops.monitor;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class Monitoring {
    private final JdbcClient db;
    private final TransactionTemplate transaction;
    private final Probe probe;

    Monitoring(JdbcClient db, TransactionTemplate transaction, Probe probe) {
        this.db = db;
        this.transaction = transaction;
        this.probe = probe;
    }

    record Job(UUID workspace, UUID monitor, String url) {}

    @Scheduled(fixedDelayString = "${pulseops.polling-delay}", initialDelayString = "${pulseops.polling-delay}")
    void poll() throws InterruptedException, ExecutionException {
        UUID lease = UUID.randomUUID();
        List<Job> jobs = db.sql("""
            with due as (
                select workspace_id, id from monitor where next_check <= now()
                order by next_check limit 8 for update skip locked
            )
            update monitor m set lease = ?, next_check = now() + interval '30 seconds'
            from due where m.workspace_id = due.workspace_id and m.id = due.id
            returning m.workspace_id, m.id, m.url
            """).param(lease).query((rs, row) ->
            new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3))).list();
        if (jobs.isEmpty()) return;
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var checks = jobs.stream().map(job -> workers.submit(() -> {
                Probe.Result result = probe.check(job.url());
                transaction.executeWithoutResult(status -> record(job, lease, result));
            })).toList();
            for (var check : checks) check.get();
        }
    }

    private void record(Job job, UUID lease, Probe.Result result) {
        var failures = db.sql("""
            update monitor set state = ?, failures = case when ? then 0 else least(failures + 1, 2) end,
                lease = null, next_check = now() + interval '30 seconds'
            where workspace_id = ? and id = ? and lease = ? returning failures
            """).params(result.healthy() ? "UP" : "DOWN", result.healthy(), job.workspace(), job.monitor(), lease)
            .query(Integer.class).optional();
        if (failures.isEmpty()) return;
        db.sql("""
            insert into check_result (workspace_id, monitor_id, healthy, latency_ms, http_status)
            values (:workspace, :monitor, :healthy, :latency, :status)
            """).param("workspace", job.workspace()).param("monitor", job.monitor())
            .param("healthy", result.healthy()).param("latency", result.latencyMs())
            .param("status", result.status(), java.sql.Types.INTEGER).update();
        if (result.healthy()) {
            db.sql("""
                update incident set state = 'RESOLVED', resolved_at = now()
                where workspace_id = ? and monitor_id = ? and state <> 'RESOLVED'
                """).params(job.workspace(), job.monitor()).update();
        } else if (failures.orElseThrow() == 2) {
            db.sql("""
                insert into incident (workspace_id, id, monitor_id, state) values (?, ?, ?, 'OPEN')
                on conflict (workspace_id, monitor_id) where state <> 'RESOLVED' do nothing
                """).params(job.workspace(), UUID.randomUUID(), job.monitor()).update();
        }
    }
}
