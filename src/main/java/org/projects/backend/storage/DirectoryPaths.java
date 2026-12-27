package org.projects.backend.storage;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;

@Component
@RequiredArgsConstructor
public class DirectoryPaths {
    private final JdbcTemplate db;

    private record Node(int id, Integer parent, String name) {}

    public record Route(String ids, List<String> names, List<JSONObject> segments) {
        public String display() { return "/" + String.join("/", names); }

        // The original label stays frozen. The separate names follow live directory renames.
        public String snapshot() {
            return JSON.toJSONString(Map.of("original", display(), "names", names));
        }
    }

    public Route route(int uid, int parent) {
        return routes(uid, Set.of(parent)).get(parent);
    }

    // Fetch only the ancestors of this page, even when many hits share a folder.
    public Map<Integer, Route> routes(int uid, Set<Integer> parents) {
        if (parents.isEmpty()) return Map.of();
        var params = new ArrayList<>(parents);
        params.add(uid);
        params.add(uid);
        String slots = String.join(",", Collections.nCopies(parents.size(), "?"));
        var nodes = new HashMap<Integer, Node>();
        db.query("""
                WITH RECURSIVE chain(id, parent_id, name) AS (
                  SELECT id, parent_id, name FROM directory WHERE id IN (%s) AND user_id=?
                  UNION DISTINCT
                  SELECT d.id, d.parent_id, d.name FROM directory d
                    JOIN chain c ON d.id=c.parent_id WHERE d.user_id=?
                )
                SELECT id,parent_id,name FROM chain
                """.formatted(slots), r -> {
            int id = r.getInt(1);
            nodes.put(id, new Node(id, r.getObject(2, Integer.class), r.getString(3)));
        }, params.toArray());

        var routes = new HashMap<Integer, Route>();
        for (int parent : parents) {
            var stack = new ArrayDeque<Node>();
            var seen = new HashSet<Integer>();
            for (Integer id = parent; id != null;) {
                Node node = nodes.get(id);
                if (node == null || !seen.add(id)) throw Disk.missing();
                stack.push(node);
                id = node.parent();
            }
            var segments = new ArrayList<JSONObject>();
            var names = new ArrayList<String>();
            var ids = new StringBuilder();
            for (Node node : stack) {
                ids.append(node.id()).append('/');
                if (node.parent() != null) names.add(node.name());
                segments.add(JSONObject.of("level", segments.size(), "id", node.id(),
                        "name", node.parent() == null ? "root" : node.name()));
            }
            if (ids.length() > 1000) throw Disk.missing();
            routes.put(parent, new Route(ids.toString(), names, segments));
        }
        return routes;
    }

    // ID prefixes end in '/': renaming 12 must not touch 123. Include the root in ids only.
    public void renamed(int uid, int id, String name) {
        Route path = route(uid, id);
        db.update("""
                UPDATE `file` SET trash_path=JSON_REPLACE(trash_path, ?, ?)
                WHERE user_id=? AND parent_id IS NULL AND string_of_path LIKE ?
                """, "$.names[" + (path.names().size() - 1) + "]", name, uid, path.ids() + "%");
    }

    // Caller holds the SessionGuard account lock. Never accept a client-supplied path.
    public int rebuild(int uid, String pathIds, List<String> names) {
        var ids = pathIds.split("/");
        if (ids.length != names.size() + 1) throw Disk.missing();
        int parent = Disk.id(ids[0]);
        if (db.queryForList("SELECT id FROM directory WHERE user_id=? AND id=? AND parent_id IS NULL",
                Integer.class, uid, parent).isEmpty()) throw Disk.missing();
        int length = ids[0].length() + 1;
        for (int i = 0; i < names.size(); i++) {
            int oldId = Disk.id(ids[i + 1]);
            var live = db.queryForList("SELECT id FROM directory WHERE user_id=? AND parent_id=? AND id=?",
                    Integer.class, uid, parent, oldId);
            if (live.isEmpty()) {
                String name = Disk.name(names.get(i), true);
                live = db.queryForList("SELECT id FROM directory WHERE user_id=? AND parent_id=? AND name=?",
                        Integer.class, uid, parent, name);
                if (live.isEmpty()) {
                    if (length > 989)
                        throw new Disk.Rejected("恢复路径过深。", "Restore path is too deep.");
                    Disk.changed(db.update("INSERT INTO directory(user_id,parent_id,name) VALUES (?,?,?)",
                            uid, parent, name));
                    live = db.queryForList("SELECT id FROM directory WHERE user_id=? AND parent_id=? AND name=?",
                            Integer.class, uid, parent, name);
                }
            }
            if (live.size() != 1) throw Disk.missing();
            parent = live.getFirst();
            length += Integer.toString(parent).length() + 1;
        }
        return parent;
    }
}
