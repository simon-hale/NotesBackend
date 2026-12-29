package org.projects.backend.service.impl.user;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.user.DeleteAccount;
import org.projects.backend.storage.Disk;
import org.projects.backend.storage.ObjectCleanup;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;

@Service
@RequiredArgsConstructor
public class DeleteAccountImpl implements DeleteAccount {
    private final PasswordEncoder passwords;
    private final AccessTokenExtractor identity;
    private final SessionGuard guard;
    private final JdbcTemplate db;

    @Override
    public JSONObject deleteAccount(String current, String language) {
        var snapshot = identity.getCurrentUser();
        if (current == null || current.isEmpty() || current.getBytes(StandardCharsets.UTF_8).length > 72
                || !passwords.matches(current, snapshot.getPassword()))
            throw new Disk.Rejected("原密码不正确。", "Incorrect original password.");
        return guard.write(s -> {
            int uid = s.uid();
            db.update("INSERT INTO notes_gc(object_key,due_at) SELECT object_key,NOW(6) FROM `file` WHERE user_id=?", uid);
            ObjectCleanup.enqueueDeletedUploads(db, uid);
            db.update("DELETE FROM notes_upload WHERE user_id=?", uid);
            db.update("DELETE FROM `file` WHERE user_id=?", uid);
            // Delete leaves first. No recursive FK cascade, even for trees deeper than 15.
            int removed;
            do {
                removed = db.update("""
                        DELETE d FROM directory d LEFT JOIN directory c
                        ON c.parent_id=d.id AND c.user_id=d.user_id
                        WHERE d.user_id=? AND c.id IS NULL
                        """, uid);
            } while (removed != 0);
            db.update("DELETE FROM notes_revoked WHERE user_id=?", uid);
            Disk.changed(db.update("DELETE FROM `user` WHERE id=? AND token_version=? AND BINARY password=?",
                    uid, s.version(), snapshot.getPassword()));
            return Disk.ok();
        });
    }
}
