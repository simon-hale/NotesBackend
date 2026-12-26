package org.projects.backend.config;

import jakarta.servlet.http.HttpServletRequest;
import org.projects.backend.config.filter.JwtAuthenticationTokenFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.builders.AuthenticationManagerBuilder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthenticationTokenFilter jwtAuthenticationTokenFilter;

    public SecurityConfig(JwtAuthenticationTokenFilter jwtAuthenticationTokenFilter) {
        this.jwtAuthenticationTokenFilter = jwtAuthenticationTokenFilter;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CookieCsrfTokenRepository csrfTokenRepository(
            @Value("${app.auth.cookie-secure:true}")
            boolean cookieSecure,
            @Value("${app.auth.cookie-same-site:Strict}")
            String cookieSameSite) {

        CookieCsrfTokenRepository repository =
                CookieCsrfTokenRepository.withHttpOnlyFalse();

        repository.setCookieCustomizer(builder -> builder
                .secure(cookieSecure)
                .sameSite(cookieSameSite)
                .path("/"));

        return repository;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            CookieCsrfTokenRepository csrfTokenRepository)
            throws Exception {

        http
                .cors(cors -> {})
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository)
                        .csrfTokenRequestHandler(
                                new SpaCsrfTokenRequestHandler())
                        .requireCsrfProtectionMatcher(
                                SecurityConfig::requiresCsrfProtection))
                .sessionManagement(session -> session
                        .sessionCreationPolicy(
                                SessionCreationPolicy.STATELESS))
                .logout(logout -> logout.disable())
                .requestCache(cache -> cache.disable())
                .exceptionHandling(e -> e.authenticationEntryPoint(
                        (req, res, ex) -> JwtAuthenticationTokenFilter.reject(res)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/user/token/", "/api/user/login/",
                                "/api/user/register/").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/user/csrf/").permitAll()
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll());
        http.addFilterBefore(jwtAuthenticationTokenFilter, CsrfFilter.class);
        return http.build();
    }

    // The security chain owns this filter. Do not also register a servlet filter.
    @Bean
    public FilterRegistrationBean<JwtAuthenticationTokenFilter> jwtRegistration() {
        var registration = new FilterRegistrationBean<>(jwtAuthenticationTokenFilter);
        registration.setEnabled(false);
        return registration;
    }

    private static boolean requiresCsrfProtection(HttpServletRequest request) {
        if (!CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request)) return false;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        // These calls do not modify an existing Cookie session. Browser login stays protected.
        if ("/api/user/token/".equals(path) || "/api/user/register/".equals(path)
                || "/api/user/auto-login/".equals(path)) return false;
        return !Boolean.TRUE.equals(request.getAttribute(JwtAuthenticationTokenFilter.VERIFIED_BEARER));
    }

    @Bean
    public AuthenticationManager authManager(HttpSecurity http) throws Exception {
        AuthenticationManagerBuilder authenticationManagerBuilder =
                http.getSharedObject(AuthenticationManagerBuilder.class);
        return authenticationManagerBuilder.build();
    }
}