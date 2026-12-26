package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.file.DeleteFileInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class DeleteFileInfoServiceImpl implements DeleteFileInfoService {
    private final Disk disk;
    private final JdbcTemplate db;
    private final SessionGuard guard;

    @Override
    public JSONObject deleteFileById(String id, String language) {
        return guard.write(s -> {
            var file = disk.file(s.uid(), Disk.id(id));
            Disk.changed(db.update("DELETE FROM `file` WHERE id=? AND user_id=?", file.id(), s.uid()));
            disk.invalidate(s.uid(), file.parent(), file.name());
            disk.retire(file.key());
            return Disk.ok();
        });
    }
}
