# AItoubiao 端到端验收测试

本目录是一套可重复运行的端到端验收脚本，目标实例默认是 `http://127.0.0.1:8610`（Vue 3 + Spring Boot v2.0.0）。

## 覆盖范围

- 认证：图形验证码、验证码一次性与过期、登录失败限速、Cookie/Bearer 会话、改密、退出。
- 角色权限矩阵：admin / manager / sales / writer / reviewer / finance 的允许与拒绝场景。
- AI 与通知：mock OpenAI 兼容服务、模型连接测试、AI 解读/资格复核/体检/章节生成/改写、企业微信/钉钉/飞书 Webhook 推送测试与脱敏。
- 企业资料域：企业主体、文件上传下载、六类资料库、导入 Word、订阅规则与预览/重匹配、平台账号字段校验。
- 标讯中心：粘贴正文导入、URL 导入、采集详情、订阅匹配、匹配状态、AI 解读与复核、自定义来源采集、运行历史。
- 投标项目全流程：立项、招标文件解析、清单与导出、标书章节增删改/移动/版本/恢复、报价、AI 生成与批量生成、合规体检、审核通过/退回、投递、开标结果与历史标书归档。
- 系统：工作台、数据看板、通知、日报、任务轮询、操作日志、设置脱敏、采集运行历史。
- UI 走查：39 个页面（含登录页、一级/二级导航、详情与编辑页）的打开状态、截图、控制台/页面/HTTP 错误与横向溢出检查。

## 前置条件

1. 新栈已启动并可访问：`http://127.0.0.1:8610/api/health` 返回 `ok: true`。
2. Docker 可用，存在容器：`aitoubiao-v2-db`（PostgreSQL）与 `aitoubiao-v2-redis`（Redis）。
3. 宿主机上安装 Python 3（依赖 `requests`、`python-docx`）与 Node.js 20+。
4. 宿主机 18998（mock 采集站点）与 18999（mock LLM/Webhook）端口空闲；Docker 容器可通过 `E2E_HOST_IP`（默认 `172.26.0.1`）访问宿主机。
5. UI 走查需要 `playwright-core`：默认从 `/tmp/pw/node_modules/playwright-core` 加载，也可用环境变量 `E2E_PW_MODULES` 指定；浏览器默认 `/home/jakubik/.cache/ms-playwright/chromium-1208/chrome-linux/chrome`，可用 `E2E_CHROMIUM` 指定。

## 运行

```bash
cd /home/jakubik/Documents/AItoubiao/tests/e2e
python3 -u run_e2e.py
```

可选环境变量：

- `E2E_BASE`：被测地址，默认 `http://127.0.0.1:8610`。
- `E2E_HOST_IP`：容器访问宿主机的地址，默认 `172.26.0.1`。
- `E2E_PW_MODULES` / `E2E_CHROMIUM`：UI 走查的 playwright-core 与 Chromium 路径。

退出码 0 表示全部断言通过、接口清单无遗漏且清理成功；否则为 1。

## 隔离与清理策略

- 测试开始前备份真实 `settings` 与 `sources` 到 `.backup.json`，并临时停用全部真实采集来源；为真实 admin 只插入临时 session 用于请求，不修改其密码。
- 测试使用独立用户 `e2e_admin` 及 `e2e_manager`/`e2e_sales`/`e2e_writer`/`e2e_reviewer`/`e2e_finance`，测试结束后全部删除。
- 通过 API 创建的企业、订阅、账号、文件、标讯、项目等若未加入保留清单，会在清理阶段删除；`settings`、`sources` 恢复原值，真实采集运行记录保留。
- mock LLM 返回固定 JSON，不消耗真实模型额度；真实 AI 配置只在测试期间临时指向 mock，结束后恢复真实 LLM 配置。
- 清理后如失败会输出 `CLEANUP ERROR`，`.backup.json` 仍保留供人工恢复。

## 保留的演示数据

测试成功后保留一套可查看的模拟业务数据，其余测试数据已清理：

- 企业主体：`演智测试科技有限公司`（含资料库、订阅规则、平台账号）。
- 项目：`演智测试咨询服务项目`（已中标，含招标文件、标书、章节、体检、审核、投递与结果）。
- 标讯：`演智测试咨询服务项目招标公告` 及上传的招标文件 DOCX。
- 演示数据只用于界面查看，可随时在页面中删除。

## 产物

- `artifacts/report.md`：人类可读测试报告（断言、分模块统计、接口覆盖、UI 走查、备注）。
- `artifacts/report.json`：机器可读报告（含每个断言与接口覆盖明细）。
- `artifacts/ui/*.png`：39 个页面的 1440px 截图。
- `artifacts/ui_report.json`：UI 走查的页面标题、错误与溢出检查结果。
- `artifacts/bid.docx`、`artifacts/checklist.docx`：导出功能生成的样例文档。
- 这些产物默认被 `.gitignore` 忽略，不会提交到仓库。
