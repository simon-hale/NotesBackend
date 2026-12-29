package org.projects.backend.service.impl.directory;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.directory.InsertDirectoryInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class InsertDirectoryInfoServiceImpl implements InsertDirectoryInfoService {
    private final JdbcTemplate db;
    private final Disk disk;
    private final SessionGuard guard;

    @Override
    public JSONObject createDirectory(String raw, String parentId, String language) {
        int parent = Disk.id(parentId);
        String name = Disk.newDirectoryName(raw);
        return guard.write(s -> {
            String path = disk.path(s.uid(), parent);
            if (path.length() > 989)
                throw new Disk.Rejected("目录层级过深。", "Directory tree too deep.");
            Disk.changed(db.update("INSERT INTO directory(name,parent_id,user_id) VALUES (?,?,?)",
                    name, parent, s.uid()));
            return Disk.ok();
        });
    }
}
