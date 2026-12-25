import { defineStore } from 'pinia';
import { ElMessage } from 'element-plus';
import { get } from '@/api/http';

export const useJobsStore = defineStore('jobs', {
  state: () => ({ visible: false, title: '', progress: 0, total: 0, message: '', status: 'running', jobId: 0, closedByUser: false }),
  actions: {
    async run(title: string, start: () => Promise<any>): Promise<any> {
      const res = await start();
      if (!res || !res.job_id) return res;
      this.title = title; this.progress = 0; this.total = 0; this.message = '已提交，正在处理…';
      this.status = 'running'; this.jobId = res.job_id; this.visible = true; this.closedByUser = false;
      return new Promise((resolve, reject) => {
        const tick = () => {
          get<any>('/api/jobs/' + res.job_id, { quiet: true }).then(j => {
            this.progress = j.progress || 0; this.total = j.total || 0; this.message = j.message || '处理中…';
            if (j.status === 'done') {
              this.status = 'done'; this.visible = false;
              resolve(j);
            } else if (j.status === 'error') {
              this.status = 'error'; this.visible = false;
              ElMessage.error({ message: j.message || '任务失败', duration: 6000 });
              reject(new Error(j.message || '任务失败'));
            } else setTimeout(tick, 1500);
          }).catch(() => setTimeout(tick, 3000));
        };
        tick();
      });
    },
    background() { this.visible = false; this.closedByUser = true; },
  },
});
