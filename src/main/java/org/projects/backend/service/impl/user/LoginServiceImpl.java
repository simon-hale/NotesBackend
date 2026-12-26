package org.projects.backend.service.impl.user;

import lombok.RequiredArgsConstructor;
import org.projects.backend.service.impl.UserDetailsImpl;
import org.projects.backend.service.user.LoginService;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.JwtUtil;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class LoginServiceImpl implements LoginService {
    private final AuthenticationManager authenticationManager;
    private final AccessTokenExtractor identity;
    private final SessionGuard guard;
    private final JdbcTemplate db;
    private final JwtUtil jwt;

    @Override
    public Map<String, String> getToken(String username, String password, boolean bearer) {
        if (username == null || username.isBlank() || username.trim().length() > 100
                || password == null || password.isEmpty() || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new BadCredentialsException("Invalid credentials");
        var auth = authenticationManager.authenticate(new UsernamePasswordAuthenticationToken(username, password));
        var user = ((UserDetailsImpl) auth.getPrincipal()).getUser();
        return new HashMap<>(Map.of("error_message", "success",
                "token", jwt.issue(user.getId(), user.getTokenVersion(), bearer)));
    }

    @Override
    public Map<String, String> autoLogin() {
        return Map.of("error_message", "success", "username", identity.getCurrentUsername());
    }

    @Override
    public Map<String, String> logoutAll() {
        return guard.write(s -> {
            int changed = db.update("UPDATE `user` SET token_version=token_version+1 WHERE id=? AND token_version=?",
                    s.uid(), s.version());
            return Map.of("error_message", changed == 1 ? "success" : "Database error.");
        });
    }
}
