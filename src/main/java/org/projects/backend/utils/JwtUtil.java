package org.projects.backend.utils;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

@Component
public final class JwtUtil {
    public static final long JWT_TTL = 14L * 86400_000;
    private final SecretKey key;
    private final JwtParser parser;

    public record Session(int uid, int version, String jti, long expiresMs, boolean bearer) {}

    public JwtUtil(@Value("${jwt.key}") String secret) {
        byte[] bytes = Base64.getDecoder().decode(secret);
        if (bytes.length < 32) throw new IllegalArgumentException("JWT key must contain at least 32 bytes");
        key = new SecretKeySpec(bytes, "HmacSHA256");
        parser = Jwts.parser().verifyWith(key).requireIssuer("sg")
                .sig().clear().add(Jwts.SIG.HS256).and().build();
    }

    public String issue(int uid, int version, boolean bearer) {
        long now = System.currentTimeMillis();
        return Jwts.builder().id(UUID.randomUUID().toString().replace("-", ""))
                .subject(Integer.toString(uid)).issuer("sg").claim("tokenVersion", version)
                .claim("channel", bearer ? "native" : "web")
                .issuedAt(new Date(now)).expiration(new Date(now + JWT_TTL))
                .signWith(key, Jwts.SIG.HS256).compact();
    }

    public Session verify(String token, boolean bearer) {
        if (token == null || token.isBlank() || token.length() > 4096) throw new IllegalArgumentException();
        Claims c = parser.parseSignedClaims(token).getPayload();
        Integer version = c.get("tokenVersion", Integer.class);
        int uid = Integer.parseInt(c.getSubject());
        long now = System.currentTimeMillis();
        if (uid <= 0 || version == null || version < 0 || c.getId() == null
                || !c.getId().matches("[0-9a-f]{32}") || c.getIssuedAt() == null || c.getExpiration() == null
                || !(bearer ? "native" : "web").equals(c.get("channel", String.class))
                || c.getIssuedAt().getTime() > now + 30_000 || c.getExpiration().getTime() <= now
                || !c.getExpiration().after(c.getIssuedAt())
                || c.getExpiration().getTime() - c.getIssuedAt().getTime() > JWT_TTL) {
            throw new IllegalArgumentException();
        }
        return new Session(uid, version, c.getId(), c.getExpiration().getTime(), bearer);
    }
}
