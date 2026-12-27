package net.coreprotect.neoforge.db;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import net.coreprotect.neoforge.CoreProtectNeo;
import net.coreprotect.neoforge.Settings;
import net.minecraft.nbt.CompoundTag;

/** One open database of one kind. Everything that differs between DuckDB, SQLite and MySQL is in here. */
final class Backend {

    enum Type {
        DUCKDB("DuckDB", "org.duckdb.DuckDBDriver"), SQLITE("SQLite", "org.sqlite.JDBC"), MYSQL("MySQL", "org.mariadb.jdbc.Driver");

        final String label;
        final String driver;

        Type(String label, String driver) {
            this.label = label;
            this.driver = driver;
        }

        static Type of(String name) {
            return switch (name.toLowerCase(Locale.ROOT)) {
                case "duckdb" -> DUCKDB;
                case "sqlite" -> SQLITE;
                case "mysql", "mariadb" -> MYSQL;
                default -> null;
            };
        }
    }

    private static final String DUCKDB_VERSION = "2.0.1.0";
    /** Only the build for 64-bit Intel/AMD Linux ships inside the mod; each of these is another 15 to 25 MB. */
    private static final Map<String, String> DUCKDB_BUILDS = Map.of(
            "linux_arm64", "f8f0da5962fafd78808bf6cfadabcdebeb27b6472e24207fb39661ee76b1148d",
            "linux_amd64_musl", "0cf2af57664b81f4cd967802c8a7f8b499680113fc67c34477dcd63b91ada11e",
            "linux_arm64_musl", "ace01fa54c40147135223fe4b8d58eb409c8051a847eeb7e88c78634db1d6946",
            "macos_amd64", "793195b834714e98a0e68ca486cd17bad4771c18e472b7a0d08bad5d0859bd82",
            "macos_arm64", "b2fb7a77215facc690a42bc2da27976208216f0da1799561e62c27e201b38e30",
            "windows_amd64", "c6b71739485bacccf02fdb550f5e49396ce53c94882177cc65afbeb85c7eed64",
            "windows_arm64", "2983f5cf74177797a28d875b67a15c791a5aad6ceba1524518ac77c732b31ab4");
    /** Loaded once per run: a native library should not be loaded again for every world opened. */
    private static final Map<Type, Driver> DRIVERS = new ConcurrentHashMap<>();

    final Type type;
    private final Path folder;
    private final Driver driver;
    private Connection connection;

    private Backend(Type type, Path folder) throws Exception {
        this.type = type;
        this.folder = folder;
        Driver d = DRIVERS.get(type);
        if (d == null) {
            DRIVERS.put(type, d = loadDriver());
        }
        this.driver = d;
        this.connection = connect();
    }

    static Backend open(Type type, Path folder) throws Exception {
        Files.createDirectories(folder);
        Backend b = new Backend(type, folder);
        try {
            b.createTables();
        }
        catch (SQLException e) {
            b.close();
            throw e;
        }
        return b;
    }

    static Path file(Type type, Path folder) {
        return switch (type) {
            case DUCKDB -> folder.resolve("database.duckdb");
            case SQLITE -> folder.resolve("database.db");
            case MYSQL -> null;
        };
    }

    Connection connection() {
        return connection;
    }

    boolean valid() {
        try {
            return connection.isValid(5);
        }
        catch (SQLException e) {
            return false;
        }
    }

    void reconnect() throws SQLException {
        close();
        connection = connect();
    }

    void close() {
        try {
            if (connection != null) {
                connection.close();
            }
        }
        catch (SQLException ignored) {
            // already closed
        }
    }

    // --- drivers ---

    /** The drivers live in their own class loader, so another mod shipping a different version of the same driver cannot clash. */
    private Driver loadDriver() throws Exception {
        String name = type.name().toLowerCase(Locale.ROOT);
        Path lib = folder.resolve("lib");
        Files.createDirectories(lib);
        String build = type == Type.DUCKDB ? platform() : null;
        Path jar = lib.resolve(name + (build == null ? "" : "-" + DUCKDB_VERSION + "-" + build) + "-driver.jar");
        if (build != null && DUCKDB_BUILDS.containsKey(build)) {
            download(build, jar);
        }
        else {
            try (InputStream in = Backend.class.getResourceAsStream("/coreprotect_drivers/" + name + ".driver")) {
                if (in == null) {
                    throw new IOException("Bundled driver " + name + " is missing from the mod file");
                }
                Files.copy(in, jar, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        URLClassLoader loader = new URLClassLoader(new URL[] { jar.toUri().toURL() }, ClassLoader.getPlatformClassLoader());
        return (Driver) Class.forName(type.driver, true, loader).getDeclaredConstructor().newInstance();
    }

    private static String platform() {
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        arch = arch.equals("aarch64") || arch.equals("arm64") ? "arm64" : arch.equals("amd64") || arch.equals("x86_64") ? "amd64" : arch;
        String build = (os.contains("win") ? "windows_" : os.contains("mac") ? "macos_" : "linux_") + arch;
        if (os.contains("linux") && Files.exists(Path.of("/lib/ld-musl-" + (arch.equals("arm64") ? "aarch64" : "x86_64") + ".so.1"))) {
            build += "_musl";
        }
        return build;
    }

    private static void download(String build, Path jar) throws Exception {
        String wanted = DUCKDB_BUILDS.get(build);
        if (Files.exists(jar) && sha256(jar).equals(wanted)) {
            return;
        }
        URI uri = URI.create("https://repo1.maven.org/maven2/org/duckdb/duckdb_jdbc/" + DUCKDB_VERSION + "/duckdb_jdbc-" + DUCKDB_VERSION + "-" + build + ".jar");
        CoreProtectNeo.LOG.info("Downloading DuckDB for {} (once): {}", build, uri);
        Path part = jar.resolveSibling(jar.getFileName() + ".part");
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build()) {
            HttpResponse<Path> r = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(3)).build(), HttpResponse.BodyHandlers.ofFile(part));
            if (r.statusCode() != 200 || !sha256(part).equals(wanted)) {
                Files.deleteIfExists(part);
                throw new IOException("Could not download DuckDB: status " + r.statusCode() + " or wrong checksum");
            }
        }
        Files.move(part, jar, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[1 << 16];
            for (int n = in.read(buffer); n > 0; n = in.read(buffer)) {
                digest.update(buffer, 0, n);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private Connection connect() throws SQLException {
        Properties p = new Properties();
        return switch (type) {
            case DUCKDB -> {
                Path file = file(type, folder).toAbsolutePath();
                p.setProperty("memory_limit", Settings.DUCKDB_MEMORY.get());
                p.setProperty("threads", String.valueOf(Settings.DUCKDB_THREADS.get()));
                p.setProperty("temp_directory", file + ".tmp");
                p.setProperty("max_temp_directory_size", "10GB");
                // It only ever needs its own file.
                p.setProperty("enable_external_access", "false");
                p.setProperty("autoload_known_extensions", "false");
                p.setProperty("autoinstall_known_extensions", "false");
                yield driver.connect("jdbc:duckdb:" + file, p);
            }
            case SQLITE -> {
                Connection c = driver.connect("jdbc:sqlite:" + file(type, folder).toAbsolutePath(), p);
                try (Statement s = c.createStatement()) {
                    s.execute("PRAGMA journal_mode=WAL");
                    s.execute("PRAGMA synchronous=NORMAL");
                    s.execute("PRAGMA busy_timeout=10000");
                }
                yield c;
            }
            case MYSQL -> {
                p.setProperty("user", Settings.MYSQL_USERNAME.get());
                p.setProperty("password", Settings.MYSQL_PASSWORD.get());
                p.setProperty("sslMode", Settings.MYSQL_SSL.get() ? "trust" : "disable");
                p.setProperty("connectTimeout", "10000");
                p.setProperty("useBulkStmts", "true");
                yield driver.connect("jdbc:mariadb://" + Settings.MYSQL_HOST.get() + ":" + Settings.MYSQL_PORT.get() + "/" + Settings.MYSQL_DATABASE.get(), p);
            }
        };
    }

    // --- tables ---

    private String column(Table t, String d) {
        return switch (type) {
            case MYSQL -> {
                d = d.replace(" BLOB", " MEDIUMBLOB");
                yield t == Table.USER || d.equals("uuid TEXT") || d.equals("target TEXT") ? d.replace(" TEXT", " VARCHAR(100)") : d;
            }
            case SQLITE -> d.replace(" BIGINT", " INTEGER"); // makes rowid SQLite's own row number
            case DUCKDB -> d;
        };
    }

    private void createTables() throws SQLException {
        try (Statement s = connection.createStatement()) {
            for (Table t : Table.values()) {
                List<String> parts = new ArrayList<>();
                for (String d : t.definitions) {
                    parts.add(column(t, d));
                }
                // DuckDB finds rows by skipping blocks of data; a key or index there would only cost memory and slow down writing.
                if (type != Type.DUCKDB) {
                    parts.add("PRIMARY KEY (" + t.columns[0] + ")");
                }
                s.execute("CREATE TABLE IF NOT EXISTS " + t.table() + " (" + String.join(", ", parts) + ")" + (type == Type.MYSQL ? " ENGINE=InnoDB DEFAULT CHARACTER SET utf8mb4" : ""));
                if (type != Type.DUCKDB && t.event && t != Table.MOVE && t != Table.SHIP) {
                    index(s, t, "loc", "wid, x, z");
                    index(s, t, "user", "user_id, time");
                    index(s, t, "time", "time");
                }
            }
        }
    }

    private void index(Statement s, Table t, String name, String columns) throws SQLException {
        String index = t.table() + "_" + name;
        if (type == Type.MYSQL) {
            try (ResultSet r = s.executeQuery("SHOW INDEX FROM " + t.table() + " WHERE Key_name='" + index + "'")) {
                if (r.next()) {
                    return;
                }
            }
            s.execute("CREATE INDEX " + index + " ON " + t.table() + " (" + columns + ")");
        }
        else {
            s.execute("CREATE INDEX IF NOT EXISTS " + index + " ON " + t.table() + " (" + columns + ")");
        }
    }

    /** Reclaims space after rows were deleted. */
    void optimize(boolean full) throws SQLException {
        try (Statement s = connection.createStatement()) {
            switch (type) {
                case DUCKDB -> s.execute("CHECKPOINT");
                case SQLITE -> {
                    if (full) {
                        s.execute("VACUUM");
                    }
                }
                case MYSQL -> {
                    for (Table t : Table.values()) {
                        if (full) {
                            s.execute("OPTIMIZE TABLE " + t.table());
                        }
                    }
                }
            }
        }
    }

    // --- writing ---

    /** Writes all rows in one transaction, or none of them. */
    void write(List<?> rows) throws Exception {
        connection.setAutoCommit(false);
        try {
            if (type == Type.DUCKDB) {
                append(rows);
            }
            else {
                insert(rows);
            }
            connection.commit();
        }
        finally {
            try {
                connection.setAutoCommit(true);
            }
            catch (SQLException ignored) {
                // handled by the caller's reconnect
            }
        }
    }

    private void insert(List<?> rows) throws Exception {
        Map<Table, PreparedStatement> statements = new EnumMap<>(Table.class);
        try {
            for (Object o : rows) {
                Row row = (Row) o;
                PreparedStatement p = statements.get(row.table);
                if (p == null) {
                    p = connection.prepareStatement("INSERT INTO " + row.table.table() + " (" + String.join(", ", row.table.columns) + ") VALUES (?" + ", ?".repeat(row.table.columns.length - 1) + ")");
                    statements.put(row.table, p);
                }
                for (int i = 0; i < row.values.length; i++) {
                    Object v = row.values[i] instanceof CompoundTag tag ? Db.compress(tag) : row.values[i];
                    if (v instanceof byte[] bytes) {
                        p.setBytes(i + 1, bytes);
                    }
                    else {
                        p.setObject(i + 1, v);
                    }
                }
                p.addBatch();
            }
            for (PreparedStatement p : statements.values()) {
                p.executeBatch();
            }
        }
        finally {
            for (PreparedStatement p : statements.values()) {
                try {
                    p.close();
                }
                catch (SQLException ignored) {
                    // nothing left to release
                }
            }
        }
    }

    /** DuckDB's bulk loader. Its classes are only visible inside the driver's class loader, hence the handles. */
    private record Appender(MethodHandle create, MethodHandle begin, MethodHandle end, MethodHandle close, MethodHandle nothing, MethodHandle integer, MethodHandle big, MethodHandle real, MethodHandle text, MethodHandle bytes) {
    }

    private static volatile Appender appender;

    private Appender appender() throws ReflectiveOperationException {
        if (appender == null) {
            Class<?> c = connection.getClass();
            Class<?> a = Class.forName("org.duckdb.DuckDBAppender", true, c.getClassLoader());
            MethodHandles.Lookup l = MethodHandles.publicLookup();
            appender = new Appender(l.unreflect(c.getMethod("createAppender", String.class)).asType(MethodType.methodType(Object.class, Connection.class, String.class)),
                    call(l, a, "beginRow"), call(l, a, "endRow"), call(l, a, "close"), call(l, a, "appendNull"), call(l, a, "append", int.class), call(l, a, "append", long.class), call(l, a, "append", double.class),
                    call(l, a, "append", String.class), call(l, a, "append", byte[].class));
        }
        return appender;
    }

    private static MethodHandle call(MethodHandles.Lookup l, Class<?> owner, String name, Class<?>... args) throws ReflectiveOperationException {
        return l.unreflect(owner.getMethod(name, args)).asType(MethodType.methodType(void.class, Object.class, args));
    }

    private void append(List<?> rows) throws Exception {
        Map<Table, List<Row>> byTable = new EnumMap<>(Table.class);
        for (Object o : rows) {
            byTable.computeIfAbsent(((Row) o).table, t -> new ArrayList<>()).add((Row) o);
        }
        Appender a = appender();
        try {
            for (Map.Entry<Table, List<Row>> e : byTable.entrySet()) {
                Object to = (Object) a.create.invokeExact(connection, e.getKey().table());
                try {
                    for (Row row : e.getValue()) {
                        a.begin.invokeExact(to);
                        for (Object v : row.values) {
                            switch (v) {
                                case null -> a.nothing.invokeExact(to);
                                case Integer i -> a.integer.invokeExact(to, i.intValue());
                                case Long l -> a.big.invokeExact(to, l.longValue());
                                case Double d -> a.real.invokeExact(to, d.doubleValue());
                                case String s -> a.text.invokeExact(to, s);
                                case CompoundTag tag -> a.bytes.invokeExact(to, Db.compress(tag));
                                case byte[] b -> a.bytes.invokeExact(to, b);
                                default -> throw new IllegalArgumentException("Cannot store " + v.getClass());
                            }
                        }
                        a.end.invokeExact(to);
                    }
                }
                finally {
                    a.close.invokeExact(to); // also hands the rows over
                }
            }
        }
        catch (Exception | Error e) {
            throw e;
        }
        catch (Throwable t) {
            throw new SQLException(t);
        }
    }

    // --- copying ---

    long count(Table t) throws SQLException {
        try (Statement s = connection.createStatement(); ResultSet r = s.executeQuery("SELECT COUNT(*) FROM " + t.table())) {
            r.next();
            return r.getLong(1);
        }
    }

    /** Copies everything into an empty database. @return the number of rows */
    long copyTo(Backend to) throws Exception {
        for (Table t : Table.values()) {
            if (to.count(t) > 0) {
                throw new SQLException("The target database already holds CoreProtect data");
            }
        }
        long total = 0;
        for (Table t : Table.values()) {
            long after = Long.MIN_VALUE;
            String key = t.columns[0];
            while (true) {
                List<Row> batch = new ArrayList<>();
                try (Statement s = connection.createStatement(); ResultSet r = s.executeQuery("SELECT " + String.join(", ", t.columns) + " FROM " + t.table() + " WHERE " + key + " > " + after + " ORDER BY " + key + " LIMIT 20000")) {
                    while (r.next()) {
                        Object[] v = new Object[t.columns.length];
                        for (int i = 0; i < v.length; i++) {
                            String d = t.definitions[i];
                            Object x = d.endsWith(" BLOB") ? r.getBytes(i + 1) : d.endsWith(" TEXT") ? r.getString(i + 1) : d.endsWith(" DOUBLE") ? (Object) r.getDouble(i + 1) : d.endsWith(" BIGINT") ? (Object) r.getLong(i + 1) : (Object) r.getInt(i + 1);
                            v[i] = r.wasNull() ? null : x;
                        }
                        after = ((Number) v[0]).longValue();
                        batch.add(new Row(t, v));
                    }
                }
                if (batch.isEmpty()) {
                    break;
                }
                to.write(batch);
                total += batch.size();
            }
            if (count(t) != to.count(t)) {
                throw new SQLException("Row counts differ after copying " + t.table());
            }
        }
        to.optimize(false);
        return total;
    }
}
