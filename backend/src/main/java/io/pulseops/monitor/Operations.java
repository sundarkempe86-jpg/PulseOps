package io.pulseops.monitor;

import io.pulseops.auth.Tenant;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class Operations {
    private final JdbcClient db;

    Operations(JdbcClient db) { this.db = db; }

    record NewMonitor(@NotBlank @Size(max = 80) String name, @NotBlank @Size(max = 1000) String url) {}
    record Monitor(UUID id, String name, String url, String state) {}
    record Incident(UUID id, String monitor, String state, Instant openedAt, Instant acknowledgedAt, Instant resolvedAt) {}
    record Hour(Instant hour, int checks, int successful, int latencyMs) {}
    record Dashboard(List<Monitor> monitors, List<Incident> incidents, List<Hour> hours) {}

    @GetMapping("/dashboard")
    Dashboard dashboard(@AuthenticationPrincipal Jwt jwt) {
        UUID tenant = Tenant.from(jwt).id();
        var monitors = db.sql("select id, name, url, state from monitor where workspace_id = ? order by name, id")
            .param(tenant).query(Monitor.class).list();
        var incidents = db.sql("""
            select i.id, m.name as monitor, i.state, i.opened_at, i.acknowledged_at, i.resolved_at
            from incident i join monitor m on m.workspace_id = i.workspace_id and m.id = i.monitor_id
            where i.workspace_id = ?
            order by (i.state = 'RESOLVED'), i.opened_at desc limit 100
            """).param(tenant).query((rs, row) -> new Incident(rs.getObject(1, UUID.class),
                rs.getString(2), rs.getString(3), instant(rs.getTimestamp(4)),
                instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6)))).list();
        var hours = db.sql("""
            select date_trunc('hour', checked_at, 'UTC') as hour, count(*) as checks,
                count(*) filter (where healthy) as successful,
                coalesce(round(avg(latency_ms) filter (where healthy)), 0) as latency_ms
            from check_result where workspace_id = ? and checked_at >= now() - interval '24 hours'
            group by 1 order by 1
            """).param(tenant).query((rs, row) -> new Hour(rs.getTimestamp(1).toInstant(),
                rs.getInt(2), rs.getInt(3), rs.getInt(4))).list();
        return new Dashboard(monitors, incidents, hours);
    }

    @PostMapping("/monitors")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Monitor create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody NewMonitor request) {
        UUID tenant = Tenant.from(jwt).id();
        Target target;
        try { target = Target.parse(request.url().strip()); }
        catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Use a public HTTP(S) DNS URL on its default port, without credentials, query or fragment");
        }
        db.sql("select id from workspace where id = ? for update").param(tenant).query(UUID.class).single();
        int count = db.sql("select count(*) from monitor where workspace_id = ?").param(tenant).query(Integer.class).single();
        if (count >= 20) throw new ResponseStatusException(HttpStatus.CONFLICT, "Workspace monitor limit is 20");
        var monitor = new Monitor(UUID.randomUUID(), request.name().strip(), target.uri().toASCIIString(), "PENDING");
        db.sql("insert into monitor (workspace_id, id, name, url) values (?, ?, ?, ?)")
            .params(tenant, monitor.id(), monitor.name(), monitor.url()).update();
        return monitor;
    }

    @DeleteMapping("/monitors/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        if (!Tenant.from(jwt).role().equals("OWNER")) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (db.sql("delete from monitor where workspace_id = ? and id = ?").params(Tenant.from(jwt).id(), id).update() == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }

    @PostMapping("/incidents/{id}/acknowledge")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledge(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        UUID tenant = Tenant.from(jwt).id();
        int updated = db.sql("""
            update incident set state = 'ACKNOWLEDGED', acknowledged_at = coalesce(acknowledged_at, now())
            where workspace_id = ? and id = ? and state in ('OPEN', 'ACKNOWLEDGED')
            """).params(tenant, id).update();
        if (updated > 0) return;
        boolean exists = db.sql("select exists (select 1 from incident where workspace_id = ? and id = ?)")
            .params(tenant, id).query(Boolean.class).single();
        throw new ResponseStatusException(exists ? HttpStatus.CONFLICT : HttpStatus.NOT_FOUND);
    }

    private static Instant instant(java.sql.Timestamp value) { return value == null ? null : value.toInstant(); }
}
