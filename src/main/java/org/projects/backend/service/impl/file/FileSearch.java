package org.projects.backend.service.impl.file;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.projects.backend.storage.DirectoryPaths;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.AccessTokenExtractor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.*;

@Service
@RequiredArgsConstructor
public class FileSearch {
    private static final int PAGE = 24;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuuMMddHHmmssSSSSSS")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DISPLAY = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final JdbcTemplate db;
    private final DirectoryPaths paths;
    private final AccessTokenExtractor identity;

    // The last tie breaker matters when a file and a folder have the same numeric ID.
    private record Key(int score, LocalDateTime deleted, int id, boolean directory) {
        static final Comparator<Key> ORDER = Comparator.comparingInt(Key::score)
                .thenComparing(Key::deleted, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparingInt(Key::id).thenComparing(Key::directory);

        String encode() {
            return score + ":" + (deleted == null ? "" : DATE.format(deleted)) + ":" + id + ":" + (directory ? 1 : 0);
        }

        static Key decode(String cursor, boolean trash, boolean folders) {
            if (cursor.isEmpty()) return null;
            if (cursor.length() > 42) throw invalid();
            try {
                var parts = cursor.split(":", -1);
                if (parts.length != 4) throw invalid();
                var key = new Key(Integer.parseInt(parts[0]), trash ? LocalDateTime.parse(parts[1], DATE) : null,
                        Integer.parseInt(parts[2]), "1".equals(parts[3]));
                if (key.id <= 0 || key.score <= 0 || key.directory && !folders || !key.encode().equals(cursor))
                    throw invalid();
                return key;
            } catch (NumberFormatException | java.time.DateTimeException badCursor) {
                throw invalid();
            }
        }
    }

    private static Disk.Rejected invalid() {
        return new Disk.Rejected("搜索参数无效。", "Invalid search parameters.");
    }

    private record Hit(Key key, String name, int parent) {}
    private record Details(String revision, String snapshot) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public JSONObject page(String scope, String raw, String cursor) {
        int uid = identity.getCurrentUserId();
        boolean trash = "trash".equals(scope);
        boolean folders = "disk".equals(scope);
        String q = raw.strip();
        if (!trash && !folders && !"active".equals(scope)) throw invalid();
        if ((!trash && q.isEmpty()) || q.codePointCount(0, q.length()) > 100) throw invalid();
        var after = Key.decode(cursor, trash, folders);
        List<Hit> hits;
        if (q.isEmpty()) {
            hits = recentTrash(uid, after);
        } else {
            var matcher = new NameMatcher(q);
            var best = new PriorityQueue<Hit>(Comparator.comparing(Hit::key, Key.ORDER));
            scan(uid, false, trash, matcher, after, best);
            if (folders) scan(uid, true, false, matcher, after, best);
            hits = new ArrayList<>(best);
            hits.sort(best.comparator().reversed());
        }
        boolean more = hits.size() > PAGE;
        if (more) hits.removeLast();
        var parents = new HashSet<Integer>();
        var files = new ArrayList<Integer>();
        for (var hit : hits) {
            if (!trash) parents.add(hit.parent);
            if (!hit.key.directory) files.add(hit.key.id);
        }
        var routes = paths.routes(uid, parents);
        var details = details(uid, files);
        var items = new ArrayList<JSONObject>();
        for (var hit : hits) {
            var key = hit.key;
            var item = JSONObject.of("id", key.id, "name", hit.name, "directory", key.directory,
                    "fuzzy", key.score < NameMatcher.LITERAL);
            if (!key.directory) item.put("revision", details.get(key.id).revision);
            if (trash) {
                var snapshot = JSON.parseObject(details.get(key.id).snapshot);
                item.put("originalPath", snapshot.getString("original"));
                item.put("path", "/" + String.join("/", snapshot.getList("names", String.class)));
                item.put("deletedAt", DISPLAY.format(key.deleted));
            } else {
                item.put("parentId", hit.parent);
                item.put("path", routes.get(hit.parent).display());
            }
            items.add(item);
        }
        var result = Disk.ok();
        result.put("items", items);
        result.put("next", more ? hits.getLast().key.encode() : "");
        return result;
    }

    // An unfiltered trash listing can page directly on ix_file_trash.
    private List<Hit> recentTrash(int uid, Key after) {
        String sql = """
                SELECT id,name,trashed_at FROM `file`
                WHERE user_id=? AND parent_id IS NULL AND trashed_at IS NOT NULL
                """;
        var args = new ArrayList<Object>();
        args.add(uid);
        if (after != null) {
            sql += " AND (trashed_at < ? OR (trashed_at = ? AND id < ?))";
            args.add(after.deleted);
            args.add(after.deleted);
            args.add(after.id);
        }
        args.add(PAGE + 1);
        return db.query(sql + " ORDER BY trashed_at DESC,id DESC LIMIT ?", (r, i) ->
                new Hit(new Key(NameMatcher.LITERAL, r.getObject(3, LocalDateTime.class), r.getInt(1), false),
                        r.getString(2), 0), args.toArray());
    }

    // Both live tables have covering (user_id,parent_id,name) indexes. Stream only the columns
    // needed for ranking, and fetch revisions, JSON snapshots and ancestors for one page afterwards.
    private void scan(int uid, boolean directory, boolean trash, NameMatcher matcher, Key after, Queue<Hit> best) {
        String sql = "SELECT id,name,parent_id" + (trash ? ",trashed_at" : "")
                + " FROM " + (directory ? "directory" : "`file`")
                + " WHERE user_id=? AND parent_id " + (trash ? "IS NULL" : "IS NOT NULL");
        db.query(connection -> {
            var statement = connection.prepareStatement(sql, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
            statement.setFetchSize(Integer.MIN_VALUE); // MySQL Connector/J row streaming
            statement.setInt(1, uid);
            return statement;
        }, (RowCallbackHandler) r -> {
            String name = r.getString(2);
            int minimum = best.size() > PAGE ? best.element().key.score : 0;
            int score = matcher.score(name, minimum);
            if (score == 0 || score < minimum) return;
            var key = new Key(score, trash ? r.getObject(4, LocalDateTime.class) : null, r.getInt(1), directory);
            if (after != null && Key.ORDER.compare(key, after) >= 0) return;
            if (best.size() > PAGE) {
                if (Key.ORDER.compare(key, best.element().key) <= 0) return;
                best.remove();
            }
            best.add(new Hit(key, name, r.getInt(3)));
        });
    }

    private Map<Integer, Details> details(int uid, List<Integer> files) {
        if (files.isEmpty()) return Map.of();
        var result = new HashMap<Integer, Details>();
        String slots = String.join(",", Collections.nCopies(files.size(), "?"));
        var args = new ArrayList<>(files);
        args.add(uid);
        db.query("SELECT id,revision,trash_path FROM `file` WHERE id IN (" + slots + ") AND user_id=?",
                r -> { result.put(r.getInt(1), new Details(r.getString(2), r.getString(3))); }, args.toArray());
        return result;
    }
}
