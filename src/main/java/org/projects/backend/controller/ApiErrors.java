package org.projects.backend.controller;

import jakarta.servlet.http.HttpServletRequest;
import com.aliyun.oss.OSSException;
import com.aliyun.oss.ClientException;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.LanguagesSelector;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class ApiErrors {
    private boolean zh(HttpServletRequest request) {
        return LanguagesSelector.zh_CN.equals(request.getParameter("language"));
    }

    @ExceptionHandler(Disk.Rejected.class)
    public Map<String,String> rejected(Disk.Rejected error, HttpServletRequest request) {
        return Map.of("error_message", zh(request) ? error.chinese : error.getMessage(),
                      "error_code", "rejected");
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public Map<String,String> conflict(HttpServletRequest request) {
        return Map.of("error_message", zh(request) ? "当前目录已有同名项目。" : "Name already in use.",
                      "error_code", "rejected");
    }

    @ExceptionHandler(BadCredentialsException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public Map<String,String> invalidPassword() { return Map.of("error_message", "Invalid credentials"); }

    @ExceptionHandler(AuthenticationException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public Map<String,String> unauthorized() { return Map.of("error_message", "Unauthorized"); }

    @ExceptionHandler({DataAccessException.class, IllegalStateException.class, OSSException.class, ClientException.class})
    @ResponseStatus(HttpStatus.SERVICE_UNAVAILABLE)
    public Map<String,String> unavailable() { return Map.of("error_message", "Temporarily unavailable"); }
}
