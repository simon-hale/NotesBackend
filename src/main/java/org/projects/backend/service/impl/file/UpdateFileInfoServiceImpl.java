package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.file.UpdateFileInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

@Service
@RequiredArgsConstructor
public class UpdateFileInfoServiceImpl implements UpdateFileInfoService {
    private final Disk disk;
    private final JdbcTemplate db;
    private final SessionGuard guard;

    @Override
    public JSONObject modifyFileNameById(String parentId, String id, String input, String revision, String language) {
        int parent = Disk.id(parentId);
        String name = Disk.name(input, false);
        return guard.write(s -> {
            var file = disk.versioned(s.uid(), Disk.id(id), revision, false);
            if (file.parent() != parent) throw Disk.missing();
            if (file.name().equals(name)) return Disk.ok();
            Disk.changed(db.update("""
                    UPDATE `file` SET name=?,type=?,revision=revision+1,last_modified_time=?
                    WHERE id=? AND parent_id=? AND user_id=? AND revision=?
                    """, name, Disk.type(name), LocalDateTime.now().withNano(0), file.id(), parent, s.uid(), Long.parseLong(revision)));
            disk.invalidate(s.uid(), parent, file.name());
            disk.invalidate(s.uid(), parent, name);
            return Disk.ok();
        });
    }
}
