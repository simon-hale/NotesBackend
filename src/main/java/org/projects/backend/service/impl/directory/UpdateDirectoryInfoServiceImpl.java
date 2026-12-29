package org.projects.backend.service.impl.directory;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.directory.UpdateDirectoryInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.storage.DirectoryPaths;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class UpdateDirectoryInfoServiceImpl implements UpdateDirectoryInfoService {
    private final JdbcTemplate db;
    private final SessionGuard guard;
    private final DirectoryPaths paths;

    @Override
    public JSONObject modifyDirectoryNameById(String raw, String input, String language) {
        int id = Disk.id(raw);
        String name = Disk.newDirectoryName(input);
        return guard.write(s -> {
            var old = db.queryForList("SELECT name FROM directory WHERE user_id=? AND id=? AND parent_id IS NOT NULL",
                    String.class, s.uid(), id);
            if (old.isEmpty()) throw Disk.missing();
            if (!old.getFirst().equals(name)) {
                Disk.changed(db.update("UPDATE directory SET name=? WHERE user_id=? AND id=? AND parent_id IS NOT NULL",
                        name, s.uid(), id));
                paths.renamed(s.uid(), id, name);
            }
            return Disk.ok();
        });
    }
}
