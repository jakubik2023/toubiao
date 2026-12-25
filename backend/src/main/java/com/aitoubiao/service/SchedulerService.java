package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Time;
import com.aitoubiao.config.AppProperties;
import org.quartz.CronScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

@Service
public class SchedulerService {
    private static final Logger log = LoggerFactory.getLogger(SchedulerService.class);
    private final Scheduler scheduler;
    private final SettingsService settings;
    private final CrawlerService crawler;
    private final NotifyService notify;
    private final Db db;
    private final AppProperties props;
    private boolean started = false;

    public SchedulerService(Scheduler scheduler, SettingsService settings, CrawlerService crawler,
                            NotifyService notify, Db db, AppProperties props) {
        this.scheduler = scheduler; this.settings = settings; this.crawler = crawler;
        this.notify = notify; this.db = db; this.props = props;
    }

    private TimeZone tz() { return TimeZone.getTimeZone(ZoneId.of(props.getTimezone())); }

    public void start() {
        if (started || !props.isSchedulerEnabled()) return;
        started = true;
        try {
            scheduler.getContext().put("schedulerService", this);
            configure();
            if (!scheduler.isStarted()) scheduler.start();
        } catch (Exception e) { log.error("启动定时任务失败", e); }
        scheduleCatchUp(45, 60);
    }

    public void configure() {
        try {
            for (String id : new String[]{"crawl", "digest", "reminders", "cleanup"}) scheduler.deleteJob(JobKey.jobKey(id, "aitoubiao"));
            List<String> hours = new ArrayList<>();
            for (String x : settings.getString("crawl_hours").split(",")) { x = x.trim(); if (x.matches("\\d{1,2}") && Integer.parseInt(x) >= 0 && Integer.parseInt(x) <= 23) hours.add(x); }
            if (hours.isEmpty()) hours.add("8");
            schedule("crawl", "crawl", "0 5 " + String.join(",", hours) + " * * ?");
            int[] h = hm(settings.getString("digest_time"), 8, 30);
            schedule("digest", "digest", "0 " + h[1] + " " + h[0] + " * * ?");
            int[] r = hm(settings.getString("reminder_time"), 9, 0);
            schedule("reminders", "reminders", "0 " + r[1] + " " + r[0] + " * * ?");
            schedule("cleanup", "cleanup", "0 30 3 * * ?");
        } catch (Exception e) { log.error("配置定时任务失败", e); }
    }

    private static int[] hm(String value, int dh, int dm) {
        try { String[] p = (value == null || value.isBlank() ? dh + ":" + dm : value).split(":"); int h = Integer.parseInt(p[0].trim()), m = Integer.parseInt(p[1].trim()); if (h >= 0 && h <= 23 && m >= 0 && m <= 59) return new int[]{h, m}; } catch (Exception ignored) {}
        return new int[]{dh, dm};
    }

    private void schedule(String id, String task, String cron) throws Exception {
        JobDetail jd = JobBuilder.newJob(TaskJob.class).withIdentity(id, "aitoubiao").usingJobData("task", task).build();
        Trigger tr = TriggerBuilder.newTrigger().withIdentity(id + "-trigger", "aitoubiao")
                .withSchedule(CronScheduleBuilder.cronSchedule(cron).inTimeZone(tz()).withMisfireHandlingInstructionFireAndProceed())
                .forJob(jd).build();
        scheduler.scheduleJob(jd, tr);
    }

    public void scheduleCatchUp(int delaySeconds, int staleMinutes) {
        try {
            if (!props.isSchedulerEnabled() || !settings.getBool("crawl_enabled")) return;
            if (db.count("SELECT COUNT(*) FROM sources WHERE enabled = 1") == 0) return;
            Object last = db.scalar("SELECT MAX(started_at) FROM crawl_runs");
            String threshold = Time.now().minusMinutes(staleMinutes).format(Time.FULL);
            if (last != null && String.valueOf(last).compareTo(threshold) > 0) return;
            Date runAt = Date.from(LocalDateTime.now().plusSeconds(delaySeconds).atZone(ZoneId.of(props.getTimezone())).toInstant());
            JobDetail jd = JobBuilder.newJob(TaskJob.class).withIdentity("catch_up", "aitoubiao").usingJobData("task", "crawl").build();
            Trigger tr = TriggerBuilder.newTrigger().withIdentity("catch_up-trigger", "aitoubiao").forJob(jd)
                    .startAt(runAt).withSchedule(SimpleScheduleBuilder.simpleSchedule().withMisfireHandlingInstructionFireNow()).build();
            scheduler.deleteJob(jd.getKey());
            scheduler.scheduleJob(jd, tr);
            log.info("距上次采集已超过 {} 分钟，{} 秒后自动补采一次", staleMinutes, delaySeconds);
        } catch (Exception e) { log.error("安排启动补采失败", e); }
    }

    public void runTask(String task) {
        try {
            switch (task) {
                case "crawl" -> { if (settings.getBool("crawl_enabled")) crawler.runAll("schedule"); }
                case "digest" -> notify.dailyDigest();
                case "reminders" -> notify.dailyReminders();
                case "cleanup" -> cleanup();
                default -> {}
            }
        } catch (Exception e) { log.error("定时任务 {} 失败", task, e); }
    }

    public void cleanup() {
        int keep = settings.getInt("crawl_keep_days"); if (keep <= 0) keep = 180;
        String before = Time.now().minusDays(keep).format(Time.DAY);
        List<Map<String, Object>> rows = db.q("SELECT id FROM notices WHERE created_at < ? AND id NOT IN (SELECT notice_id FROM projects WHERE notice_id IS NOT NULL) AND id NOT IN (SELECT notice_id FROM matches WHERE status IN ('fav','project'))", before);
        for (Map<String, Object> row : rows) {
            long id = ((Number) row.get("id")).longValue();
            db.ex("DELETE FROM matches WHERE notice_id = ?", id);
            db.ex("DELETE FROM notices WHERE id = ?", id);
            try { Files.deleteIfExists(Path.of(props.getDataDir(), "snapshots", id + ".html")); } catch (Exception ignored) {}
        }
        db.ex("DELETE FROM notifications WHERE created_at < ? AND read = 1", before);
    }

    public Map<String, String> nextRuns() {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            for (String id : new String[]{"crawl", "digest", "reminders", "cleanup"}) {
                var triggers = scheduler.getTriggersOfJob(JobKey.jobKey(id, "aitoubiao"));
                if (triggers.isEmpty()) continue;
                Date next = triggers.get(0).getNextFireTime();
                out.put(id, next == null ? "" : next.toInstant().atZone(ZoneId.of(props.getTimezone())).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")));
            }
        } catch (Exception e) { log.warn("读取下次任务时间失败: {}", e.getMessage()); }
        return out;
    }
}
