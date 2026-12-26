package org.projects.backend.service.user;

import java.util.Map;

public interface LoginService {
    Map<String, String> getToken(String username, String password, boolean bearer);
    Map<String, String> autoLogin();
    Map<String, String> logoutAll();
}
