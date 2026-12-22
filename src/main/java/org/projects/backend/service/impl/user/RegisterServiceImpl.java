package org.projects.backend.service.impl.user;

import org.projects.backend.mapper.DirectoryMapper;
import org.projects.backend.mapper.UserMapper;
import org.projects.backend.pojo.Directory;
import org.projects.backend.pojo.User;
import org.projects.backend.service.user.RegisterService;
import org.projects.backend.utils.LanguagesSelector;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@Service
public class RegisterServiceImpl implements RegisterService {

    private final UserMapper userMapper;
    private final DirectoryMapper directoryMapper;
    private final PasswordEncoder passwordEncoder;
    private final TransactionTemplate transactions;
    private final boolean registrationEnabled;

    public RegisterServiceImpl(UserMapper userMapper, DirectoryMapper directoryMapper,
                               PasswordEncoder passwordEncoder, TransactionTemplate transactions,
                               @Value("${notes.registration.enabled:false}") boolean registrationEnabled) {
        this.userMapper = userMapper;
        this.directoryMapper = directoryMapper;
        this.passwordEncoder = passwordEncoder;
        this.transactions = transactions;
        this.registrationEnabled = registrationEnabled;
    }

    @Override
    public Map<String, String> registerAccount(String username, String password,
                                               String confirmedPassword, String language) {
        boolean zh = LanguagesSelector.zh_CN.equals(language);
        if (!registrationEnabled) {
            return result(zh ? "本站暂不开放注册！" : "Registration is temporarily closed.");
        }
        if (username == null || username.trim().isBlank() || password == null || password.isEmpty()
                || confirmedPassword == null || confirmedPassword.isEmpty()) {
            return result(zh ? "用户名和密码不能为空。" : "Username and password cannot be empty.");
        }
        if (username.trim().length() > 100) {
            return result(zh ? "用户名长度不能超过100个字符。" : "Username cannot exceed 100 characters.");
        }
        if (!password.equals(confirmedPassword)) {
            return result(zh ? "两次输入的密码不一致。" : "The passwords do not match.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            return result(zh ? "密码的 UTF-8 长度不能超过 72 字节。" : "Password cannot exceed 72 UTF-8 bytes.");
        }

        User user = new User(null, username.trim(), passwordEncoder.encode(password));
        try {
            // 两次插入必须一起提交。异常离开事务后再转换为接口响应。
            transactions.executeWithoutResult(status -> {
                if (userMapper.insert(user) != 1 || user.getId() == null) {
                    throw new IllegalStateException("Failed to create user");
                }
                Directory root = new Directory();
                root.setName("root");
                root.setUserId(user.getId());
                root.setParentId(null);
                if (directoryMapper.insert(root) != 1) {
                    throw new IllegalStateException("Failed to create root directory");
                }
            });
        } catch (DuplicateKeyException e) {
            return result(zh ? "该用户名已存在。" : "This username already exists.");
        } catch (RuntimeException e) {
            return result(zh ? "注册失败，请稍后重试。" : "Registration failed. Please try again later.");
        }
        return result("success");
    }

    private static Map<String, String> result(String message) {
        return Map.of("error_message", message);
    }
}
