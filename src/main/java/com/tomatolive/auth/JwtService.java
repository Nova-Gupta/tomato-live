package com.tomatolive.auth;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

@Service
public class JwtService {
    private final SecretKey key;

    public JwtService(@Value("${app.jwt-secret}") String secret) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isBlank()) {
            // no secret configured: use a random one, so tokens stop working after a restart
            bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
        }
        this.key = Keys.hmacShaKeyFor(bytes);
    }

    public String issue(String userId, String role) {
        return Jwts.builder().subject(userId).claim("role", role)
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plus(Duration.ofHours(24))))
                .signWith(key).compact();
    }

    public Principal verify(String token) {
        Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        return new Principal(c.getSubject(), c.get("role", String.class));
    }
}
