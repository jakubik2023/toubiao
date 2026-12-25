package com.aitoubiao.service;

import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 从旧 SQLite 库与本地文件目录导入数据（幂等、ON CONFLICT DO NOTHING）。 */
@Service
public class MigrationService {
    private static final Logger log = LoggerFactory.getLogger(MigrationService.class);
    private static final String[] TABLES = {
        "users", "sessions", "settings", "companies", "library_items", "files", "sources", "crawl_runs",
        "notices", "subscriptions", "matches", "projects", "project_events", "tender_docs", "bid_docs",
        "bid_sections", "section_versions", "checks", "platform_accounts", "notifications", "jobs",
        "ai_usage", "audit_logs"
    };
    private final JdbcTemplate jdbc;
    private final AppProperties props;
    private final StorageService storage;

    public MigrationService(JdbcTemplate jdbc, AppProperties props, StorageService storage) {
        this.jdbc = jdbc; this.props = props; this.storage = storage;
    }

    public boolean alreadyMigrated() {
        try {
            Object v = jdbc.query("SELECT value FROM meta WHERE key='legacy_migrated'", (rs, n) -> rs.getString(1)).stream().findFirst().orElse(null);
            return "1".equals(v);
        } catch (Exception e) { return false; }
    }

    public void migrateIfEnabled() {
        if (!props.getMigrate().isEnabled() || alreadyMigrated()) return;
        Path db = Path.of(props.getMigrate().getSqlitePath());
        if (!Files.exists(db)) { log.warn("旧 SQLite 路径不存在，跳过迁移：{}", db); return; }
        log.info("开始从旧 SQLite 迁移数据：{}", db);
        try (Connection src = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath())) {
            Map<String, List<String>> targetCols = tableColumns();
            for (String table : TABLES) {
                if (!targetCols.containsKey(table)) continue;
                List<String> sqliteCols = sqliteColumns(src, table);
                if (sqliteCols.isEmpty()) continue;
                List<String> cols = new ArrayList<>();
                for (String c : sqliteCols) if (targetCols.get(table).contains(c)) cols.add(c);
                if (cols.isEmpty()) continue;
                int copied = copyTable(src, table, cols);
                log.info("迁移表 {}：{} 行", table, copied);
            }
            resetSequences();
            migrateFiles();
            copyDir(Path.of(props.getMigrate().getLegacyFilesDir()).resolve("text"), Path.of(props.getDataDir(), "text"));
            copyDir(Path.of(props.getMigrate().getLegacySnapshotsDir()), Path.of(props.getDataDir(), "snapshots"));
            jdbc.update("INSERT INTO meta(key, value) VALUES ('legacy_migrated','1') ON CONFLICT (key) DO UPDATE SET value='1'");
            log.info("旧 SQLite 数据迁移完成");
        } catch (Exception e) {
            throw new IllegalStateException("旧数据迁移失败：" + e.getMessage(), e);
        }
    }

    private Map<String, List<String>> tableColumns() {
        Map<String, List<String>> out = new LinkedHashMap<>();
        jdbc.query("SELECT table_name, column_name FROM information_schema.columns WHERE table_schema='public'", rs -> {
            out.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
        });
        return out;
    }

    private List<String> sqliteColumns(Connection src, String table) throws Exception {
        List<String> cols = new ArrayList<>();
        try (Statement st = src.createStatement(); ResultSet rs = st.executeQuery("PRAGMA table_info(\"" + table + "\")")) {
            while (rs.next()) cols.add(rs.getString("name"));
        }
        return cols;
    }

    private int copyTable(Connection src, String table, List<String> cols) throws Exception {
        String select = "SELECT " + String.join(", ", cols.stream().map(c -> "\"" + c + "\"").toList()) + " FROM \"" + table + "\"";
        String insert = "INSERT INTO " + table + " (" + String.join(", ", cols) + ") VALUES ("
                + String.join(", ", cols.stream().map(c -> "?").toList()) + ") ON CONFLICT DO NOTHING";
        int n = 0;
        try (Statement st = src.createStatement(); ResultSet rs = st.executeQuery(select);
             Connection dst = jdbc.getDataSource().getConnection(); PreparedStatement ps = dst.prepareStatement(insert)) {
            while (rs.next()) {
                for (int i = 1; i <= cols.size(); i++) {
                    Object v = rs.getObject(i);
                    if (v == null) ps.setNull(i, Types.NULL);
                    else if (v instanceof Integer || v instanceof Long) ps.setLong(i, ((Number) v).longValue());
                    else if (v instanceof Number) ps.setDouble(i, ((Number) v).doubleValue());
                    else ps.setString(i, String.valueOf(v));
                }
                ps.addBatch();
                n++;
                if (n % 500 == 0) ps.executeBatch();
            }
            if (n % 500 != 0) ps.executeBatch();
        }
        return n;
    }

    private void resetSequences() {
        for (String table : TABLES) {
            try {
                jdbc.execute("SELECT setval(pg_get_serial_sequence('" + table + "','id'), COALESCE((SELECT MAX(id) FROM " + table + "), 0) + 1, false)");
            } catch (Exception ignored) { }
        }
    }

    private void migrateFiles() {
        Path base = Path.of(props.getMigrate().getLegacyFilesDir());
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, stored_path FROM files WHERE stored_path LIKE '%/files/%' OR stored_path LIKE 'files/%'");
        for (Map<String, Object> row : rows) {
            String old = String.valueOf(row.get("stored_path"));
            String rel = old.contains("/files/") ? old.substring(old.indexOf("/files/") + 1) : old;
            if (rel.startsWith("files/")) rel = rel.substring("files/".length());
            Path file = base.resolve(rel);
            if (!Files.exists(file)) { log.warn("旧文件缺失：{}", file); continue; }
            String key = "files/" + rel;
            try (InputStream in = Files.newInputStream(file)) {
                storage.put(key, in, Files.size(file), null);
                jdbc.update("UPDATE files SET stored_path = ? WHERE id = ?", key, row.get("id"));
            } catch (Exception e) { log.warn("迁移文件失败 {}：{}", file, e.getMessage()); }
        }
    }

    private void copyDir(Path from, Path to) throws Exception {
        if (from == null || !Files.isDirectory(from)) return;
        Files.createDirectories(to);
        try (var walk = Files.walk(from)) {
            for (Path p : walk.toList()) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(target);
                else { Files.createDirectories(target.getParent()); Files.copy(p, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING); }
            }
        }
    }
}
