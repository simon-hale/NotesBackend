package org.projects.backend.service.impl.user;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.user.UpdatePassword;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;

@Service
@RequiredArgsConstructor
public class UpdatePasswordImpl implements UpdatePassword {
    private final PasswordEncoder passwords;
    private final AccessTokenExtractor identity;
    private final SessionGuard guard;
    private final JdbcTemplate db;

    @Override
    public JSONObject updatePassword(String current, String password, String confirmation, String language) {
        if (password == null || password.isEmpty() || password.getBytes(StandardCharsets.UTF_8).length > 72)
            throw new Disk.Rejected("密码不能为空且不能超过 72 个 UTF-8 字节。", "Password must be 1–72 UTF-8 bytes.");
        if (!password.equals(confirmation))
            throw new Disk.Rejected("两次输入的密码不一致。", "The passwords do not match.");
        String hash = identity.getCurrentUser().getPassword();
        if (current == null || current.isEmpty() || current.getBytes(StandardCharsets.UTF_8).length > 72
                || !passwords.matches(current, hash))
            throw new Disk.Rejected("原密码不正确。", "Incorrect original password.");
        if (passwords.matches(password, hash))
            throw new Disk.Rejected("新旧密码不能相同。", "Choose a different password.");
        String next = passwords.encode(password);
        return guard.write(s -> {
            Disk.changed(db.update("""
                    UPDATE `user` SET password=?,token_version=token_version+1
                    WHERE id=? AND token_version=? AND BINARY password=?
                    """, next, s.uid(), s.version(), hash));
            return Disk.ok();
        });
    }
}
