package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.service.file.InsertFileInfoService;
import org.projects.backend.storage.Disk;
import org.projects.backend.storage.ObjectsStore;
import org.projects.backend.storage.UploadTickets;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;

import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class InsertFileInfoServiceImpl implements InsertFileInfoService {
    private final SessionGuard guard;
    private final Disk disk;
    private final UploadTickets tickets;
    private final ObjectsStore store;
    private final JdbcTemplate db;

    private record Candidate(String key, long cleanupId) {}

    @Override
    public JSONObject insertFileInfo(String path, String filename, String parent, String language, String stage) {
        var target = UploadTickets.Target.of(parent, path, filename);
        Candidate candidate = guard.write(s -> {
            if (tickets.completed(s, target, stage)) return null;
            // Register cleanup before any remote write. A crash or lost response cannot publish this key.
            String key = Disk.uniqueKey(s.uid(), false);
            var holder = new GeneratedKeyHolder();
            db.update(connection -> {
                var insert = connection.prepareStatement("""
                        INSERT INTO notes_gc(object_key,due_at) VALUES (?,DATE_ADD(NOW(6),INTERVAL 1 DAY))
                        """, Statement.RETURN_GENERATED_KEYS);
                insert.setString(1, key);
                return insert;
            }, holder);
            return new Candidate(key, Objects.requireNonNull(holder.getKey()).longValue());
        });
        if (candidate == null) return Disk.ok();

        // Network work is outside both transactions, including multipart copy.
        LocalDateTime uploadedAt;
        try {
            uploadedAt = store.publish(stage, candidate.key());
        } catch (Disk.Rejected invalid) {
            throw invalid;
        } catch (RuntimeException ex) {
            throw new IllegalStateException("Object publication failed", ex);
        }

        return guard.write(s -> {
            if (tickets.completed(s, target, stage)) return Disk.ok();
            int uid = s.uid();
            if (!disk.path(uid, target.parent()).equals(target.path())) throw Disk.stale();
            // Adoption and pointer swap must commit together. A claimed candidate cannot be adopted.
            Disk.changed(db.update("""
                    DELETE FROM notes_gc WHERE id=? AND object_key=? AND attempts=0 AND due_at>NOW(6)
                    """, candidate.cleanupId(), candidate.key()));
            var old = disk.named(uid, target.parent(), target.name());
            if (old == null) {
                Disk.changed(db.update("""
                        INSERT INTO `file`(user_id,parent_id,name,string_of_path,type,object_key,creation_time,last_modified_time)
                        VALUES (?,?,?,?,?,?,?,?)
                        """, uid, target.parent(), target.name(), path, Disk.type(target.name()),
                        candidate.key(), uploadedAt, uploadedAt));
            } else {
                Disk.changed(db.update("""
                        UPDATE `file` SET object_key=?,revision=revision+1,last_modified_time=GREATEST(last_modified_time, ?)
                        WHERE id=? AND parent_id=? AND user_id=?
                        """, candidate.key(), uploadedAt, old.id(), target.parent(), uid));
                disk.retire(old.key());
            }
            Disk.changed(db.update("""
                    UPDATE notes_upload SET done=1, expires_at=DATE_ADD(NOW(6), INTERVAL 7 DAY)
                    WHERE stage_key=? AND user_id=? AND done=0
                    """, stage, uid));
            disk.invalidate(uid, target.parent(), target.name());
            db.update("INSERT INTO notes_gc(object_key,due_at) VALUES (?,DATE_ADD(NOW(6),INTERVAL 1 HOUR))", stage);
            return Disk.ok();
        });
    }
}
