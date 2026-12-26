package org.projects.backend.service.impl.directory;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.directory.DeleteDirectoryInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DeleteDirectoryInfoServiceImpl implements DeleteDirectoryInfoService {
    private final JdbcTemplate db;
    private final SessionGuard guard;

    @Override
    public JSONObject deleteDirectoryById(String raw, String language) {
        int id = Disk.id(raw);
        return guard.write(s -> {
            int uid = s.uid();
            if (db.queryForList("SELECT 1 FROM directory WHERE user_id=? AND id=? AND parent_id IS NOT NULL FOR UPDATE",
                    Integer.class, uid, id).isEmpty()) throw Disk.missing();
            if (!db.queryForList("""
                    SELECT 1 FROM directory WHERE user_id=? AND parent_id=?
                    UNION ALL SELECT 1 FROM `file` WHERE user_id=? AND parent_id=? LIMIT 1
                    """, Integer.class, uid, id, uid, id).isEmpty())
                throw new Disk.Rejected("目录不为空", "Directory is not empty.");
            db.update("DELETE FROM notes_upload WHERE user_id=? AND parent_id=? AND done=0", uid, id);
            Disk.changed(db.update("DELETE FROM directory WHERE user_id=? AND id=? AND parent_id IS NOT NULL", uid, id));
            return Disk.ok();
        });
    }
}
