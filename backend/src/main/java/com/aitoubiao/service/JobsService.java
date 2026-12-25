package com.aitoubiao.service;

import com.aitoubiao.common.Db;
import com.aitoubiao.common.Json;
import com.aitoubiao.common.Time;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Service
public class JobsService {
    private static final Logger log = LoggerFactory.getLogger(JobsService.class);
    private final Db db;
    private final ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();

    public interface JobTask {
        Object run(JobContext ctx) throws Exception;
    }
    public class JobContext {
        private final long jobId;
        JobContext(long jobId) { this.jobId = jobId; }
        public long id() { return jobId; }
        public void progress(int done, Integer total, String message) { JobsService.this.progress(jobId, done, total, message); }
        public void progress(int done, String message) { progress(done, null, message); }
    }

    public JobsService(Db db) { this.db = db; }

    public long start(String kind, Long userId, int total, String message, JobTask task) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("kind", kind);
        row.put("status", "running");
        row.put("progress", 0);
        row.put("total", total);
        row.put("message", message == null ? "" : message);
        row.put("created_by", userId);
        row.put("created_at", Time.nowStr());
        row.put("updated_at", Time.nowStr());
        long jid = db.insert("jobs", row);
        pool.submit(() -> {
            try {
                Object result = task.run(new JobContext(jid));
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("status", "done");
                upd.put("result_json", result == null ? "" : Json.encode(result));
                upd.put("updated_at", Time.nowStr());
                db.update("jobs", jid, upd);
            } catch (Throwable e) {
                StringWriter sw = new StringWriter();
                e.printStackTrace(new PrintWriter(sw));
                String trace = sw.toString();
                if (trace.length() > 2000) trace = trace.substring(trace.length() - 2000);
                Map<String, Object> upd = new LinkedHashMap<>();
                upd.put("status", "error");
                String msg = e.getClass().getSimpleName() + ": " + e.getMessage();
                upd.put("message", msg.length() > 1000 ? msg.substring(0, 1000) : msg);
                Map<String, Object> tr = new LinkedHashMap<>();
                tr.put("trace", trace);
                upd.put("result_json", Json.encode(tr));
                upd.put("updated_at", Time.nowStr());
                db.update("jobs", jid, upd);
                log.warn("后台任务 {} 失败: {}", kind, msg);
            }
        });
        return jid;
    }

    public void progress(long jobId, int done, Integer total, String message) {
        Map<String, Object> upd = new LinkedHashMap<>();
        upd.put("progress", done);
        upd.put("updated_at", Time.nowStr());
        if (total != null) upd.put("total", total);
        if (message != null && !message.isEmpty()) upd.put("message", message.length() > 1000 ? message.substring(0, 1000) : message);
        db.update("jobs", jobId, upd);
    }

    public Map<String, Object> get(long jobId) {
        Map<String, Object> j = db.get("jobs", jobId);
        if (j == null) return null;
        Object raw = j.remove("result_json");
        j.put("result", Json.parse(raw == null ? null : String.valueOf(raw), null));
        return j;
    }
}
