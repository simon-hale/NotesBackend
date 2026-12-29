package org.projects.backend.service.impl.file;

import org.junit.jupiter.api.*;
import org.projects.backend.pojo.User;
import org.projects.backend.service.impl.UserDetailsImpl;
import org.projects.backend.storage.DirectoryPaths;
import org.projects.backend.storage.Disk;
import org.projects.backend.utils.AccessTokenExtractor;
import org.projects.backend.utils.JwtUtil;
import org.projects.backend.utils.SessionGuard;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

// Test account locking and transaction boundaries with independent JDBC connections.
class FileLibraryTest {
    private JdbcTemplate db;
    private Disk disk;
    private FileLibraryService library;
    private DeleteFileInfoServiceImpl delete;

    private void login(int uid) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(
                new UserDetailsImpl(new User(uid, "test", "")), null, List.of());
        auth.setDetails(new JwtUtil.Session(uid, 0, "test", Long.MAX_VALUE, true));
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @BeforeEach
    void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000;NON_KEYWORDS=USER,FILE");
        db = new JdbcTemplate(source);
        db.execute("CREATE TABLE `user`(id int PRIMARY KEY,token_version int)");
        db.execute("CREATE TABLE notes_revoked(user_id int,jti varchar)");
        db.execute("CREATE TABLE notes_gc(object_key varchar,due_at timestamp)");
        db.execute("CREATE TABLE notes_upload(user_id int,parent_id int,filename varchar,done int)");
        db.execute("CREATE TABLE directory(id int AUTO_INCREMENT PRIMARY KEY,user_id int,parent_id int,name varchar, UNIQUE(user_id,parent_id,name))");
        db.execute("""
                CREATE TABLE `file`(id int PRIMARY KEY,user_id int,parent_id int,name varchar,type varchar,
                    object_key varchar UNIQUE,string_of_path varchar,revision bigint DEFAULT 0,
                    trashed_at timestamp,trash_path varchar, UNIQUE(user_id,parent_id,name),
                    FOREIGN KEY(parent_id) REFERENCES directory(id))
                """);
        db.update("INSERT INTO `user` VALUES(1,0),(2,0)");
        db.update("INSERT INTO directory(user_id,parent_id,name) VALUES(1,NULL,'root'),(1,1,'A'),(1,2,'B')");
        db.update("INSERT INTO `file`(id,user_id,parent_id,name,object_key) VALUES(8,1,3,'x.pdf','user/1/old-key')");
        var guard = new SessionGuard(db, new TransactionTemplate(new DataSourceTransactionManager(source)));
        disk = new Disk(db);
        library = new FileLibraryService(db, disk, new DirectoryPaths(db), guard, new AccessTokenExtractor());
        delete = new DeleteFileInfoServiceImpl(disk, db, guard);
        login(1);
    }

    @AfterEach void close() {
        SecurityContextHolder.clearContext();
        db.execute("SHUTDOWN");
    }

    @Test void staleButtonsAndOtherAccountsCannotDelete() {
        login(2);
        assertThrows(Disk.Rejected.class, () -> library.trash("8", "0"));
        login(1);
        assertThrows(Disk.Rejected.class, () -> delete.deleteFileById("8", null));
        assertThrows(Disk.Rejected.class, () -> delete.deleteFileById("8", "0"));
        db.update("UPDATE `file` SET revision=revision+1,object_key='objects/1/new-key'");
        assertThrows(Disk.Rejected.class, () -> library.trash("8", "0"));
        library.trash("8", "1");
        assertThrows(Disk.Rejected.class, () -> disk.file(1, 8));
        login(2);
        assertThrows(Disk.Rejected.class, () -> library.restore("8", "2"));
        assertThrows(Disk.Rejected.class, () -> delete.deleteFileById("8", "2"));
        login(1);
        library.restore("8", "2");
        library.trash("8", "3");
        assertThrows(Disk.Rejected.class, () -> delete.deleteFileById("8", "2"));
        assertEquals(0, count("notes_gc"));
        delete.deleteFileById("8", "4");
        assertEquals(List.of("objects/1/new-key"), db.queryForList("SELECT object_key FROM notes_gc", String.class));
    }

    @Test void batchRejectsDuplicatesForeignAndStaleItemsWithoutPartialWrites() {
        db.update("INSERT INTO `file`(id,user_id,parent_id,name,object_key) VALUES(9,1,2,'a','objects/1/a'),(10,2,3,'b','objects/2/b')");
        for (String items : List.of("", "8:0,", "8:0,8:0", "8:0,10:0", "8:0,9:1", "8:0,9:-1", "8:0,".repeat(201))) {
            assertThrows(Disk.Rejected.class, () -> library.trashBatch(items));
            assertEquals(3, disk.file(1, 8).parent());
        }
        library.trashBatch("8:0,9:0");
        var summary = library.trashSummary();
        assertEquals(2, summary.getIntValue("count"));
        String token = summary.getString("snapshot");
        library.restore("8", "1");
        library.trash("8", "2");
        assertThrows(Disk.Rejected.class, () -> library.applyToTrash(token, true));
        assertEquals(0, count("notes_gc"));
        library.applyToTrash(library.trashSummary().getString("snapshot"), false);
        assertEquals(3, disk.file(1, 8).parent());
        assertEquals(2, disk.file(1, 9).parent());
    }

    @Test void purgeAllIsAtomicAndOnlyQueuesOwnedTrash() {
        library.trash("8", "0");
        db.update("INSERT INTO `file`(id,user_id,parent_id,name,object_key) VALUES(9,1,2,'a','objects/1/a'),(10,2,NULL,'b','objects/2/b')");
        String token = library.trashSummary().getString("snapshot");
        login(2);
        assertThrows(Disk.Rejected.class, () -> library.applyToTrash(token, true));
        login(1);
        db.execute("ALTER TABLE notes_gc ADD CONSTRAINT fail_gc CHECK(object_key IS NULL)");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> library.applyToTrash(token, true));
        assertEquals(3, count("`file`"));
        db.execute("ALTER TABLE notes_gc DROP CONSTRAINT fail_gc");
        library.applyToTrash(token, true);
        assertEquals(2, count("`file`"));
        assertEquals(List.of("user/1/old-key"), db.queryForList("SELECT object_key FROM notes_gc", String.class));
        assertThrows(Disk.Rejected.class, () -> library.applyToTrash(token, true));
    }

    @Test void bulkRestoreAndPurgeSerializeOnTheSameSnapshot() throws Exception {
        library.trash("8", "0");
        String token = library.trashSummary().getString("snapshot");
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var restore = pool.submit(() -> race(barrier, () -> library.applyToTrash(token, false)));
            var purge = pool.submit(() -> race(barrier, () -> library.applyToTrash(token, true)));
            assertNotEquals(restore.get(15, TimeUnit.SECONDS), purge.get(15, TimeUnit.SECONDS));
        }
        assertEquals(1, count("`file`") + count("notes_gc"));
    }

    @Test void rebuildsDeletedTreeAndInvalidatesTickets() {
        db.update("INSERT INTO notes_upload VALUES(1,3,'x.pdf',0),(1,3,'x.pdf',1),(2,3,'x.pdf',0)");
        library.trash("8", "0");
        assertEquals(2, count("notes_upload"));
        assertEquals(0, count("notes_gc"));
        db.update("DELETE FROM directory WHERE id IN (2,3)");
        var restored = library.restore("8", "1");
        int parent = restored.getIntValue("parentId");
        assertNotEquals(3, parent);
        assertEquals("/A/B", new DirectoryPaths(db).route(1, parent).display());
        assertEquals("user/1/old-key", disk.file(1, 8).key());
        assertEquals(disk.path(1, parent), db.queryForObject("SELECT string_of_path FROM `file`", String.class));
        assertEquals(0, count("notes_gc"));
    }

    @Test void namesAreReusedWithoutOverwriteAndNewTicketsSurvivePurge() {
        library.trash("8", "0");
        db.update("INSERT INTO `file`(id,user_id,parent_id,name,object_key) VALUES(9,1,3,'x.pdf','objects/1/key2')");
        library.trash("9", "0");
        db.update("INSERT INTO notes_upload VALUES(1,3,'x.pdf',0)");
        library.restore("8", "1");
        assertEquals(0, count("notes_upload"));
        assertEquals("x (1).pdf", library.restore("9", "1").getString("name"));
        library.trash("8", "2");
        db.update("INSERT INTO notes_upload VALUES(1,3,'x.pdf',0)");
        delete.deleteFileById("8", "3");
        assertEquals(1, count("notes_upload"));
        assertEquals("objects/1/key2", disk.file(1, 9).key());
    }

    @Test void failedGcEnqueueRollsBackPermanentDelete() {
        library.trash("8", "0");
        db.execute("ALTER TABLE notes_gc ADD CONSTRAINT fail_gc CHECK(object_key IS NULL)");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> delete.deleteFileById("8", "1"));
        assertEquals(1, count("`file`"));
        library.restore("8", "1");
    }

    @Test void concurrentRestoresShareOneRebuiltTreeWithoutOverwriting() throws Exception {
        library.trash("8", "0");
        db.update("INSERT INTO `file`(id,user_id,parent_id,name,object_key) VALUES(9,1,3,'x.pdf','objects/1/key2')");
        library.trash("9", "0");
        db.update("DELETE FROM directory WHERE id IN (2,3)");
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> race(barrier, () -> library.restore("8", "1")));
            var second = pool.submit(() -> race(barrier, () -> library.restore("9", "1")));
            assertTrue(first.get(15, TimeUnit.SECONDS));
            assertTrue(second.get(15, TimeUnit.SECONDS));
        }
        assertEquals(3, count("directory"));
        assertEquals(disk.file(1, 8).parent(), disk.file(1, 9).parent());
        assertNotEquals(disk.file(1, 8).name(), disk.file(1, 9).name());
        assertEquals(0, count("notes_gc"));
    }

    @Test void repeatedCyclesAndRootPathsKeepTheirIdentity() {
        db.update("UPDATE `file` SET parent_id=1 WHERE id=8");
        for (int version = 0; version < 14; version += 2) {
            library.trash("8", Integer.toString(version));
            var file = library.restore("8", Integer.toString(version + 1));
            assertEquals(1, file.getIntValue("parentId"));
        }
        assertEquals("1/", db.queryForObject("SELECT string_of_path FROM `file`", String.class));
        assertEquals(0, count("notes_gc"));
    }

    @RepeatedTest(8) void simultaneousRestoreAndPurgeHaveOneWinner() throws Exception {
        library.trash("8", "0");
        var barrier = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var restore = pool.submit(() -> race(barrier, () -> library.restore("8", "1")));
            var purge = pool.submit(() -> race(barrier, () -> delete.deleteFileById("8", "1")));
            boolean restored = restore.get(15, TimeUnit.SECONDS);
            assertNotEquals(restored, purge.get(15, TimeUnit.SECONDS));
            assertEquals(restored ? 1 : 0, count("`file`"));
            assertEquals(restored ? 0 : 1, count("notes_gc"));
            if (restored) assertEquals(3, disk.file(1, 8).parent());
        }
    }

    private boolean race(CyclicBarrier start, Runnable operation) throws Exception {
        login(1);
        try {
            start.await(5, TimeUnit.SECONDS);
            operation.run();
            return true;
        } catch (Disk.Rejected expected) {
            return false;
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private int count(String table) {
        return db.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
