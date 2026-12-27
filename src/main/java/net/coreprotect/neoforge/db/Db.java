package net.coreprotect.neoforge.db;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Settings;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/**
 * The database and its single worker thread. The server thread only ever adds to a queue; writes, lookups and purges run on the
 * worker in the order they were submitted, so a lookup always sees everything logged before it.
 */
public final class Db {

    /** Work that needs the connection. */
    public interface Task<T> {
        T run(Connection connection) throws Exception;
    }

    private record Job<T>(Task<T> task, CompletableFuture<T> result) {
    }

    /** Names to small ids, mirrored in memory. */
    public static final class Names {
        private final Table table;
        private final Map<String, Integer> ids = new ConcurrentHashMap<>();
        private final Map<Integer, String> names = new ConcurrentHashMap<>();
        private final AtomicInteger next = new AtomicInteger(1);

        private Names(Table table) {
            this.table = table;
        }

        public int id(String name) {
            Integer id = ids.get(name);
            if (id != null) {
                return id;
            }
            synchronized (this) {
                id = ids.get(name);
                if (id == null) {
                    id = next.getAndIncrement();
                    INSTANCE.queue(new Row(table, id, name));
                    names.put(id, name);
                    ids.put(name, id);
                }
                return id;
            }
        }

        /** @return the id, or null when nothing was ever logged under that name */
        public Integer find(String name) {
            return ids.get(name);
        }

        public String name(int id) {
            return names.getOrDefault(id, "unknown");
        }

        public Map<String, Integer> all() {
            return ids;
        }

        private void load(Connection c) throws SQLException {
            ids.clear();
            names.clear();
            int max = 0;
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("SELECT id, name FROM " + table.table())) {
                while (r.next()) {
                    ids.put(r.getString(2), r.getInt(1));
                    names.put(r.getInt(1), r.getString(2));
                    max = Math.max(max, r.getInt(1));
                }
            }
            next.set(max + 1);
        }
    }

    public static final Db INSTANCE = new Db();

    public final Names worlds = new Names(Table.WORLD);
    public final Names materials = new Names(Table.MATERIAL);
    public final Names entities = new Names(Table.ENTITY_TYPE);
    public final Names blockData = new Names(Table.BLOCKDATA);

    private final Map<String, Integer> userIds = new ConcurrentHashMap<>();
    private final Map<Integer, String> userNames = new ConcurrentHashMap<>();
    private final Map<Integer, String> userUuids = new ConcurrentHashMap<>();
    private final AtomicInteger nextUser = new AtomicInteger(1);
    private final AtomicLong nextRow = new AtomicLong(1);

    private final LinkedBlockingQueue<Object> queue = new LinkedBlockingQueue<>();
    private final AtomicInteger queuedRows = new AtomicInteger();
    private final AtomicLong dropped = new AtomicLong();
    private volatile boolean running;
    private volatile String problem;
    private Thread worker;
    private volatile Backend backend;
    private Path folder;
    private final AtomicInteger waitingJobs = new AtomicInteger();

    private Db() {
    }

    public boolean isRunning() {
        return running;
    }

    /** @return the name of the database in use */
    public String label() {
        Backend b = backend;
        return b == null ? "none" : b.type.label;
    }

    public int queued() {
        return queuedRows.get();
    }

    public long droppedRows() {
        return dropped.get();
    }

    /** @return the current connection problem, or null when all is well */
    public String problem() {
        return problem;
    }

    // --- lifecycle ---

    public void start(Path folder) throws Exception {
        this.folder = folder;
        backend = open(folder);
        load();
        problem = null;
        running = true;
        worker = new Thread(this::work, "CoreProtect database");
        worker.setDaemon(true);
        worker.setPriority(Thread.MIN_PRIORITY + 1);
        worker.start();
    }

    private static Backend open(Path folder) throws Exception {
        Backend.Type type = Backend.Type.of(Settings.databaseType());
        if (type == null) {
            throw new IllegalArgumentException("Unknown database-type \"" + Settings.databaseType() + "\"; use duckdb, sqlite or mysql");
        }
        if (type != Backend.Type.DUCKDB || Files.exists(Backend.file(type, folder))) {
            return Backend.open(type, folder);
        }
        Backend duck;
        try {
            duck = Backend.open(type, folder);
        }
        catch (Exception | LinkageError e) {
            // Nothing is lost by using SQLite here: there is no DuckDB history yet.
            CoreProtectNeo.LOG.warn("DuckDB does not work on this machine, using SQLite instead", e);
            Settings.setDatabaseType("sqlite");
            return Backend.open(Backend.Type.SQLITE, folder);
        }
        if (Files.exists(Backend.file(Backend.Type.SQLITE, folder))) {
            // Version 1.0.0 had no DuckDB, so its history is in SQLite. Bring it along.
            Backend old = null;
            try {
                CoreProtectNeo.LOG.info("Copying the existing SQLite history to DuckDB");
                old = Backend.open(Backend.Type.SQLITE, folder);
                long rows = old.copyTo(duck);
                CoreProtectNeo.LOG.info("Copied {} rows. database.db is no longer used and can be deleted.", rows);
            }
            catch (Exception e) {
                CoreProtectNeo.LOG.error("Could not copy the SQLite history, so CoreProtect stays on SQLite", e);
                duck.close();
                Files.deleteIfExists(Backend.file(type, folder));
                Files.deleteIfExists(folder.resolve("database.duckdb.wal"));
                Settings.setDatabaseType("sqlite");
                return old != null ? old : Backend.open(Backend.Type.SQLITE, folder);
            }
            old.close();
        }
        return duck;
    }

    /** Copies everything to another kind of database and carries on there. Logging continues meanwhile; new rows wait in memory. */
    public CompletableFuture<Long> migrate(String to) {
        Backend.Type type = Backend.Type.of(to);
        if (type == null || type == backend.type) {
            return CompletableFuture.failedFuture(new IllegalArgumentException(type == null ? "Use duckdb, sqlite or mysql" : "Already using " + type.label));
        }
        return submit(c -> {
            Backend target = Backend.open(type, folder);
            long rows;
            try {
                rows = backend.copyTo(target);
            }
            catch (Exception e) {
                target.close();
                throw e;
            }
            backend.close();
            backend = target;
            return rows;
        });
    }

    public void optimize(boolean full) throws SQLException {
        backend.optimize(full);
    }

    /** Writes everything still queued, then closes the database. */
    public void stop() {
        if (!running) {
            return;
        }
        running = false;
        waitingJobs.incrementAndGet();
        queue.add(new Job<>(c -> null, new CompletableFuture<>()));
        try {
            worker.join(TimeUnit.SECONDS.toMillis(120));
            if (worker.isAlive()) {
                CoreProtectNeo.LOG.error("Gave up waiting for the database; {} rows were not saved", queuedRows.get());
                worker.interrupt();
            }
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        backend.close();
        queue.clear();
        queuedRows.set(0);
    }

    private void load() throws SQLException {
        for (Names n : List.of(worlds, materials, entities, blockData)) {
            n.load(backend.connection());
        }
        userIds.clear();
        userNames.clear();
        userUuids.clear();
        int max = 0;
        long row = 0;
        try (Statement s = backend.connection().createStatement()) {
            try (ResultSet r = s.executeQuery("SELECT id, name, uuid FROM " + Table.USER.table())) {
                while (r.next()) {
                    cacheUser(r.getInt(1), r.getString(2), r.getString(3));
                    max = Math.max(max, r.getInt(1));
                }
            }
            for (Table t : Table.values()) {
                if (t.event) {
                    try (ResultSet r = s.executeQuery("SELECT MAX(rowid) FROM " + t.table())) {
                        if (r.next()) {
                            row = Math.max(row, r.getLong(1));
                        }
                    }
                }
            }
        }
        nextUser.set(max + 1);
        nextRow.set(row + 1);
    }

    // --- users ---

    private void cacheUser(int id, String name, String uuid) {
        userNames.put(id, name);
        if (uuid != null && !uuid.isEmpty()) {
            userUuids.put(id, uuid);
            userIds.put(uuid, id);
        }
        userIds.put(name.toLowerCase(java.util.Locale.ROOT), id);
    }

    /** @param uuid the player's id, or null for a "#source" pseudo-user */
    public synchronized int user(String name, String uuid) {
        Integer id = uuid == null ? null : userIds.get(uuid);
        if (id == null) {
            Integer byName = userIds.get(name.toLowerCase(java.util.Locale.ROOT));
            if (byName != null && (uuid == null || !userUuids.containsKey(byName))) {
                id = byName;
            }
        }
        if (id == null) {
            id = nextUser.getAndIncrement();
            cacheUser(id, name, uuid);
            queue(new Row(Table.USER, id, name, uuid));
        }
        else if (uuid != null && (!name.equals(userNames.get(id)) || !userUuids.containsKey(id))) {
            int known = id;
            cacheUser(id, name, uuid);
            submit(c -> {
                try (PreparedStatement p = c.prepareStatement("UPDATE " + Table.USER.table() + " SET name=?, uuid=? WHERE id=?")) {
                    p.setString(1, name);
                    p.setString(2, uuid);
                    p.setInt(3, known);
                    p.executeUpdate();
                }
                return null;
            });
        }
        return id;
    }

    public Integer findUser(String name) {
        return userIds.get(name.toLowerCase(java.util.Locale.ROOT));
    }

    public String userName(int id) {
        return userNames.getOrDefault(id, "unknown");
    }

    public String userUuid(int id) {
        return userUuids.get(id);
    }

    public Iterable<String> userNames() {
        return userNames.values();
    }

    // --- queue ---

    public long nextRowId() {
        return nextRow.getAndIncrement();
    }

    public void queue(Row row) {
        if (queuedRows.get() >= Settings.MAX_QUEUE.get() && row.table.event) {
            if (dropped.getAndIncrement() == 0) {
                CoreProtectNeo.LOG.error("Database queue is full; new log rows are being dropped until it recovers");
            }
            return;
        }
        queuedRows.incrementAndGet();
        queue.add(row);
    }

    public <T> CompletableFuture<T> submit(Task<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (!running) {
            result.completeExceptionally(new IllegalStateException("CoreProtect's database is not running"));
            return result;
        }
        waitingJobs.incrementAndGet();
        queue.add(new Job<>(task, result));
        return result;
    }

    private void work() {
        List<Object> batch = new ArrayList<>();
        while (running || !queue.isEmpty()) {
            try {
                Object first = queue.poll(500, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                if (first instanceof Row) {
                    batch.clear();
                    batch.add(first);
                    // Let rows collect into one transaction: many tiny ones wear out the disk and suit DuckDB badly. A lookup never waits for this.
                    for (int i = 0; i < 20 && running && waitingJobs.get() == 0 && queue.size() < 5000; i++) {
                        Thread.sleep(50);
                    }
                    while (batch.size() < 20000 && queue.peek() instanceof Row) {
                        batch.add(queue.poll());
                    }
                    writeUntilDone(batch);
                    queuedRows.addAndGet(-batch.size());
                }
                else {
                    runJob((Job<?>) first);
                }
            }
            catch (InterruptedException e) {
                return;
            }
            catch (Throwable t) {
                CoreProtectNeo.LOG.error("Unexpected error on the database thread", t);
            }
        }
    }

    private <T> void runJob(Job<T> job) {
        waitingJobs.decrementAndGet();
        try {
            if (!backend.valid()) {
                backend.reconnect();
            }
            job.result.complete(job.task.run(backend.connection()));
        }
        catch (Throwable t) {
            job.result.completeExceptionally(t);
        }
    }

    private void writeUntilDone(List<Object> batch) throws InterruptedException {
        for (int attempt = 0;; attempt++) {
            try {
                backend.write(batch);
                if (problem != null) {
                    CoreProtectNeo.LOG.info("Database connection recovered");
                    problem = null;
                }
                return;
            }
            catch (Exception e) {
                try {
                    backend.connection().rollback();
                }
                catch (SQLException ignored) {
                    // the connection is gone; the reconnect below replaces it
                }
                if (backend.valid() && attempt > 0) {
                    // The connection works, so the data is at fault. Save what can be saved instead of blocking forever.
                    salvage(batch);
                    return;
                }
                problem = String.valueOf(e.getMessage());
                CoreProtectNeo.LOG.warn("Could not write to the database, retrying: {}", problem);
                if (!running && attempt >= 5) {
                    CoreProtectNeo.LOG.error("Giving up on {} rows because the server is stopping", batch.size());
                    return;
                }
                Thread.sleep(Math.min(30_000, 1000L << Math.min(attempt, 5)));
                try {
                    backend.reconnect();
                }
                catch (SQLException again) {
                    problem = String.valueOf(again.getMessage());
                }
            }
        }
    }

    private void salvage(List<Object> batch) {
        for (Object o : batch) {
            try {
                backend.write(List.of(o));
            }
            catch (Exception e) {
                CoreProtectNeo.LOG.error("Skipped one bad row for {}", ((Row) o).table, e);
                try {
                    backend.connection().rollback();
                }
                catch (SQLException ignored) {
                    // next write reports it
                }
            }
        }
        problem = null;
    }

    public static byte[] compress(CompoundTag tag) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        NbtIo.writeCompressed(tag, out);
        return out.toByteArray();
    }

    public static CompoundTag decompress(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        try {
            return NbtIo.readCompressed(new ByteArrayInputStream(data), NbtAccounter.unlimitedHeap());
        }
        catch (IOException e) {
            CoreProtectNeo.LOG.warn("Unreadable stored data", e);
            return null;
        }
    }
}
