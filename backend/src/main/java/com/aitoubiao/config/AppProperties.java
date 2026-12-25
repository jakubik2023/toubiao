package com.aitoubiao.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class AppProperties {
    private String dataDir = "/app/data";
    private int maxUploadMb = 100;
    private String timezone = "Asia/Shanghai";
    private String version = "2.0.0";
    private boolean desktop = false;
    private boolean schedulerEnabled = true;
    private String adminPassword = "";
    private String encryptionKey = "";
    private int port = 8080;
    private Storage storage = new Storage();
    private Migrate migrate = new Migrate();

    public static class Storage {
        private String type = "minio";
        private String endpoint = "http://localhost:9000";
        private String accessKey = "aitoubiao";
        private String secretKey = "aitoubiao-secret";
        private String bucket = "aitoubiao";
        private String localDir = "/app/data/objects";
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public String getAccessKey() { return accessKey; }
        public void setAccessKey(String accessKey) { this.accessKey = accessKey; }
        public String getSecretKey() { return secretKey; }
        public void setSecretKey(String secretKey) { this.secretKey = secretKey; }
        public String getBucket() { return bucket; }
        public void setBucket(String bucket) { this.bucket = bucket; }
        public String getLocalDir() { return localDir; }
        public void setLocalDir(String localDir) { this.localDir = localDir; }
    }

    public static class Migrate {
        private boolean enabled = false;
        private String sqlitePath = "/legacy-data/bidding.db";
        private String legacyFilesDir = "/legacy-data/files";
        private String legacySnapshotsDir = "/legacy-data/snapshots";
        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getSqlitePath() { return sqlitePath; }
        public void setSqlitePath(String sqlitePath) { this.sqlitePath = sqlitePath; }
        public String getLegacyFilesDir() { return legacyFilesDir; }
        public void setLegacyFilesDir(String legacyFilesDir) { this.legacyFilesDir = legacyFilesDir; }
        public String getLegacySnapshotsDir() { return legacySnapshotsDir; }
        public void setLegacySnapshotsDir(String legacySnapshotsDir) { this.legacySnapshotsDir = legacySnapshotsDir; }
    }

    public String getDataDir() { return dataDir; }
    public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    public int getMaxUploadMb() { return maxUploadMb; }
    public void setMaxUploadMb(int maxUploadMb) { this.maxUploadMb = maxUploadMb; }
    public String getTimezone() { return timezone; }
    public void setTimezone(String timezone) { this.timezone = timezone; }
    public String getVersion() { return version; }
    public void setVersion(String version) { this.version = version; }
    public boolean isDesktop() { return desktop; }
    public void setDesktop(boolean desktop) { this.desktop = desktop; }
    public boolean isSchedulerEnabled() { return schedulerEnabled; }
    public void setSchedulerEnabled(boolean schedulerEnabled) { this.schedulerEnabled = schedulerEnabled; }
    public String getAdminPassword() { return adminPassword; }
    public void setAdminPassword(String adminPassword) { this.adminPassword = adminPassword; }
    public String getEncryptionKey() { return encryptionKey; }
    public void setEncryptionKey(String encryptionKey) { this.encryptionKey = encryptionKey; }
    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }
    public Storage getStorage() { return storage; }
    public void setStorage(Storage storage) { this.storage = storage; }
    public Migrate getMigrate() { return migrate; }
    public void setMigrate(Migrate migrate) { this.migrate = migrate; }
}