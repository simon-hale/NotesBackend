package org.projects.backend.config.filter;

import io.jsonwebtoken.JwtException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.jetbrains.annotations.NotNull;
import org.projects.backend.mapper.UserMapper;
import org.projects.backend.service.impl.UserDetailsImpl;
import org.projects.backend.utils.AuthCookieUtil;
import org.projects.backend.utils.JwtUtil;
import org.projects.backend.utils.SessionGuard;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.Set;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationTokenFilter extends OncePerRequestFilter {
    private final JwtUtil jwt;
    private final UserMapper users;
    private final AuthCookieUtil cookies;
    private final SessionGuard guard;

    public static final String VERIFIED_BEARER = JwtAuthenticationTokenFilter.class.getName() + ".bearer";
    private static final Set<String> PUBLIC_POST = Set.of(
            "/api/user/token/", "/api/user/login/", "/api/user/register/");

    @Override
    protected boolean shouldNotFilter(@NotNull HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return "OPTIONS".equals(request.getMethod())
                || ("POST".equals(request.getMethod()) && PUBLIC_POST.contains(path))
                || ("GET".equals(request.getMethod()) && "/api/user/csrf/".equals(path));
    }

    @Override
    protected void doFilterInternal(@NotNull HttpServletRequest request, @NotNull HttpServletResponse response,
                                    @NotNull FilterChain chain) throws ServletException, IOException {
        var headers = Collections.list(request.getHeaders("Authorization"));
        boolean bearer = !headers.isEmpty();
        JwtUtil.Session session;
        try {
            if (bearer && (headers.size() != 1 || !headers.getFirst().startsWith("Bearer ")))
                throw new IllegalArgumentException();
            String token = bearer ? headers.getFirst().substring(7) : cookies.getAuthToken(request);
            session = jwt.verify(token, bearer);
            if (!bearer && !matchesTab(request, token)) {
                reject(response);
                return;
            }
        } catch (JwtException | IllegalArgumentException ex) {
            reject(response);
            return;
        }
        var user = users.selectById(session.uid());
        if (user == null || user.getTokenVersion() == null || user.getTokenVersion() != session.version()
                || guard.revoked(session)) {
            reject(response);
            return;
        }
        var principal = new UserDetailsImpl(user);
        var auth = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        auth.setDetails(session);
        SecurityContextHolder.getContext().setAuthentication(auth);
        if (bearer) request.setAttribute(VERIFIED_BEARER, Boolean.TRUE);
        chain.doFilter(request, response);
    }

    private static boolean matchesTab(HttpServletRequest request, String token) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if ("POST".equals(request.getMethod()) && "/api/user/auto-login/".equals(path)) return true;
        var values = request.getHeaders("X-Notes-Session");
        return values.hasMoreElements() && AuthCookieUtil.sessionTag(token).equals(values.nextElement())
                && !values.hasMoreElements();
    }

    public static void reject(HttpServletResponse response) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(401);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"error_message\":\"Unauthorized\"}");
    }
}
