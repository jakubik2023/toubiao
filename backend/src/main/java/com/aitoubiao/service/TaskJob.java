package com.aitoubiao.service;

import org.quartz.DisallowConcurrentExecution;
import org.quartz.Job;
import org.quartz.JobExecutionContext;

@DisallowConcurrentExecution
public class TaskJob implements Job {
    @Override
    public void execute(JobExecutionContext ctx) {
        try {
            SchedulerService svc = (SchedulerService) ctx.getScheduler().getContext().get("schedulerService");
            if (svc != null) svc.runTask(ctx.getMergedJobDataMap().getString("task"));
        } catch (Exception ignored) { }
    }
}
