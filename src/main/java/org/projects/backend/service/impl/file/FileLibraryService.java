package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.storage.DirectoryPaths;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
public class FileLibraryService {
    private static final int PAGE = 24;
    private final JdbcTemplate db;
    private final Disk disk;
    private final DirectoryPaths paths;
    private final SessionGuard guard;
    private final AccessTokenExtractor identity;

    public JSONObject trash(String id, String revision) {
        return guard.write(s -> {
            int uid = s.uid();
            var file = disk.versioned(uid, Disk.id(id), revision, false);
            var route = paths.route(uid, file.parent());
            Disk.changed(db.update("""
                    UPDATE `file` SET parent_id=NULL, string_of_path=?, trash_path=?,
                        trashed_at=NOW(6), revision=revision+1
                    WHERE user_id=? AND id=? AND parent_id=?
                    """, route.ids(), route.snapshot(), uid, file.id(), file.parent()));
            disk.invalidate(uid, file.parent(), file.name());
            return Disk.ok();
        });
    }

    public JSONObject restore(String id, String revision) {
        return guard.write(s -> {
            int uid = s.uid();
            var file = disk.versioned(uid, Disk.id(id), revision, true);
            var saved = db.queryForObject("""
                    SELECT string_of_path,trash_path FROM `file` WHERE user_id=? AND id=? AND parent_id IS NULL
                    """, (r, i) -> new SavedPath(r.getString(1), JSON.parseObject(r.getString(2))), uid, file.id());
            if (saved == null || saved.path() == null || saved.ids() == null) throw Disk.missing();
            int parent = paths.rebuild(uid, saved.ids(), saved.path().getList("names", String.class));
            String name = availableName(uid, parent, file.name());
            String ids = paths.route(uid, parent).ids();
            Disk.changed(db.update("""
                    UPDATE `file` SET parent_id=?,string_of_path=?,name=?,trash_path=NULL,
                        trashed_at=NULL,revision=revision+1
                    WHERE user_id=? AND id=? AND parent_id IS NULL
                    """, parent, ids, name, uid, file.id()));
            disk.invalidate(uid, parent, name);
            var result = Disk.ok();
            result.put("id", file.id());
            result.put("parentId", parent);
            result.put("name", name);
            return result;
        });
    }

    private record SavedPath(String ids, JSONObject path) {}

    private String availableName(int uid, int parent, String name) {
        if (disk.named(uid, parent, name) == null) return name;
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 && name.length() - dot <= 21 ? name.substring(dot) : "";
        String stem = name.substring(0, name.length() - ext.length());
        for (int n = 1; n <= 12; n++) {
            String suffix = " (" + (n <= 10 ? Integer.toString(n) : UUID.randomUUID().toString().substring(0, 8)) + ")";
            int end = Math.min(stem.length(), 100 - suffix.length() - ext.length());
            if (end > 0 && Character.isHighSurrogate(stem.charAt(end - 1))) end--;
            String candidate = stem.substring(0, end) + suffix + ext;
            if (disk.named(uid, parent, candidate) == null) return candidate;
        }
        throw new Disk.Rejected("同名文件过多，请重试。", "Too many name conflicts. Retry.");
    }

    // Escape LIKE syntax before inserting our own wildcards. A supplementary character is one step.
    static String orderedPattern(String query) {
        // Keep the number of wildcard gaps bounded on repetitive file names.
        boolean fuzzy = query.codePointCount(0, query.length()) <= 5;
        var pattern = new StringBuilder("%");
        query.codePoints().forEach(c -> {
            if (c == '!' || c == '_' || c == '%') pattern.append('!');
            pattern.appendCodePoint(c);
            if (fuzzy) pattern.append('%');
        });
        if (!fuzzy) pattern.append('%');
        return pattern.toString();
    }

    private record Hit(int id, int parent, String name, String revision, String path,
                       boolean fuzzy, String sortKey, String deletedAt) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JSONObject search(String scope, String raw, String cursor) {
        int uid = identity.getCurrentUserId();
        boolean trash = "trash".equals(scope);
        String q = raw.strip();
        if ((!trash && (!"active".equals(scope) || q.isEmpty()))
                || q.codePointCount(0, q.length()) > 100
                || (!cursor.isEmpty() && !cursor.matches("[12][0-9]{30}")))
            throw new Disk.Rejected("搜索参数无效。", "Invalid search parameters.");

        // Keyset order: literal before subsequence, then most recently trashed, then highest id.
        // The fixed-width string keeps microseconds and large identifiers intact on both clients.
        String state = trash ? "IS NULL" : "IS NOT NULL";
        var hits = db.query("""
                SELECT * FROM (
                  SELECT f.id,f.parent_id,f.name,f.revision,f.trash_path,
                    DATE_FORMAT(f.trashed_at,'%%Y-%%m-%%d %%H:%%i:%%s') AS deleted_at,
                    CONCAT(IF(LOCATE(?,f.name COLLATE utf8mb4_0900_as_ci)>0,'2','1'),
                      COALESCE(DATE_FORMAT(f.trashed_at,'%%Y%%m%%d%%H%%i%%s%%f'),'00000000000000000000'),
                      LPAD(f.id,10,'0')) AS sort_key
                  FROM `file` f WHERE f.user_id=? AND f.parent_id %s
                    AND f.name COLLATE utf8mb4_0900_as_ci LIKE ? ESCAPE '!'
                ) hits WHERE sort_key < ? ORDER BY sort_key DESC LIMIT ?
                """.formatted(state), (r, i) -> new Hit(r.getInt("id"), r.getInt("parent_id"), r.getString("name"),
                r.getString("revision"), r.getString("trash_path"), r.getString("sort_key").startsWith("1"),
                r.getString("sort_key"), r.getString("deleted_at")),
                q, uid, orderedPattern(q), cursor.isEmpty() ? "3" : cursor, PAGE + 1);
        boolean more = hits.size() > PAGE;
        if (more) hits.removeLast();
        var parents = new HashSet<Integer>();
        if (!trash) for (var hit : hits) parents.add(hit.parent());
        var routes = paths.routes(uid, parents);
        var items = new ArrayList<JSONObject>();
        for (var hit : hits) {
            var item = JSONObject.of("id", hit.id(), "name", hit.name(), "revision", hit.revision(),
                    "fuzzy", hit.fuzzy());
            if (trash) {
                var snapshot = JSON.parseObject(hit.path());
                item.put("originalPath", snapshot.getString("original"));
                item.put("path", "/" + String.join("/", snapshot.getList("names", String.class)));
                item.put("deletedAt", hit.deletedAt());
            } else {
                item.put("parentId", hit.parent());
                item.put("path", routes.get(hit.parent()).display());
            }
            items.add(item);
        }
        var result = Disk.ok();
        result.put("items", items);
        result.put("next", more ? hits.getLast().sortKey() : "");
        return result;
    }
}
