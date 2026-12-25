# AItoubiao 2.0 部署与运维说明（Vue 3 + Spring Boot）

> 本文件描述新服务端版本（v2.0.0）。旧版 FastAPI + SQLite 服务继续运行在 8600，未改动；新版本独立部署在 8610，可按需接入 SakuraFrp 映射。

## 1. 访问地址与账号

| 项目 | 地址/值 |
| --- | --- |
| 新版本 Web | http://<服务器IP>:8610 （本机 http://127.0.0.1:8610） |
| 新版本健康检查 | http://127.0.0.1:8610/api/health → `{"ok":true,"version":"2.0.0","desktop":false}` |
| 旧版本（保留运行） | http://127.0.0.1:8600 |
| 管理员账号 | `admin` / 部署时设置的初始管理员密码（见 `data/初始管理员密码.txt`；首次登录后请修改） |

首次登录后建议在「我的账号」中修改密码。

登录页已启用图形验证码：调用 `GET /api/auth/captcha` 获取 5 分钟有效的一次性验证码（返回 `captcha_id`、`image`、`expires_in`），`POST /api/auth/login` 需额外传 `captcha_id` 和 `captcha_code`。

## 2. 技术栈与架构

- 前端：Vue 3.5 + TypeScript + Vite + Pinia + Vue Router + Element Plus（按 `tiangong-admin-ui` 设计规范与设计令牌主题化）+ ECharts + Axios，构建产物由 Nginx 托管。
- 后端：Java 21 + Spring Boot 3.5 + Spring MVC + Spring Security 6 + JdbcTemplate + Flyway + Quartz，任务通过 `jobs` 表持久化并异步执行。
- 中间件：PostgreSQL 16（业务库）、Redis 7（缓存/限速等）、MinIO（兼容 S3，文件/快照/导出存储）。
- 容器编排：`deploy/docker-compose.yml`，五个容器：`aitoubiao-v2-db`、`aitoubiao-v2-redis`、`aitoubiao-v2-minio`、`aitoubiao-v2-backend`、`aitoubiao-v2-web`；仅 `web` 映射宿主机 `8610`。

请求链路：浏览器 → Nginx(8610) → `/api` 反向代理到 backend:8080 → PostgreSQL / Redis / MinIO。

## 3. 目录结构

```
/home/jakubik/Documents/AItoubiao
├── backend/                     # Spring Boot 3 后端源码
│   ├── src/main/java/com/aitoubiao/...
│   ├── src/main/resources/db/migration/V1__schema.sql
│   ├── Dockerfile               # 使用宿主机构建好的 target/ai-bidding-server.jar
│   └── pom.xml
├── frontend/                    # Vue 3 前端源码，构建产物在 frontend/dist
├── deploy/
│   ├── docker-compose.yml
│   ├── .env                     # 密钥/密码配置（勿外传）
│   ├── nginx/default.conf
│   ├── data-v2/                 # 新版运行数据：text、snapshots、exports、encryption.key 等
│   ├── pgdata/                  # PostgreSQL 数据
│   ├── redisdata/
│   ├── miniodata/
│   └── screenshot-*.png         # 验收截图
├── data/                        # 旧版数据（只读挂载给新容器用于迁移）
└── docs/redesign-vue-springboot.md  # 改造设计方案
```

## 4. 构建与启动

依赖：JDK 21、Maven 3.8+、Node 24 + pnpm、Docker（用户需在 docker 组）。

```bash
# 1) 构建后端（必须在 backend 目录执行）
cd /home/jakubik/Documents/AItoubiao/backend
mvn -q -DskipTests package
# 产物 target/ai-bidding-server.jar

# 2) 构建前端
cd /home/jakubik/Documents/AItoubiao/frontend
pnpm install
./node_modules/.bin/vue-tsc --noEmit
pnpm run build   # 生成 dist/

# 3) 配置并启动新栈
cd /home/jakubik/Documents/AItoubiao/deploy
cp -n .env.example .env   # 首次部署：填写数据库/MinIO 密码与 APP_ENCRYPTION_KEY
docker compose -f docker-compose.yml up -d --build
docker compose -f docker-compose.yml ps
curl -s http://127.0.0.1:8610/api/health
```

说明：`deploy/nginx/default.conf` 把前端 `dist` 挂载进 Nginx；只改前端时重新 `pnpm run build` 即生效，无需重建镜像。只改后端时需重新 `mvn package` 并 `docker compose up -d --build backend`。

## 5. 配置（deploy/.env）

| 变量 | 说明 |
| --- | --- |
| `DB_NAME` / `DB_USER` / `DB_PASSWORD` | PostgreSQL 库名、用户、密码 |
| `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD` | MinIO 账号密码（同时作为后端 S3 凭据） |
| `APP_ENCRYPTION_KEY` | 32 字节 hex 的应用密钥（用于设置中敏感值加密），迁移/恢复时需保持一致 |
| `BID_ADMIN_PASSWORD` | 仅当库里没有任何用户时用于创建管理员；本次留空（数据库已有迁移过来的 admin） |

`APP_MIGRATE_*` 环境变量在 compose 中默认开启：首次启动读取 `/legacy-data/bidding.db` 迁移旧 SQLite 数据；迁移成功后在 `meta` 表写入 `legacy_migrated=1`，后续启动自动跳过（幂等）。

## 6. 数据迁移

- 已从旧库 `/home/jakubik/Documents/AItoubiao/data/bidding.db` 迁移：`users=1`、`sources=3`、`notices=3717→整理后 3774（含启动补采 57 条）`、`audit_logs=2`、`crawl_runs/meta/sessions` 等沿用；其余业务表迁移时为 0。
- 24 张表名与字段保持与原系统一致（主键改为 BIGSERIAL，0/1 标志位仍为 SMALLINT，时间/JSON 仍存文本），以 100% 兼容旧 API 返回与前端行为。
- `files.stored_path` 旧文件与 `text`、`snapshots` 目录在迁移时复制到新存储（MinIO / `deploy/data-v2`）。
- 管理员密码：旧库中的哈希与 `data/初始管理员密码.txt` 不一致，已在**新库**按初始管理员密码重新生成 PBKDF2 哈希；旧 8600 服务保持原样。
- 如需重新演练迁移：停止 backend → 清空 `pgdata` 与 `deploy/data-v2` 并删除 `meta` 中 `legacy_migrated` → 重新启动。生产操作前务必备份。

## 7. 定时任务与采集

- Quartz 调度：采集 `crawl`（按 `crawl_hours` 每小时第 5 分）、每日早报 `digest`、期限提醒 `reminders`、03:30 清理 `cleanup`。
- 启动后 45 秒如开启采集且存在启用的来源，且上次采集早于 60 分钟，会自动补采一次（与原版一致）。
- 采集遵循 robots、支持分页/详情抓取策略；可在「采集来源」「系统设置 → 采集与提醒」配置。
- 失败/耗时任务可通过 `GET /api/jobs/{id}` 或界面进度弹窗查看。

## 8. 备份与恢复

```bash
cd /home/jakubik/Documents/AItoubiao/deploy
# 备份 PostgreSQL
docker exec aitoubiao-v2-db pg_dump -U aitoubiao aitoubiao > backup-$(date +%F).sql
# 备份文件与运行数据（含 MinIO 数据、文本/快照/导出）
tar czf backup-data-$(date +%F).tar.gz data-v2 pgdata miniodata redisdata .env
```

恢复：停止 backend/web → 还原 `pgdata`/`miniodata`/`data-v2` 或导入 SQL → 启动全部容器。

## 9. 接口与权限兼容性

- 旧版 97 条路由 = 95 个 `/api` 业务接口 + `/api/health` + `GET /`；新栈由后端实现 95 个业务接口 + `/api/health`，`GET /` 由 Nginx 返回 SPA。
- 保留原角色（admin/manager/sales/writer/reviewer/finance）与权限矩阵、原路径/方法/主要字段/0-1 标志位/错误提示语义；允许新增字段/端点。`/api/health` 版本号升级为 `2.0.0`。
- 旧 hash 链接可访问，并重定向到新路由：`/settings?tab=ai|crawl|notify|users|audit` → `/settings/llm|crawl|notify|users|audit`；`/projects/:id?tab=doc|tender|check|submit|overview` → 对应的独立页面。
- 旧系统的详情/编辑弹窗按天工规范改为独立页面或内联面板；一级导航为：工作台、标讯中心、投标项目、企业资料、数据看板、采集来源、系统设置（仅管理员可见）。
- 新增 `GET /api/auth/captcha`（公开）用于图形验证码登录；登录接口新增必填字段 `captcha_id`、`captcha_code`，验证码一次性使用、5 分钟过期。

## 10. 验收记录（2026-12-24）

- 路由核对：Python 97 条 vs Java 96 条（差 `GET /`，由 Nginx 等价承担），95 个业务 API 全部存在。
- 全流程实测通过：登录 → 主体/资料/订阅 → 导入并匹配标讯 → 立项 → 上传并解析招标文件（3 项资格、2 项评分）→ 生成清单 15 项 → 生成标书 8 章节 → 改报价触发体检 8 项问题 → 修正报价 → 导出 Word（8,355 字节）/清单（5,548 字节）→ 审核提交/强制通过 → 投递 → 结果中标 → 历史业绩入库。
- 扩展接口实测通过：通知已读、资料 CRUD 与文件导入、文件元数据/下载/内联、平台账号、订阅预览、匹配状态、项目更新/状态、章节增删改/移动/生成/版本/恢复、设置读写与脱敏、日志、用户创建、角色越权 403、AI 假模型链路（llm_test、公告解读、匹配资格复核、AI 体检、改写任务、AI 起草任务）全部通过。
- 前端 Playwright 走查 18 个路由全部 200，浏览器控制台无错误；已修复旧 settings tab 重定向与冗余二级面板。截图见 `deploy/screenshot-*.png`。
- 图形验证码实测通过：验证码图片可显示与点击刷新、错误验证码提示「验证码错误或已过期」并自动刷新、验证码一次性消费、正确验证码登录成功并跳转工作台。
- 验收过程中产生的测试数据已清理，新库恢复为迁移后状态：companies=0、projects=0、files=0、notices=3774、sources=3、users=1、audit_logs=2。

## 11. 额外信任的 HTTPS 证书（SakuraFrp 自签证书）

- 后端容器启动时会读取 `deploy/certs/*.pem|*.crt|*.cer`，导入到临时 JDK truststore 后再启动 Java；不会关闭 TLS 校验，默认系统 CA 仍然生效。
- 当前已信任 `frp-tip.com`（SakuraFrp 自动 HTTPS 自签证书，有效期至 2027-09-14），用于 AI 模型接口 `https://frp-tip.com:65325/v1`。
- 如果隧道证书变化或新增了其他自签 HTTPS 服务，执行：

```bash
cd /home/jakubik/Documents/AItoubiao/deploy
./fetch-extra-cert.sh frp-tip.com 65325
```

  脚本会重新下载证书到 `certs/frp-tip.com.pem` 并重启 backend；也可以在 `certs/` 中手工放入 PEM 证书后 `docker compose restart backend`。
- 该机制对后端所有出站 HTTPS 生效（LLM、机器人 Webhook 等）。

## 12. 已知差异与后续建议

- 按要求不保留桌面单机版（Electron/打包脚本不在新栈范围）。
- 旧权限矩阵原样保留，部分旧接口仅校验登录即可写，本次未收紧；如需最小权限可在后续迭代调整。
- 原系统 `GET /api/docs`（Swagger）未在 v2 提供；接口契约以旧路由与验收脚本为准。
- 上传文件目前写入 MinIO，`files.stored_path` 存对象 key；旧库中 0 条文件记录，迁移不涉及旧文件搬运。
- 前端构建包较大（Stats 图表及主包约 1MB gzip 前），可按需做代码分割优化，不影响功能。
