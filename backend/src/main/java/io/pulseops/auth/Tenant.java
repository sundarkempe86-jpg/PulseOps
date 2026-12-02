package io.pulseops.auth;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public record Tenant(UUID id, String role) {
    public static Tenant from(Jwt principal) {
        return new Tenant(UUID.fromString(principal.getClaimAsString("workspace")), principal.getClaimAsString("role"));
    }
}
