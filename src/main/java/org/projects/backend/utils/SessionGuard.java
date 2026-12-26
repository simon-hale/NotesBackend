package org.projects.backend.utils;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Function;

@Component
@RequiredArgsConstructor
public class SessionGuard {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;

    public boolean revoked(JwtUtil.Session session) {
        return !db.queryForList("SELECT 1 FROM notes_revoked WHERE user_id=? AND jti=?",
                Integer.class, session.uid(), session.jti()).isEmpty();
    }

    // All protected writes take the same account lock first. Never perform OSS I/O inside this callback.
    public <T> T write(Function<JwtUtil.Session,T> action) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || !(auth.getDetails() instanceof JwtUtil.Session s))
            throw new CredentialsExpiredException("Unauthorized");
        return transactions.execute(status -> {
            var versions = db.queryForList("SELECT token_version FROM `user` WHERE id=? FOR UPDATE",
                    Integer.class, s.uid());
            if (versions.isEmpty() || versions.getFirst() != s.version()
                    || s.expiresMs() <= System.currentTimeMillis() || revoked(s))
                throw new CredentialsExpiredException("Unauthorized");
            return action.apply(s);
        });
    }

    public void logout() {
        write(s -> db.update("INSERT INTO notes_revoked(user_id,jti,expires_ms) VALUES (?,?,?)",
                s.uid(), s.jti(), s.expiresMs()));
    }
}
