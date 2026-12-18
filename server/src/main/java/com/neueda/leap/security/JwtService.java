// SECURITY: creates and checks JWT sign-in tokens.
// A JWT is a signed string the client sends with every request ("Authorization: Bearer <token>").
// It holds the username + role, expires after a set time (BR-03), and can be revoked on sign-out.
package com.neueda.leap.security;

import com.neueda.leap.model.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class JwtService {

    // A freshly created token and when it stops working.
    public record IssuedToken(String value, LocalDateTime expiresAt) {}

    private final SecretKey key;
    private final long expirationMinutes;
    private final JdbcTemplate jdbcTemplate;

    public JwtService(@Value("${app.jwt.secret}") String secret,
                      @Value("${app.jwt.expiration-minutes}") long expirationMinutes,
                      JdbcTemplate jdbcTemplate) {
        if (secret == null || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("app.jwt.secret must be explicitly configured with at least 32 bytes");
        }
        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.expirationMinutes = expirationMinutes;
        this.jdbcTemplate = jdbcTemplate;
    }

    // Build a signed token for a user who just signed in.
    public IssuedToken generateToken(User user) {
        Instant now = Instant.now();
        Instant expiry = now.plus(expirationMinutes, ChronoUnit.MINUTES);
        String token = Jwts.builder()
                .id(UUID.randomUUID().toString())      // unique id, lets us revoke this one token
                .subject(user.getUsername())
                .claim("role", user.getRole().name())
                .issuedAt(Date.from(now))
                .expiration(Date.from(expiry))
                .signWith(key)
                .compact();
        return new IssuedToken(token, LocalDateTime.ofInstant(expiry, ZoneId.systemDefault()));
    }

    // Returns the token's contents if it is genuine, not expired and not revoked; otherwise empty.
    public Optional<Claims> validate(String token) {
        try {
            Claims claims = Jwts.parser().verifyWith(key).build()
                    .parseSignedClaims(token).getPayload();
                boolean revoked = jdbcTemplate.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM jwt_revocations WHERE token_id = ? AND expires_at > CURRENT_TIMESTAMP)",
                    Boolean.class,
                    claims.getId());
                return Boolean.TRUE.equals(revoked) ? Optional.empty() : Optional.of(claims);
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // Sign-out: make this token unusable straight away, even though it has not expired yet.
    public void revoke(String token) {
        validate(token).ifPresent(claims -> {
            jdbcTemplate.update(
                "INSERT INTO jwt_revocations (token_id, expires_at) VALUES (?, ?) "
                    + "ON CONFLICT (token_id) DO UPDATE SET expires_at = EXCLUDED.expires_at",
                claims.getId(), Timestamp.from(claims.getExpiration().toInstant()));
            jdbcTemplate.update("DELETE FROM jwt_revocations WHERE expires_at <= CURRENT_TIMESTAMP");
        });
    }
}
