package org.projects.backend.controller.user;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.projects.backend.service.user.LoginService;
import org.projects.backend.utils.AuthCookieUtil;
import org.projects.backend.utils.SessionGuard;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.GetMapping;

import java.util.HashMap;
import java.util.Map;

@RestController
public class LoginController {

    @Autowired
    private LoginService loginService;

    @Autowired
    private AuthCookieUtil authCookieUtil;

    @Autowired
    private SessionGuard guard;

    // 原生客户端通过响应体获取 JWT。
    @PostMapping("/api/user/token/")
    public Map<String, String> getToken(@RequestParam Map<String, String> map) {
        return loginService.getToken(map.get("username"), map.get("password"), true);
    }

    @GetMapping("/api/user/csrf/")
    public Map<String, String> csrf() {
        Map<String, String> result = new HashMap<>();
        result.put("error_message", "success");
        return result;
    }

    // 网页端的 JWT 只写入 HttpOnly Cookie。
    @PostMapping("/api/user/login/")
    public Map<String, String> loginForWeb(
            @RequestParam Map<String, String> map,
            HttpServletResponse response) {

        Map<String, String> result =
                loginService.getToken(
                        map.get("username"),
                        map.get("password"), false
                );

        if (!"success".equals(
                result.get("error_message"))) {

            result.remove("token");
            return result;
        }

        String token = result.remove("token");
        result.put("sessionId", AuthCookieUtil.sessionTag(token));

        boolean rememberMe =
                Boolean.parseBoolean(
                        map.getOrDefault(
                                "remember_me",
                                "false"
                        )
                );

        authCookieUtil.addAuthCookie(
                response,
                token,
                rememberMe
        );

        result.put(
                "username",
                map.get("username")
        );

        return result;
    }

    @PostMapping("/api/user/auto-login/")
    public Map<String, String> tryLogin(HttpServletRequest request) {
        var result = loginService.autoLogin();
        if (request.getHeader("Authorization") != null) return result;
        var web = new HashMap<>(result);
        web.put("sessionId", AuthCookieUtil.sessionTag(authCookieUtil.getAuthToken(request)));
        return web;
    }

    // 只撤销当前会话，保留同账号的其他会话。
    @PostMapping("/api/user/logout/")
    public Map<String, String> logout(HttpServletResponse response) {
        guard.logout();
        authCookieUtil.clearSessionCookies(response);
        Map<String, String> result = new HashMap<>();
        result.put("error_message", "success");
        return result;
    }

    @PostMapping("/api/user/logout-all/")
    public Map<String, String> logoutAll(HttpServletResponse response) {
        Map<String, String> result = loginService.logoutAll();
        if ("success".equals(result.get("error_message"))) authCookieUtil.clearSessionCookies(response);
        return result;
    }
}
