package com.aitoubiao.config;

import com.aitoubiao.service.MigrationService;
import com.aitoubiao.service.CrawlerService;
import com.aitoubiao.service.SchedulerService;
import com.aitoubiao.service.SecurityService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

@Component
public class StartupInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StartupInitializer.class);
    private final SecurityService security;
    private final MigrationService migration;
    private final CrawlerService crawler;
    private final SchedulerService scheduler;
    private final AppProperties props;
    public StartupInitializer(SecurityService security, MigrationService migration, CrawlerService crawler, SchedulerService scheduler, AppProperties props) {
        this.security = security; this.migration = migration; this.crawler = crawler; this.scheduler = scheduler; this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        migration.migrateIfEnabled();
        String password = security.ensureAdmin(props.getAdminPassword(), java.nio.file.Path.of(props.getDataDir()));
        if (password != null) {
            if (props.getAdminPassword() == null || props.getAdminPassword().isEmpty()) log.warn("已创建初始管理员 admin，密码见 data/初始管理员密码.txt");
            else log.info("已创建初始管理员 admin");
        }
        try { crawler.ensureDefaultSources(); } catch (Exception e) { log.error("初始化默认采集来源失败", e); }
        scheduler.start();
    }
}
