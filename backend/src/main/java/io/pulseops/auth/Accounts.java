package io.pulseops.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
class Accounts {
    private final JdbcClient db;
    private final BCryptPasswordEncoder passwords;
    private final JwtEncoder tokens;
    private final Semaphore passwordSlots = new Semaphore(4);
    private final String dummyHash;

    Accounts(JdbcClient db, BCryptPasswordEncoder passwords, JwtEncoder tokens) {
        this.db = db;
        this.passwords = passwords;
        this.tokens = tokens;
        dummyHash = passwords.encode(UUID.randomUUID().toString());
    }

    record Credentials(@NotNull @Pattern(regexp = "[a-z0-9][a-z0-9-]{2,39}") String workspace,
                       @NotBlank @Email @Size(max = 254) String email,
                       @NotNull @Size(min = 12, max = 72) String password) {}
    record Member(@NotBlank @Email @Size(max = 254) String email,
                  @NotNull @Size(min = 12, max = 72) String password) {}
    record Account(UUID id, UUID workspaceId, String hash, String role) {}
    record Session(String token, String workspace, String role) {}

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Session register(@Valid @RequestBody Credentials request) {
        String hash = encode(request.password());
        var account = new Account(UUID.randomUUID(), UUID.randomUUID(), hash, "OWNER");
        try {
            db.sql("insert into workspace (id, name) values (?, ?)").params(account.workspaceId(), request.workspace()).update();
            insert(account, request.email());
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Workspace name is already taken");
        }
        return issue(account, request.workspace());
    }

    @PostMapping("/login")
    Session login(@Valid @RequestBody Credentials request) {
        requirePasswordBytes(request.password());
        var account = db.sql("""
            select a.id, a.workspace_id, a.password_hash, a.role
            from account a join workspace w on w.id = a.workspace_id
            where w.name = ? and a.email = ?
            """).params(request.workspace(), normalize(request.email()))
            .query((rs, row) -> new Account(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                    rs.getString(3), rs.getString(4))).optional();
        boolean matches = passwordWork(() -> passwords.matches(request.password(), account.map(Account::hash).orElse(dummyHash)));
        if (!matches || account.isEmpty()) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        return issue(account.orElseThrow(), request.workspace());
    }

    @PostMapping("/members")
    @ResponseStatus(HttpStatus.CREATED)
    void addMember(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody Member request) {
        Tenant tenant = Tenant.from(jwt);
        if (!tenant.role().equals("OWNER")) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        try {
            insert(new Account(UUID.randomUUID(), tenant.id(), encode(request.password()), "OPERATOR"), request.email());
        } catch (DuplicateKeyException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Email is already registered in this workspace");
        }
    }

    private void insert(Account account, String email) {
        db.sql("insert into account (id, workspace_id, email, password_hash, role) values (?, ?, ?, ?, ?)")
            .params(account.id(), account.workspaceId(), normalize(email), account.hash(), account.role()).update();
    }

    private Session issue(Account account, String workspace) {
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("pulseops").issuedAt(now).expiresAt(now.plusSeconds(1800))
            .subject(account.id().toString()).claim("workspace", account.workspaceId().toString()).claim("role", account.role()).build();
        var jwt = tokens.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims));
        return new Session(jwt.getTokenValue(), workspace, account.role());
    }

    private String encode(String password) {
        requirePasswordBytes(password);
        return passwordWork(() -> passwords.encode(password));
    }

    private static void requirePasswordBytes(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password exceeds 72 UTF-8 bytes");
    }

    private <T> T passwordWork(Supplier<T> work) {
        if (!passwordSlots.tryAcquire()) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        try { return work.get(); }
        finally { passwordSlots.release(); }
    }

    private static String normalize(String email) { return email.toLowerCase(Locale.ROOT); }
}
