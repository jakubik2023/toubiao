# AItoubiao 技术栈改造设计方案

| 项目 | 内容 |
|---|---|
| 基线版本 | AItoubiao v1.1.1（/home/jakubik/Documents/AItoubiao） |
| 改造目标 | 前端 Vue 3，后端 Spring Boot，数据库/中间件重新选型，功能 100% 还原 |
| 设计状态 | 讨论稿 v0.1（2026-12-24），尚未开始编码 |
| 设计依据 | 现有源码、static/js、README、测试、当前运行库、tiangong-admin-ui v2.0（2026-10-27） |

> 本文是设计与迁移方案，不是实施记录。文中所有“新系统”内容均为拟建方案，需确认后再落地。

## 0. 摘要

### 0.1 选型结论

| 层 | 选择 | 理由 |
|---|---|---|
| 前端 | Vue 3.5 + TypeScript + Vite + Pinia + Vue Router + Element Plus（按 tiangong-admin-ui 主题化）+ ECharts + Axios | Vue 生态成熟，Element Plus 覆盖后台所需组件，并可用 CSS 变量整体映射天工规范 |
| 后端 | Java 21 LTS + Spring Boot 3.5 + Spring MVC + Spring Security 6 + MyBatis-Plus + Flyway + Quartz | 主流企业级组合；保留 SQL 可控性，便于把原 SQLite SQL 与业务规则逐条移植 |
| 主数据库 | PostgreSQL 16 | JSONB、FOR UPDATE SKIP LOCKED、部分索引、trigram 索引、事务能力适合本项目，也适合多角色并发 |
| 缓存/协调 | Redis 7.4 | 只承担登录限速、短期缓存、分布式锁；核心数据与任务状态始终在 PostgreSQL，Redis 宕机不丢数据 |
| 文件存储 | MinIO（S3 协议） | 招标文件、公告快照、导出文件、回执统一对象存储；服务端仍是唯一鉴权入口，不暴露公开桶 |
| 任务与调度 | PostgreSQL jobs 表 + Quartz（服务端 JDBC 模式） | 保留原异步任务与可查询进度；Quartz 负责可动态重排的定时任务，不额外引入消息中间件 |
| 反向代理/SPA | Nginx 1.27 | 托管 Vue 构建产物，反向代理 /api，设置上传大小与长请求超时 |
| 文档处理 | Apache POI 5.x、PDFBox 3.x、Jsoup、jieba-analysis | 分别对应原 python-docx、pypdf、BeautifulSoup、jieba 的能力 |
| AI | 直连 OpenAI 兼容接口与 Anthropic Messages API（Spring RestClient） | 原系统 prompt、JSON 修复重试、usage 记录需要逐字等价；直接调用比引入额外 AI 框架更可控 |
| 桌面版 | jpackage + jlink + 内嵌 PostgreSQL + 系统浏览器 | 原桌面版本质是“本机启动服务 + 浏览器访问”，不需要 Electron；同一份 Vue/Spring 代码可复用 |
| 测试 | JUnit 5、Testcontainers、WireMock、Playwright、Vitest | API 差分、AI mock、浏览器端到端、视觉验收各有工具 |
| 部署 | Docker Compose（web、app、postgres、redis、minio）；桌面版为安装包 | 宿主机已有其他容器；新栈使用独立网络与 volume，只暴露业务端口 |

版本在开工时锁定到具体小版本并固定镜像 digest；不追随非必要的预览版。

### 0.2 “100% 还原”的验收定义

这里的 100% 指行为等价，不是逐行翻译，也不是照搬旧 UI 的弹窗形态：

1. 旧系统 9 个页面、登录/账户菜单、通知、5 步引导、看板、采集与后台任务等全部用户可见功能保留。
2. 97 个路由登记中，95 个业务 API 保持路径、方法、主要请求字段、响应语义与副作用；另含 /api/health 与 GET /。
3. 24 张表的业务数据全部可迁移，主键与关联关系不丢，原有登录态/密码/文件不丢。
4. 6 个角色、角色可见性与按钮权限保持原样（除经确认的收紧项）。
5. 原 13 个测试场景全部转成回归测试；另外用 Python 原服务作为差分 oracle，对新服务逐接口比对。
6. 新 UI 的视觉/交互由 tiangong-admin-ui 约束；旧 hash 深链提供重定向。

不包含的“还原”：继续使用 FastAPI/SQLite、保留旧抽屉/弹窗式详情、保留旧的导航分组、保留旧的内部函数结构。

### 0.3 范围边界（不做的事）

- 不新增多租户、计费、完整审批流引擎、电子招投标平台自动投标、OCR、邮件系统、移动端 App。
- 不重写匹配算法、合规检查项、AI 提示词、Word 导出模板；只做 Java 等价移植。
- 不把演示数据自动灌入生产库；桌面版首次启动的询问逻辑保留。
- 不改变数据可见范围：原系统所有登录用户共享同一份主体/项目数据，新系统默认保持一致。

### 0.4 需要先确认的 5 件事

| # | 决策 | 建议 | 不选的影响 |
|---|---|---|---|
| 1 | 是否保留桌面单机版（Mac/Windows） | 保留，作为服务端稳定后的独立里程碑 | 会少桌面自动登录、数据目录展示、网页退出程序、首次演示数据询问 |
| 2 | 是否迁移现有数据 | 迁移（当前库仅 3717 条公告、3 个来源、1 个用户、2 条审计） | 新栈从空库开始，旧数据需手工导出 |
| 3 | 是否收紧“登录即可写项目”的旧权限 | 先原样保留，达标后再单独提安全收紧方案 | 若现在收紧，会改变角色操作习惯与部分接口契约 |
| 4 | 是否接受新信息架构（7 个一级模块、设置改二级导航、旧弹窗改独立页） | 接受；旧 hash 链接全部重定向 | 不接受则 UI 改动小，但无法完全满足天工“详情/编辑走独立页面”的非协商规则 |
| 5 | API 是否要求严格向后兼容 | 路径/方法/主要字段/副作用兼容；允许新增字段、端点与状态码细化 | 若允许不兼容重构，可减少适配层，但外部脚本/旧调用方会断 |

另有两点建议一并确认：桌面版保留首次启动询问是否载入演示数据；切换时保持现有 SakuraFrp 隧道映射的本地 8600 端口不变。

## 1. 现状基线

### 1.1 原系统技术事实

| 维度 | 事实 |
|---|---|
| 后端 | Python + FastAPI + Uvicorn，SQLite（WAL），APScheduler，jieba，httpx/BeautifulSoup/lxml，python-docx，pypdf |
| 前端 | 无构建工具的单页应用：原生 JavaScript + h() 辅助函数 + hash 路由，static/js 共 2249 行 |
| 代码规模 | app/ 下 Python 共 7601 行（约 326 KB），static/js 共 2249 行 |
| API | 97 个路由登记：95 个 /api 业务接口 + /api/health + GET / |
| 页面 | 9 个业务页面（dashboard、notices、projects、library、companies、accounts、stats、sources、settings）+ 登录 + 外壳 |
| 数据表 | 24 张：meta、users、sessions、settings、companies、library_items、files、sources、crawl_runs、notices、subscriptions、matches、projects、project_events、tender_docs、bid_docs、bid_sections、section_versions、checks、platform_accounts、notifications、jobs、ai_usage、audit_logs |
| 角色 | 6 个：admin（管理员）、manager（负责人）、sales（商务）、writer（标书编写）、reviewer（审核）、finance（财务） |
| 异步任务 | 8 种 job kind：attachments、check、crawl、crawl_all、generate_all、rewrite、tender_ai、write_section |
| AI 能力 | 8 个预设（DeepSeek、通义千问、豆包、智谱、Kimi、Ollama、OpenAI、Anthropic）；OpenAI 兼容与 Anthropic 两种协议；JSON 解析失败时追加 feature + ':fix' 修复重试一次 |
| 合规体检 | 10 类检查：待补充/空章节、AI 未审核、项目编号不一致/旧项目残留、其他主体、报价（超预算/大小写/投标函不一致）、资质有效期、格式文件缺失、★条款与评分点、同项目多主体雷同/串标、签字盖章提示 |
| 测试 | 4 个测试文件、13 个 test_ 函数 |
| 当前部署 | Docker 容器 ai-bidding-system（镜像 ai-bidding-system:1.0），0.0.0.0:8600->8600；已有 SakuraFrp 隧道映射本地 8600 |
| 当前库数据 | notices 3717、sources 3、users 1、audit_logs 2；其余业务表为空；bidding.db 约 2.4 MB，整个 data 目录约 6.4 MB |

### 1.2 主要业务闭环

1. 采集/导入 → 标讯 → 匹配 → 通知 → 立项：ccgp_list / ccgp_search / ggzy / custom_list 抓取；公告正文解析、附件、重复检测、SimHash；按订阅做规则/BM25 匹配，可选 AI 复核；新匹配推送，用户收藏/忽略/指派/导入/立项。
2. 立项 → 招标文件 → 准备清单 → 标书 → 合规 → 审核 → 投递 → 结果 → 统计：上传 PDF/DOCX/TXT 或下载公告附件；规则/AI 解析评分、废标、格式、签章、保证金等；准备清单导出 Word；标书章节树、AI 起草/改写、版本、报价、成稿导出；10 类合规体检；提交审核/通过/退回；投递登记与开标结果复盘；结果公告关联；统计看板。
3. 定时任务 → 采集/早报/提醒/清理：按 crawl_hours 每小时第 5 分钟采集；启动 45 秒后补采（距上次超过 60 分钟）；每日早报、节点/证书/CA/保证金提醒；每日 03:30 清理过期公告与已读通知。
4. 身份与后台：首次创建 admin；PBKDF2 密码；7 天会话；Cookie bid_session 或 Bearer；6 角色；系统设置（AI、采集、推送、用户、审计）；AI 调用计量。

### 1.3 已知历史包袱（要保留或明确处理）

- SQLite 中时间多为 YYYY-MM-DD HH:MM:SS 字符串，部分字段可能为空字符串；新库使用强类型时需要逐字段定义迁移规则，不能直接 CAST。
- JSON 字段以 TEXT 存储；settings.value 是 JSON 编码字符串；simhash 是 TEXT，不能想当然改成 BIGINT。
- files.stored_path 是宿主机绝对路径；迁到 MinIO 必须改写成对象 key，并保留 SHA-256 校验。
- 大量写接口只要求“已登录”，并不检查具体角色；这是当前行为，不是设计遗漏。
- 会话 token 明文入库；密码是 PBKDF2-SHA256（200000 次，格式 pbkdf2_sha256$200000$salt$dk）；原系统没有 CSRF 防护，但有基础安全响应头。
- 作业在 daemon 线程执行；重启后 running 状态不会自动恢复。
- 采集依赖外部站点 HTML 结构与网络；解析失败/网站改版是原有风险，不是本次改造引入的。
- 运行库当前是公网隧道可达的 8600；新栈切换时安全加固要同步评估。

## 2. 技术选型与理由

### 2.1 选型原则

- 行为优先：先逐接口证明等价，再谈代码美观；不借改造重写业务规则。
- 少组件：能用一个 PostgreSQL 解决的不加第二个存储；Redis 只做可降级的协调。
- 单一事实源：任务进度/状态在 jobs；数据在 PostgreSQL；文件字节在 MinIO 或本机目录；内存不做唯一存储。
- 可回滚：旧容器、旧镜像、旧 data 目录在切换后保留至少 30 天；迁移工具幂等、可 rerun。
- 同源双形态：服务端与桌面端共用同一份领域代码与 Vue 构建产物，仅替换适配层。

### 2.2 前端

| 技术 | 版本/方式 | 用途 |
|---|---|---|
| Vue | 3.5+，script setup，Composition API | 页面与交互 |
| TypeScript | 5.x | 类型与会话/接口模型 |
| Vite | 构建时锁定稳定版 | 开发与生产构建 |
| Vue Router | 4.x，history 模式 | 可收藏、可刷新、可分享的独立详情/编辑路由 |
| Pinia | 2.x | 会话、权限、字典、通知、任务 |
| Element Plus | 2.x | 表单、表格、分页、上传、步骤条、消息等；全部通过 CSS 变量映射到天工 token |
| ECharts | 5.x | 看板月度漏斗、地区分布；原 SVG 图用同数据重绘 |
| Axios | 1.x | 统一 API 客户端、错误处理、取消请求 |
| dayjs | 1.x | 日期展示与 Asia/Shanghai |
| Playwright + Vitest | 测试 | 端到端与组件测试 |

不引入 SSR/Nuxt：这是内网后台与桌面本机应用，SEO 无价值，服务端渲染会增加部署复杂度。

### 2.3 后端

| 技术 | 用途与理由 |
|---|---|
| Java 21 LTS | 当前主流 LTS，满足长期维护；jpackage/jlink 也由 JDK 提供 |
| Spring Boot 3.5 + Spring MVC | 企业级后台标准栈；阻塞式模型与原业务（文档解析、AI 长请求、爬虫）更匹配 |
| Spring Security 6 | 会话过滤、角色校验、密码编码器；不引入 JWT，继续使用可撤销的数据库会话 |
| MyBatis-Plus 3.5 | 保留 SQL 可控性，便于把旧查询/动态条件逐条移植；不采用 JPA 的自动 DDL 隐式行为 |
| Flyway | 版本化 DDL 与迁移脚本；新库从 V1 开始，生产变更可审计 |
| Quartz 2.3 | 支持运行时重排 cron（crawl_hours/digest_time/reminder_time）、JDBC 集群；桌面端用 RAM store |
| springdoc-openapi | 生成 OpenAPI，供前端生成类型与差分测试使用；保留 /api/docs 兼容入口或重定向 |
| Jackson | API 字段保持 snake_case；用 DTO/序列化层保持旧类型（0/1、数字、日期字符串） |
| Apache POI 5.x | DOCX 生成与解析；对应 python-docx |
| PDFBox 3.x | PDF 文本抽取；对应 pypdf |
| Jsoup | HTML 抓取与 CSS 选择器；对应 BeautifulSoup/lxml |
| jieba-analysis | 中文分词；对应 Python jieba |
| Spring RestClient + Jackson | OpenAI/Anthropic HTTP；记录 prompt/completion tokens |
| Spring Validation | 请求校验；错误统一转换为旧前端可读的 detail |
| Micrometer + Spring Boot Actuator | 健康检查与指标；仅内网/本机暴露 |

为什么不用消息队列：本系统是单部署、多角色、低频后台任务；任务必须在页面可查询进度、可重试、可恢复，数据库队列比 MQ 更直接。当前吞吐远低于需要 Kafka/RabbitMQ 的规模，增加 MQ 只会带来双写、死信与运维负担。接口上保留 JobQueue 抽象，未来需要时可以替换实现。

为什么不用 JWT：旧系统已有 sessions 表，需要即时撤销、7 天会话、Cookie 登录、/api/auth/desktop 与退出登录。继续使用随机不透明 token + 数据库会话，兼容性最好；只会把库内的 token 改为哈希存储。

为什么继续用 MyBatis 而不是 JPA：公告筛选、匹配分页、统计聚合包含大量动态 SQL；MyBatis-Plus 更贴近原 SQLite 查询语义，便于做逐条等价验证，也避免 Hibernate 自动生成的 SQL 带来性能与行为漂移。

### 2.4 数据库与中间件

| 组件 | 用途 | 不用什么 / 边界 |
|---|---|---|
| PostgreSQL 16 | 24 张业务表；JSONB；事务；任务队列；pg_trgm 关键词检索；部分索引 | 不引入 Elasticsearch：当前 3717 条公告，pg_trgm + 合理索引足够；数据量到百万级再评估 |
| Redis 7.4 | 登录失败计数（8 次/10 分钟）、采集/任务锁、设置短缓存；Redis 不可用时可降级到本机锁与数据库 | 不作为任务唯一存储；不缓存用户会话之外的关键数据 |
| MinIO | uploads/、snapshots/、exports/、receipts/；服务端流式下载 | 不公开 bucket；不把预签名 URL 暴露给前端，继续走后端鉴权以保持原接口语义 |
| Nginx | SPA 静态文件、/api 反代、gzip、上传限制、长超时 | 不做业务鉴权；不在 Nginx 暴露 MinIO 控制台 |
| Quartz | 定时采集/早报/提醒/清理；设置改变后重排；next_runs | 与 jobs 的分工见 §5.9；不把两者混成一套 |

### 2.5 配置与密钥

- 继续支持原环境变量：BID_DATA_DIR、BID_TZ、BID_DESKTOP、BID_HOST、BID_PORT、BID_SCHEDULER、BID_MAX_UPLOAD_MB、BID_ADMIN_PASSWORD。
- 新增：SPRING_DATASOURCE_*、REDIS_*、MINIO_ENDPOINT/ACCESS_KEY/SECRET_KEY/BUCKET、APP_ENCRYPTION_KEY（32 字节 Base64，用于加密 AI key/Webhook secret）。
- BID_SCHEDULER=0 仍可关闭内置调度（用于只让一个实例跑定时任务）；服务端 Quartz 集群模式下也可由配置控制。
- 新 .env.example 只列变量名和占位符；真实 .env 不进版本库。
- APP_ENCRYPTION_KEY 丢失将无法解密敏感设置，必须与数据库备份分开安全保存；桌面版使用 data/secret.key（0600 权限）。

## 3. 总体架构

### 3.1 服务端部署拓扑

```mermaid
flowchart LR
  U[浏览器] -->|HTTP 8600| N[Nginx]
  N -->|静态资源| V[Vue 3 SPA]
  N -->|/api| A[Spring Boot 应用]
  A --> P[(PostgreSQL 16)]
  A --> R[(Redis 7.4)]
  A --> M[(MinIO)]
  A --> Q[Quartz + 任务 Worker]
  A --> X[OpenAI 兼容 / Anthropic API]
  A --> C[招标网站 / 自定义来源]
  A --> W[企业微信 / 钉钉 / 飞书 Webhook]
```

服务端 Docker Compose 服务：web（Nginx）、app（Spring Boot）、postgres、redis、minio。仅 web:80 映射宿主机 8600；PostgreSQL/Redis/MinIO 不发布到宿主机，只在私有网络内互通。

资源与约束：

- 不占用宿主机已有 PostgreSQL/Redis/MinIO 的端口；使用独立网络和命名 volume。
- app 至少 2 GB 内存；PostgreSQL 2 GB；MinIO 视文件量；全部配置 healthcheck 与 restart: unless-stopped。
- Nginx 关键参数：client_max_body_size 110m（服务端仍需按 100 MB 精确校验）、proxy_read_timeout 600s（AI/导出/长解析）、API 禁用缓存、SPA try_files $uri /index.html。
- 静态资源文件名带 hash，长缓存；index.html 不缓存。

### 3.2 应用内分层

```text
com.aitoubiao
  common/       统一响应、错误、时间、JSON、分页、审计切面
  config/       Security、MyBatis、Storage、AI、Quartz、Desktop profile
  auth/         登录、会话、用户、密码、桌面令牌
  company/      主体、资料库、订阅、平台账号与 CA
  notice/       公告、匹配、导入、AI 解读、甲方历史
  source/       来源配置、抓取适配器、运行记录、附件下载
  project/      项目、动态、审核、投递、结果、统计
  tender/       招标文件、解析、分析、准备清单
  biddoc/       标书、章节、版本、报价、AI 起草/改写
  compliance/   10 类合规检查 + AI 逐条核对
  notification/ 通知、群机器人、早报、提醒
  settings/     AI、采集、推送、用户、审计
  job/          任务队列、Worker、进度、恢复
  ai/           Provider 适配、JSON 修复、usage
  storage/      文件流、对象存储、本地存储
```

调用方向：Controller → Application Service → Mapper/Repository；领域规则集中在 service，Controller 只做参数绑定、权限和 DTO 转换。DTO 不直接暴露数据库行，避免 JSON 字段/时间/0-1 类型随库变化而泄漏到 API。

### 3.3 双运行形态

| 能力 | 服务端 | 桌面版 |
|---|---|---|
| Web 入口 | Nginx + Vue 构建产物 | Spring Boot 内置静态资源 + 系统浏览器 |
| 数据库 | Docker PostgreSQL 16 | 内嵌 PostgreSQL 16（由启动器拉起/关闭） |
| 缓存/锁 | Redis | 本机 Caffeine/ReentrantLock |
| 文件 | MinIO | 本机 data/files、data/snapshots、data/exports |
| 调度 | Quartz JDBC | Quartz RAM |
| 监听 | 0.0.0.0:8600（容器内 80） | 仅 127.0.0.1:8600 |
| 登录 | 账号密码 | 启动器一次性令牌 /api/auth/desktop 自动登录；保留 admin 密码登录 |
| 首次启动 | 创建 admin，写初始密码文件 | 同左，并询问是否载入演示数据 |
| 退出 | 容器停止 | 用户菜单“退出程序”调用 /api/desktop/quit，启动器优雅停应用与 PostgreSQL |

桌面版不引入 Electron：原桌面版就是本机 HTTP 服务 + 浏览器；jpackage 生成 .app/Windows 安装包，jlink 裁剪 JRE，内嵌 PostgreSQL 二进制。这样避免双前端与额外 Chromium 运行时。桌面版仍作为独立里程碑，见 §10。

### 3.4 关键数据流

1. 请求链路：浏览器 → Nginx → Spring Security 会话过滤 → Controller → Service → PostgreSQL/MinIO → DTO。所有 /api 响应 Cache-Control: no-store。
2. 长任务链路：Controller 创建 jobs 行（queued）→ 进程内 Worker 用 FOR UPDATE SKIP LOCKED 领取 → 更新 progress/total/message → 页面轮询 GET /api/jobs/{id} → 完成写 result_json 或 error。任务状态与进程解耦，刷新页面不丢进度。
3. 定时链路：Quartz 触发 → 创建/执行采集或通知任务 → crawl_runs/jobs/notifications 落库 → 前端下一次轮询看到结果。
4. 文件链路：浏览器上传 → 服务端按 1 MB 缓冲流式写临时对象并计算 SHA-256 → 超 100 MB 删除并返回 400“文件超过 100MB” → 写 files 表 → 业务表存 file_id。下载始终经后端鉴权后流式返回。

## 4. 数据设计

### 4.1 表清单与归属

保留全部 24 张表及业务语义，不合并、不改名（迁移映射用同名表）；新增列只做增量。

| 领域 | 表 | 说明 |
|---|---|---|
| 身份与平台 | users、sessions、settings、meta、audit_logs、notifications、files | 账号、登录态、配置、迁移版本、审计、通知、文件 |
| 企业资料 | companies、library_items、subscriptions、platform_accounts | 主体 22 字段、资料库 6 类、订阅、平台/CA |
| 采集与标讯 | sources、crawl_runs、notices、matches | 来源与运行日志、公告、公告×主体匹配 |
| 投标 | projects、project_events、tender_docs、bid_docs、bid_sections、section_versions、checks | 项目、动态、招标文件、标书、章节、版本、体检 |
| 任务与 AI | jobs、ai_usage | 异步任务、AI 调用计量 |

### 4.2 类型映射规则

| 旧类型/字段 | 新类型 | 迁移与 API 约束 |
|---|---|---|
| INTEGER PRIMARY KEY AUTOINCREMENT | BIGINT GENERATED BY DEFAULT AS IDENTITY | 显式插入旧 id；迁移后 setval 到 MAX(id)；API 仍为数字 |
| 0/1 整数 | boolean | 迁移时 0/1 转换；API 层继续输出 0/1（is_sme、active、enabled、read 等），避免旧前端/脚本不兼容 |
| 时间/日期 TEXT | timestamptz（带时区）或 date | 旧值为 Asia/Shanghai 本地时间；迁移时按 +08:00 解释；API 输出沿用旧格式字符串。逐字段表在 Phase 0 固化，禁止一刀切 |
| 金额/分值 REAL | numeric(18,2) / numeric(12,2) | 迁移按原值；序列化保留旧数字形态；不允许 Java double 参与金额计算 |
| JSON TEXT（attachments_json、winners_json、ai_summary_json、price_json、settings_json、analysis_json、config_json、result_json、receipt_file_ids、data_json、file_ids、reasons_json、missing_json 等） | jsonb | 若旧值为空串按 null/[] 的业务语义迁移；API 输出与旧接口保持同形（对象或数组，不额外包字符串） |
| settings.value（JSON 编码字符串） | jsonb | 保留标量/对象/数组类型；敏感键在应用层加密后的 envelope 存于 jsonb |
| simhash TEXT | varchar(32) 或 text | 保持字符串，不做数值化，避免既有无符号 64 位语义变化 |
| 绝对路径 files.stored_path | MinIO key / 本机相对 key | 增加 files.storage_key；stored_path 仅迁移期保留，不暴露；文件字节重新上传并校验 SHA-256 |
| sessions.token 明文 | token_hash（SHA-256） | 旧 token 迁移时哈希；新登录只存哈希；Cookie/Bearer 仍传原始 token；过期清理保持 |
| 外键 | 先做逻辑外键 | 旧库存在手工级联与“有项目不可删”的规则；逐条确认后再加数据库 FK，避免改变删除/报错行为 |

### 4.3 关键新增列（兼容增量）

- jobs：locked_by、locked_at、heartbeat_at、attempts，用于崩溃恢复与多实例领取；旧 API 不暴露这些列。
- projects、bid_docs、bid_sections：version 乐观锁列（初始 0）。是否启用 409 冲突由确认项决定；先设计为可开关，避免默认改变旧“后写覆盖”的行为。
- files：storage_key；stored_path 标记弃用。
- sessions：token_hash（唯一索引）、last_seen_at（可选）。
- 不新增业务表；Flyway 自带的 schema history 表与 Quartz 的 QRTZ_* 表属于框架表，不在业务 24 张表内。

### 4.4 索引

- 唯一/登录：users.username、sessions.token_hash。
- 标讯：notices(url) 视重复数据情况决定唯一；notices(publish_time desc)、notices(deadline)、notices(source_id)、notices(project_no)、notices(detail_fetched)。
- 检索：pg_trgm 的 GIN 索引覆盖 notices.title、notices.purchaser、notices.project_no、companies.name；索引只加速，不改变 LIKE 语义。
- 匹配：matches(notice_id, company_id)、matches(status)、matches(score)、matches(assigned_to)。
- 项目：projects(company_id, status)、projects(deadline)、projects(notice_id)、project_events(project_id, created_at)。
- 标书：bid_sections(doc_id, order_no)、section_versions(section_id, created_at)、checks(doc_id, created_at)。
- 任务/通知/审计：jobs(status, created_at)、notifications(user_id, read, created_at)、audit_logs(created_at)、ai_usage(created_at)、crawl_runs(source_id, started_at)。
- 不用分区：当前数据量远未达到需要分区的程度；保留 notices 按时间清理逻辑即可。

### 4.5 事务、并发与幂等

- 所有“主记录 + 明细 + 事件”的写操作在单个数据库事务内完成（如立项、保存章节、结果登记）。
- 采集入库按 URL/标题+采购人查重；在事务内插入并关联匹配；重复抓取不产生重复公告。
- 异步任务领取用 FOR UPDATE SKIP LOCKED，更新 progress 独立短事务；任务日志不写业务表。
- 采集全局单飞锁（Redis/数据库 advisory lock），保证同一来源不会并发跑两次；锁释放放在 finally。
- 文件上传先写对象，校验通过后再写 files 行；失败的临时对象定期清理。
- 迁移工具按业务主键 upsert，可重复执行；每张表输出行数与业务哈希，失败时停在可诊断的位置。
- 乐观锁默认不改变行为；若确认开启，冲突返回 409 + 明确提示，前端保留用户内容。

### 4.6 敏感数据

- 密码：旧 PBKDF2 继续可验证；新密码使用 BCrypt（或 Argon2id，若团队接受额外依赖）；登录成功时把旧哈希升级为新格式。密码强度保持“至少 8 位、同时含字母和数字”，错误文案保持旧中文提示。
- 登录失败限速：同一 IP+用户名 10 分钟内失败 8 次返回 429“失败次数过多，请 10 分钟后再试”；成功登录清零。服务端用 Redis key + TTL；桌面/无 Redis 时本机 map。
- AI key、Webhook、钉钉/飞书 secret：应用层 AES-256-GCM 加密后入库；GET /api/settings 仍只返回脱敏串（前 4 + … + 后 4，长度不大于 10 时“已设置”）；提交含 … 或“已设置”时跳过，保持旧语义。
- 文件下载全部鉴权；不生成公开链接；上传文件名清洗、路径穿越防护；对象存储桶私有。
- 日志脱敏：Authorization、Cookie、API key、Webhook URL/secret 不落日志；审计只记操作与对象，不记密码/密钥明文。
- HTTP 安全头保留原值：X-Content-Type-Options: nosniff、X-Frame-Options: SAMEORIGIN、Referrer-Policy: same-origin；HTTPS 场景加 HSTS/CSP。

## 5. 后端功能映射

### 5.1 API 总览

| 模块 | 端点数 | 覆盖 |
|---|---|---|
| auth | 8 | 登录、桌面自动登录、登出、当前用户、修改密码、用户列表/新增/修改 |
| core | 25 | 主体 5、文件 3、资料库 7、订阅 6、平台账号 4 |
| notices | 16 | 标讯 6、匹配 2、来源 6、采集 2 |
| projects | 34 | 项目、动态、审核、投递、结果；招标文件与清单；标书、章节、版本、报价；合规；导出 |
| system | 12 | 设置、测试、桌面退出、早报、统计、通知、任务、审计 |
| main | 2 | /api/health、GET / |
| **合计** | **97** | 95 个业务 API + health + SPA 根路由；没有遗漏端点 |

### 5.2 权限矩阵（基线，按原代码保持）

规则：auth = 任意已登录用户；public = 无需登录；admin 永远通过任意角色要求。

| 资源/操作 | 权限 |
|---|---|
| POST /api/auth/login、GET /api/auth/desktop、POST /api/auth/logout | public（desktop 仅桌面 profile + 本机 + 一次性令牌） |
| GET /api/auth/me、POST /api/auth/password、GET /api/users | auth |
| POST /api/users、PUT /api/users/{uid} | admin |
| 主体列表/详情 | auth |
| 主体新增 | manager、sales；修改 manager、sales、writer；删除 admin |
| 文件上传/下载/元信息 | auth |
| 资料库读、有效期查询 | auth；新增/修改/删除/导入 manager、sales、writer |
| 订阅读、预览 | auth；新增/修改/删除/重匹配 manager、sales |
| 平台账号读 | auth；新增/修改/删除 manager、sales |
| 标讯列表/详情/导入/摘要/重匹配/匹配状态/AI 复核/抓正文 | auth |
| 来源列表/运行记录 | auth；来源新增/修改/删除/测试 admin；来源单跑/采集全部 admin、manager、sales |
| 项目列表/详情/更新/状态/审核/投递/结果/下载附件 | auth |
| 项目新增 | manager、sales、writer；删除 admin、manager |
| 招标文件全部操作、准备清单读/导出 | auth |
| 标书创建 | manager、sales、writer；重建目录 manager、writer |
| 标书更新 | auth；价格更新 manager、sales、writer、finance |
| 章节增删改/移动/生成/改写/版本/恢复、整本生成、体检/历史/导出 | auth |
| 设置读写、AI 测试、推送测试 | admin |
| 桌面退出 | admin |
| 立即生成早报 | admin、manager |
| 看板统计、通知、任务查询 | auth |
| 操作日志 | admin、manager |

这套矩阵是保持原样的基线。它有几处不符合直觉（例如日志只有 admin/manager，但设置只有 admin；章节任何登录用户可改），本方案不在改造中顺手收紧。需要收紧时单独列变更清单并重新验收。前端按钮显隐与路由守卫要与矩阵一致，并以后端为准。

补充：旧前端只有“系统设置”菜单对非 admin 隐藏，且页面内有“只有管理员可以修改系统设置”的兜底；数据看板、采集来源菜所有角色可见。新前端保持这一可见性。

### 5.3 认证与会话

- 迁移后继续使用 Cookie bid_session 与 Authorization: Bearer token；登录响应保留 {user, token}，Cookie 仍为 HttpOnly、SameSite=Lax、7 天。
- 会话校验：按原始 token 的 SHA-256 查 sessions，联表 users，校验 expires_at > now 且 active；失败返回 401“请先登录”/“登录已过期，请重新登录”（文案保持）。
- /api/auth/desktop：仅 BID_DESKTOP=1；只接受本机 IP；比对一次性 desktop.token；取第一个 active admin；创建会话并 302 到新的 /dashboard（旧为 /#/dashboard，属有意变更）；否则 302 到 /。
- /api/desktop/quit：仅 admin，桌面 profile 下触发优雅停机；服务端 profile 下不暴露或返回 404。
- 首次启动：无用户时创建 admin，密码取 BID_ADMIN_PASSWORD，否则随机 token_urlsafe(9) + 'a1'，写 data/初始管理员密码.txt。保留日志提示。生产部署应显式设置密码或立即修改。
- 会话清理：创建会话时删除过期行；新库 sessions.token_hash 唯一索引。
- 安全增强建议（非基线）：敏感 Cookie 在 HTTPS 下加 Secure；登录限速用 Redis；密码升级；这些不改变 API 契约。

### 5.4 文件、导出与下载

- 上传：流式读取、1 MB 缓冲、边写边算 SHA-256；超过 BID_MAX_UPLOAD_MB（默认 100）删除并返回 400“文件超过 100MB”。新栈的前端/网关也要限制，但服务端是最终判定。
- files 行保留 filename、mime、size、sha256、kind、uploaded_by、created_at；stored_path 迁移为对象 key。
- 下载：GET /api/files/{fid} 流式；inline=1 时 Content-Disposition: inline，否则 attachment；404 语义保持。
- 导出：标书 Word、准备清单 Word 同步生成到临时/对象存储并流式下载，不写 files 表（与原行为一致）；文件名与格式保持。
- 导出文档必须保留：正文宋体/标题黑体、页眉页脚、页码字段、表格、图片、Markdown-lite 分段与标题级别、页边距/样式；用 POI 复刻，不重新设计模板。
- 招标文件下载附件：按公告附件下载并登记 files；批量任务 attachments 保留进度与结果。

### 5.5 采集与来源

四种来源适配器：ccgp_list、ccgp_search、ggzy、custom_list，配置字段与默认值完全沿用原设置页：

| 类型 | 主要配置 | 行为 |
|---|---|---|
| ccgp_list | channels、max_pages、lookback_days、interval、max_details | 按频道列表抓取；按发布时间回看；限制详情抓取数 |
| ccgp_search | days、pages、max_keywords、interval、bid_type | 关键词检索；按天窗口 |
| ggzy | classify、max_pages、interval、keyword | 分类/关键词；分类规则保持 |
| custom_list | name、list_url（含 {page}）、pages、interval、item_selector、link_pattern、region | CSS 选择器 + 链接正则；测试接口返回 count/items/first_detail |

规则保持：

- 单来源运行与全部运行使用全局单飞锁；重复触发返回“上一轮采集还在进行”。
- 抓取尊重 robots 配置（crawl_respect_robots）、User-Agent 配置、每域请求间隔；请求计数、列表数、新增数、详情数写入 crawl_runs。
- 详情抓取策略：matched（只抓有匹配的）/all/none；crawl_lookback_days 限制回看；crawl_detail_policy 保持。
- 去重：URL 精确；标题+采购人重复检测；已存在不重复入库。公告可保留 dup_of、simhash；转载/重复提示保留。
- 快照：抓取的原始 HTML 存 snapshots/，记录 snapshot_sha256；清理公告时同步清理快照。
- 附件：解析并登记；下载附件异步任务保留；下载失败记 warning，不阻塞主流程。
- 自动 AI 复核：ai_auto_check_top_n 对最近一天、规则匹配、status in (new, fav) 的 tender 公告按 score 前 N 条复核；失败不中断。
- 采集完成后 auto_ai_check() + notify.push_new_matches()；与原行为一致。

### 5.6 标讯、匹配与 AI 解读

- 列表筛选保持：关键词（标题/采购人/项目编号）、地区、匹配结论、处理状态、公告类型、仅匹配/全部、主体、排序（score/publish/deadline/budget）、隐藏已截止、分页。SQL 语义逐条对比。
- 匹配：订阅的 include/exclude、地区、分类、公告类型、预算上下限（万元）、采购人关键词；规则分 + BM25 top-k（k=5，min_score=0.1）；SimHash/8-shingle Jaccard/containment 用于雷同/重复；结果写 matches 的 score、level、level_by、reasons_json、missing_json、keyword_hits、status、assigned_to、notified。不重算不调参。
- 文本算法精确规格：分词去标点/停用词；SimHash 64 位（token 频次、MD5 前 8 字节大端、按位加权）；shingles k=8；Jaccard/containment 标准公式；BM25(k1=1.5,b=0.75)。这些是 Java 移植的黄金测试重点。
- 详情/匹配状态：收藏、忽略、不感兴趣、指派给同事、重新匹配、AI 复核、手动抓取正文；状态值与通知触发保持。
- 导入公告：URL 导入与标题+正文导入；URL 已存在时返回已有 id；错误文案保持。
- AI 解读 ai_summary：one_line、requirements、scoring、key_dates、risks、suggestion；写入 ai_summary_json；未配置 AI 时的错误/禁用行为保持。
- AI 复核 matches/{mid}/ai_check：复核规则匹配，写 level_by；调用失败保留原结论并记录错误。
- 甲方历史：按采购人聚合历史公告/中标信息，字段与接口保持。
- 结果公告关联：抓取结果公告后关联项目/更新结果（link_results）；这是“结果登记后技术方案自动入历史标书库”之外的联动，需一起移植。

### 5.7 项目、招标文件与准备清单

- 项目看板状态：evaluating、preparing、reviewing、ready、submitted、opened；另有 done 表（won/lost/abandoned 等）。状态下拉允许值、状态变更副作用、项目动态（project_events）保持。
- 手动新建与从公告立项（复制字段、关联 notice_id、匹配状态变更、在投提醒）；从公告立项的前端提示保留。
- 项目详情 5 个 tab 的全部字段：概览与节点（项目/保证金、节点、动态、结果公告）、招标文件与清单、标书编写、合规体检、审核与投递；字段名与保存语义保持。
- 招标文件：上传/下载附件并解析 PDF/DOCX/TXT；提取 chars/pages/warning/text_path；tender_docs 分析 JSON 结构保持；规则分析与 AI 深度解析两条路径；手动编辑分析结果（analysis_by）。
- 准备清单：基于招标文件/分析结果生成；导出 Word；清单表项字段保持；重新分析后重建规则保持。
- 项目审核：提交审核/通过/退回/强制通过；通知给 owner 与 reviewer；状态与 bid_doc 锁定保持。
- 投递登记：平台、平台账号、CA 持有人、方式、时间、回执文件；开标结果：won/lost/failed/abandoned、金额、中标人、得分、复盘；结果公告关联；统计口径保持。
- 结果登记后技术方案入历史标书库：保持触发条件与入库字段。

### 5.8 标书、章节与合规

- 默认目录/章节结构、kind（form/price/qualification/performance/personnel/deviation/tech 等）、form_key、level、order_no 保持；默认大纲与投标函/报价联动保持。
- 标书状态以原代码为准（含 draft/reviewing/approved 等）；approved 后锁定编辑；审核动作与状态机保持。
- 章节操作：新增、保存（含 Ctrl+S 的语义）、移动、删除、生成、AI 起草、AI 改写 6 种预设（polish、expand、shorten、formal、score、custom）、不使用 AI 生成、引用资料（qualification/performance/personnel）、版本（保存/预览/恢复）、标记已审核。
- 章节 kind 生成规则：form（按 form_key 填表）、price（报价）、qualification/performance/personnel（引用资料库）、deviation（偏离表）、tech（AI/模板）；占位符【待补充：…】与替换规则保持。
- 技术方案 AI：WRITER_SYSTEM 提示词、资料检索 top-k、招标文件摘录 top-k、事实上下文、输出清理（sanitize_ai_text）逐字移植；AI 未配置/超时/JSON 错误的行为保持。
- 价格：行项目（名称/品牌规格/数量/单位/单价/小计）、合计、预算提示；保存后同步投标函金额（大写/小写）与开标一览表；财务可改价；保持。
- 章节版本：每次保存/生成/改写/恢复生成 section_versions；版本内容/备注/操作人；恢复时写入新版本并更新正文；保持。
- 合规：10 类规则按原顺序、严重级别（error/warning/info）、category/title/detail/section_id；checks.summary 与 passed；AI 逐条核对★条款；历史记录与详情保持；定位到章节。
- 导出：标书 Word 与准备清单 Word 的结构、样式、图片、页码、未完成章节是否包含（include_unfinished 默认 true）保持；不改变模板。

### 5.9 任务、调度与通知

Quartz 定时（按 settings 动态重排；返回 next_runs）：

| 任务 | 时间 | 行为 |
|---|---|---|
| crawl | crawl_hours 的每小时第 5 分钟 | 若 crawl_enabled，串行跑所有启用来源，然后自动 AI 复核与推送新匹配 |
| catch-up | 启动后 45 秒，一次 | crawl_enabled、有启用来源、且上次采集超过 60 分钟或从未采集时补采 |
| digest | digest_time（默认 08:30） | 每日标讯早报（Top N、wecom/dingtalk/feishu + 站内通知） |
| reminders | reminder_time（默认 09:00） | 10 天内项目节点、60 天内到期证书/CA、开标超 15 天保证金待退、过期资料等通知 |
| cleanup | 每日 03:30 | 按 crawl_keep_days（默认 180）删除未立项/未收藏公告与匹配、已读通知、快照；保留已关联项目或 fav/project 的匹配 |

jobs 异步任务（8 种 kind；由 Worker 领取；页面轮询进度）：attachments、check、crawl、crawl_all、generate_all、rewrite、tender_ai、write_section。

- 保留 jobs.id、status、progress、total、message、result_json、created_by、created_at/updated_at。前端按 job_id 轮询；结果结构保持。
- 行为改进（不改变页面功能）：服务重启时，遗留 running 任务标记为 error 并写入“服务重启导致中断，请重试”，避免永久卡死；不自动重跑 AI 任务以免重复计费。
- 任务幂等：写章节前校验状态；失败保留原内容；重复点击由前端按钮 loading 与服务端状态双重限制。
- 通知：保留 kind（match、digest、deadline、expire、bond、assign、review、warning 等）、dedup_key、read、link；已读语义保持；未读数 60 秒轮询。
- 群机器人：企业微信、钉钉（加签 secret）、飞书（签名 secret）三套 webhook；发送测试保留；失败只记日志/任务 error，不回滚业务。
- 早报/提醒的内容格式与排序保持；个人通知与管理员广播的接收人规则保持。

### 5.10 统计与设置

- GET /api/stats/dashboard、/api/stats/overview 的 KPI、近 6 个月漏斗、地区、竞争对手、AI 用量字段全部保留；统计口径与近 30 天/6 个月时间边界保持；空数据时返回 0 而非报错。
- 设置键全部保留：llm_preset、llm_provider、llm_model、llm_base_url、llm_api_key、llm_temperature、llm_timeout、llm_max_tokens、ai_auto_check_top_n、crawl_enabled、crawl_hours、crawl_detail_policy、crawl_lookback_days、crawl_keep_days、crawl_respect_robots、crawl_user_agent、digest_time、reminder_time、remind_days、expire_warn_days、digest_top_n、system_name、notify_wecom_webhook、notify_dingtalk_webhook、notify_dingtalk_secret、notify_feishu_webhook、notify_feishu_secret。
- 8 个 AI 预设保持：DeepSeek、通义千问、豆包、智谱 GLM、Kimi、Ollama、OpenAI、Anthropic；GET /api/settings 返回 {settings, presets, llm_enabled, next_runs} 形状保持。
- AI 启用条件保持：provider 为 openai/anthropic、base_url/model 非空，且 key 非空或地址含 localhost/127.0.0.1；温度默认 0.3、超时 120 秒、max_tokens 4096。
- AI 调用记录：成功/失败都写 ai_usage（feature、provider、model、prompt_tokens、completion_tokens、ok、error、created_at）；feature 名称保持（notice_summary、qualification、tender_<key>、write_tech、rewrite、compliance、test；修复重试为 feature:fix）。
- 设置保存后：Quartz 重新加载 crawl/digest/reminder 计划；AI 配置即时生效；next_runs 返回下一次时间。
- 用户管理：列表/新增/编辑字段（username、display_name、role、phone、password、active）与校验保持；6 个角色显示名保持；操作日志最近 300 条。

### 5.11 API 兼容细节

- 路径、方法、路径参数与查询参数保持；Base 路径 /api。
- JSON 字段 snake_case；列表/详情结构保持；0/1 标志位在 DTO 层按旧类型输出。
- 错误响应保留 FastAPI 风格的 detail 字段（业务错误为字符串）；校验错误新系统可返回 400 + detail 字符串；FastAPI 原 422 数组结构不做逐字兼容，但会写进变更清单。
- 时间格式：旧 API 常见为 YYYY-MM-DD HH:MM:SS、YYYY-MM-DD、YYYY-MM-DDTHH:mm；由字段级映射输出相同格式；新前端用 dayjs 解析，不靠字符串截断。
- GET /api/health 保留 {ok:true, desktop:false, version:<新版本>}；版本号升级为 2.0.0 属预期变更（如需保持 1.1.1 可在确认时指定）。
- 保留 /api/docs 入口（重定向到新 OpenAPI UI）；原 FastAPI 的 docs_url 是 /api/docs。
- 所有新增端点/字段使用独立命名空间，不改变旧字段类型；如需新增，先在接口清单标注“新增”。
- 旧通知 link 中的 #/... 会在前端由统一 resolver 转新路由；新通知优先写新路径，兼容旧链接。

## 6. 前端设计（tiangong-admin-ui）

### 6.1 设计目标与硬约束

前端按 tiangong-admin-ui v2.0（2026-10-27）设计，遵循以下不可协商规则：

- 列表/表格的详情与编辑必须进入独立页面/路由，禁止用 modal、drawer、popover、展开行承载记录详情或编辑。
- 左侧二、三级导航可折叠；含当前页的分支默认展开；折叠后仍能看出当前所在位置。
- 整个左侧导航使用浅色：白或浅中性表面，中性文字/图标，品牌蓝选中；禁止深色、藏青、黑色、渐变或整块品牌蓝侧栏。
- 标题用 Medium 500，正文 400；语义色只表达状态/风险；不滥用装饰性阴影、渐变、KPI 大卡片。
- 覆盖 default、hover、active、disabled、loading、validation、empty、feedback 状态；破坏性操作有明确后果与确认。

当前阶段只做设计，未进行渲染验收；实现阶段必须对照 V2 导航与组件图（p11 导航、p14/30 表格、p18 表单、p31 描述、p38 卡片、p40–42 反馈）逐页截图比对，并披露未验证项。

### 6.2 视觉 token 与组件映射

**颜色**（直接取自规范，不用近似色）：

| 角色 | 值 |
|---|---|
| 品牌主色 / 默认主操作 | #006FF7 |
| 主色 hover / pressed / disabled | #2484F8 / #005BD1 / #B3D4FD |
| 成功 / 警告 / 危险 / 信息 | #21BF55 / #F4AB00 / #F53F3F / #B0B2BF |
| 标题 / 正文 / 次级文字 / 三级文字 / 占位符 | #2A2B33 / #414352 / #64677A / #9092A3 / #B0B2BF |
| 输入边框 / 分割线 | #DCDDE5 / #EBEBF0 |
| 导航选中背景 / 页面背景 / 禁用背景 | #EAF1FD / #F7F9FF / #F6F6F8 |
| 表头填充 | #F7F8FA |

**字阶**（标题 500，正文 400）：

| 级别 | 字号/行高 | 用途 |
|---|---|---|
| H0 | 28/36 | 工作台欢迎语 |
| H1 | 24/32 | 页面标题（少用） |
| H2 | 20/28 | 卡片/弹窗标题 |
| H3 | 18/26 | 表单分组/面板标题 |
| H4 | 16/24 | 子模块标题、表头 |
| Body | 14/22 | 表格、输入、正文 |
| Caption | 12/20 | 说明、校验错误、时间、脚注 |

字体：中文优先 PingFang SC，开源回退 Source Han Sans / Noto Sans CJK SC；拉丁/数字 Inter。字体本地打包，离线可用，不在运行时加载 CDN。

**布局与形状**：外框四周 8 px，侧栏与内容间距 12 px，内容内边距 16 px；一级导航 72 px，二级导航 160 px；侧栏表面圆角 12 px，控件默认 4 px，导航选中 6 px。阴影只用于浮层：下层 `0 2px 8px rgba(0,0,0,.10)`、中层 `0 6px 16px rgba(0,0,0,.12)`、上层 `0 12px 32px rgba(0,0,0,.14)`；静置卡片不加抬升阴影。

**Element Plus 映射**：通过全局 CSS 变量覆盖——主色 #006FF7、成功/警告/危险/信息对应上表、页面背景 #F7F9FF、正文 #414352、标题 #2A2B33、边框 #DCDDE5、表头 #F7F8FA；按钮/输入框默认 32 px，圆角 4 px。不要直接使用 Element Plus 默认蓝色、默认圆角或默认深色侧栏。图标统一使用一套线性图标；若技能包图标字体缺少所需图标，使用 Element Plus 线性图标并统一线宽，验收时记录替代范围；不用 emoji 代替图标。

### 6.3 信息架构与导航

| 一级导航 | 路由 | 二级导航 | 可见性 |
|---|---|---|---|
| 工作台 | /dashboard | — | 所有登录用户 |
| 标讯中心 | /notices | —（列表 + 详情页） | 所有登录用户 |
| 投标项目 | /projects | —（看板/列表 + 详情页） | 所有登录用户 |
| 企业资料 | /library | 资料库 /library、企业主体 /companies、订阅规则 /subscriptions、平台账号与 CA /accounts | 所有登录用户 |
| 数据看板 | /stats | — | 所有登录用户 |
| 采集来源 | /sources | —（来源页 + 运行记录页） | 所有登录用户 |
| 系统设置 | /settings/llm | AI 模型（/settings/llm）、采集与提醒（/settings/crawl）、群机器人推送（/settings/notifications）、用户与角色（/settings/users）、操作日志（/settings/audit） | 仅 admin；路由守卫与旧页面兜底保持 |

说明：

- 旧“主体与订阅”是一个页面；新 IA 拆成“企业主体”“订阅规则”两个二级项，功能与字段不变，便于详情/编辑独立路由。旧 `#/companies` 重定向到 `/companies`。
- 旧“系统设置”页内 tabs（ai/crawl/notify/users/audit）改为二级导航，五个 tab 的功能逐一保留。
- “标讯中心”的导入公告是动作，列表页提供入口，独立路由 `/notices/import`；“立项”进入独立 `/projects/new`，不再用弹窗。
- 顶部栏保留：系统名称、通知铃（未读数，点击进入通知页）、用户菜单（修改密码、桌面版数据目录与退出程序、非桌面版退出登录）。原通知 popover 改为独立页以满足“记录列表走页面”；通知的未读角标仍每 60 秒刷新。
- 一级导航在非 admin 下隐藏“系统设置”；其余菜单按旧系统全部可见。路由守卫只拦 settings；其余页面后端按原矩阵判权限。

### 6.4 路由清单

| 路由 | 页面/内容 | 说明 |
|---|---|---|
| /login | 登录 | 用户名/密码、初始密码提示；已登录跳工作台；desktop 自动登录不经过此处 |
| /dashboard | 工作台 | 5 步引导、4 KPI、今日推荐、10 天内节点、60 天内到期证书、采集状态 |
| /notices | 标讯列表 | 筛选、分页、匹配理由/缺项、截止印章、来源、状态；URL 保留查询条件 |
| /notices/import | 导入公告 | 链接导入 / 标题+正文导入 |
| /notices/:id/overview | 公告详情-概要与匹配 | 字段、中标人、资格原文、各主体匹配及 AI 复核、转载、附件 |
| /notices/:id/ai | 公告详情-AI 解读 | one_line、requirements、scoring、key_dates、risks、suggestion |
| /notices/:id/content | 公告详情-正文 | content_text 等 |
| /notices/:id/history | 公告详情-甲方历史 | 采购人历史聚合 |
| /projects | 投标项目 | 看板（evaluating/preparing/reviewing/ready/submitted/opened）+ 已结束表；筛选 |
| /projects/new | 手动新建 / 从公告立项 | 支持 notice_id 预填与在投提醒 |
| /projects/:id/overview | 项目-概览与节点 | 项目/保证金字段、动态、结果公告 |
| /projects/:id/tender-docs | 项目-招标文件与清单 | 上传/解析、下载公告附件、规则/AI 分析、准备清单、导出 |
| /projects/:id/tender-docs/:tid | 招标文件分析详情 | 警告、时间/保证金、评分、废标★、文件组成/格式/签章、澄清问题 |
| /projects/:id/bid-doc | 项目-标书编写 | 章节树、编辑器、工具栏、版本、引用资料、标记审核 |
| /projects/:id/bid-doc/price | 项目-报价 | 行项目、增删、合计、预算提示、同步投标函 |
| /projects/:id/bid-doc/sections/:sid/versions | 章节版本 | 版本列表、预览、恢复 |
| /projects/:id/compliance | 项目-合规体检 | 运行/含 AI 体检、历史、KPI、问题列表/去修改 |
| /projects/:id/submission | 项目-审核与投递 | 标书状态/审核、投递登记、开标结果与复盘 |
| /library | 企业资料库 | 6 类资料、主体筛选、搜索、有效期状态、附件 |
| /library/new、/library/import | 新增/导入资料 | 导入仅 solution/history_bid |
| /library/:id、/library/:id/edit | 资料详情/编辑 | 独立页面；附件、字段随类别 |
| /companies | 企业主体 | 主体卡片/列表与资料库条数、订阅入口 |
| /companies/new、/companies/:id、/companies/:id/edit | 主体新增/详情/编辑 | 22 字段分组显示，不删字段 |
| /subscriptions | 订阅规则 | 列表、启用状态、预算、预览入口 |
| /subscriptions/new、/subscriptions/:id/edit、/subscriptions/:id/preview | 订阅新增/编辑/预览 | 预览最近 30 天、前 30 条；重新匹配最近 7 天 |
| /accounts、/accounts/new、/accounts/:id/edit | 平台账号与 CA | 到期标记 <0/≤30 天；不保存密码或 CA 口令 |
| /stats | 数据看板 | 主体筛选、KPI、月度漏斗、地区、竞争对手、数据表 |
| /sources | 采集来源 | 合规提示、添加自定义来源、来源卡片、运行记录 |
| /sources/new、/sources/:id/edit | 自定义来源新增/设置 | 四类来源配置、测试抓取、删除 |
| /sources/:id/runs | 来源运行记录 | 最近 20 条、详情日志 |
| /settings/llm、crawl、notifications、users、audit | 系统设置五个分区 | 旧 tabs 功能全部保留 |
| /settings/users/new、/settings/users/:id/edit | 用户新增/编辑 | 独立页面 |
| /notifications | 通知中心 | 未读/全部、单条已读/全部已读、点击 link；替代旧 popover |
| /account/password | 修改密码 | 替代旧菜单内的小表单 |
| /403、/:pathMatch(.*)* | 无权限/未找到 | 提供返回工作台 |

### 6.5 旧 hash 深链重定向

启动时若 `location.hash` 以 `#/` 开头，按以下表解析后 `router.replace`：

| 旧链接 | 新路由 |
|---|---|
| #/dashboard | /dashboard |
| #/notices | /notices |
| #/notices/:id | /notices/:id/overview |
| #/projects | /projects |
| #/projects/:id?tab=overview | /projects/:id/overview |
| #/projects/:id?tab=tender | /projects/:id/tender-docs |
| #/projects/:id?tab=doc | /projects/:id/bid-doc |
| #/projects/:id?tab=check | /projects/:id/compliance |
| #/projects/:id?tab=submit | /projects/:id/submission |
| #/library | /library |
| #/companies | /companies |
| #/accounts | /accounts |
| #/stats | /stats |
| #/sources | /sources |
| #/settings | /settings/llm |
| #/settings?tab=ai/crawl/notify/users/audit | 对应 /settings/llm/crawl/notifications/users/audit |
| 通知中的 #/notices/:id、#/projects/:id 等 | 同上规则；由统一 resolver 处理 |

保留旧查询参数 `q`、`sub` 到新对应路由的 query，无法对应时丢弃并保持页面可用；未知 hash 回工作台。旧 tabs 的具体参数名以 Phase 0 静态枚举为准，本表先覆盖已确认的值。

### 6.6 重点页面形态

**工作台（首页）**：只显示一级导航，不强行套一个大白容器；5 步引导用 Steps，未完成才显示；4 个 KPI 模块；今日推荐用列表而非装饰卡；10 天内节点、60 天内到期证书、采集状态各自模块化。所有跳转用路由。

**标讯中心**：页头标题 + 主动作（导入/立即采集，按角色）；筛选栏在表格上方；表格支持紧凑行，超过 4 个行内操作收进“更多”菜单；详情/编辑类操作进入独立页。截止印章是产品识别元素，用小型圆形/方形印章式视觉，颜色只在临期/过期时表达风险，不作为装饰渐变。

**投标项目**：看板列头显示状态与数量；卡片显示名称/主体/编号/截止/预算/状态/任务提示；已结束项目走表格视图。项目详情使用固定头部（返回、标题、主体、编号、截止印章、状态），内部 tab 使用嵌套路由；不要在 tab 内再弹详情。

**标书编写**：左侧章节树（可折叠、缩进、当前高亮、待补充计数、字数/占位统计），右侧编辑区；工具栏“添加章节、报价、生成整本、导出 Word、重建目录”；编辑区含标题/级别/kind、正文、保存（Ctrl+S）、AI 起草、AI 改写、不用 AI 重新生成、引用资料、版本、标记已审核、上移/下移/删除。章节追加、改写预设、引用资料选择属于短动作，可用 modal；报价、版本与所有记录详情进入路由页面。

**合规体检**：顶部 KPI（error/warning/info/passed、时间）；问题列表用类型标签 + 标题 + 详情 + “去修改”按钮定位章节；历史记录切换；空状态与运行中状态明确。

**企业资料**：6 类用 tabs（同类数据的不同视图，允许）；表头随类别变化；新增/编辑/详情/导入均为路由页面；附件上传与预览按文件类型；有效期用标签 + 日期（过期/将到期/长期）。

**主体/订阅/账号**：主体与订阅拆分为两个列表页，但保留“资料库条数”等交叉信息；主体 22 字段按“基本信息 / 联系与银行 / 经营与规模”分组；删除主体前提示“有投标项目不可删”；CA 到期使用状态色；所有编辑走独立页。

**数据看板**：主体筛选；4 个 KPI；ECharts 堆叠柱状图（对数刻度）和地区/竞争对手表；不使用装饰性进度条/大插画；空数据有说明；原 SVG 数据表可保留为表格视图。

**采集来源**：合规提示用 Alert；状态（未启用/启用中/暂停至）用状态标签；来源卡片操作按 admin/manager/sales 鉴权；自定义来源编辑页包含四类配置与测试预览；运行记录页用表格 + 展开详情。

**系统设置**：五个二级页面；AI 表单有预设下拉、密码脱敏、测试连接按钮；采集与提醒显示 next_runs；推送三套 webhook 与测试；用户列表进入独立新增/编辑页；审计日志只读表。

**通知/账户**：通知中心列表（未读/全部），支持单条/全部已读与 link 跳转；账户密码独立页；桌面版菜单展示数据目录与退出程序。

### 6.7 交互与状态

- 所有请求：按钮 loading、表格 loading、页面级错误（可重试）、空状态（说明 + 主操作）；不用假的成功提示。
- 401：清空会话并跳登录（带 returnUrl）；403：/403；409：保留编辑内容并提示冲突；429：显示服务端“失败次数过多”或限流提示；422/400：定位字段。
- 表单：必填与格式错误就近显示；离开未保存内容时确认；保存成功回到详情或列表并保留筛选/分页。
- 列表状态放 URL query；返回时恢复筛选、排序、页码、滚动位置（router scrollBehavior + 组件状态）。
- 长任务：提交后跳转/留在当前页并显示进度；轮询 `GET /api/jobs/{id}`（1 秒起，逐步退避到 3 秒）；刷新页面可按 job_id 恢复；完成刷新相关数据和通知。
- 通知：60 秒轮询未读数与列表；页面隐藏时暂停（visibilitychange），恢复时立即刷新；退出登录清理定时器。
- 上传：显示进度/大小限制/失败原因；100 MB 前端预检查，服务端为准。
- 无障碍：表单 label、按钮可访问名称、焦点可见、错误不只靠颜色；导航折叠 aria-expanded；键盘可达；Ctrl+S 保存仅在编辑器生效。
- 响应式：以 1280 px 及以上桌面为主；1024–1280 压缩留白；更窄时表格横向滚动，不承诺移动端布局。

### 6.8 前端工程

```text
src/
  api/         生成的类型 + Axios 客户端 + 错误映射
  stores/      auth、permissions、notifications、jobs、dictionaries
  layouts/     AppShell（一级/二级导航）、AuthLayout
  pages/       dashboard、notices、projects、library、companies、subscriptions、accounts、stats、sources、settings、notifications、account
  components/  PageHeader、FilterBar、DataTable、StatusTag、DeadlineSeal、KpiCard、EmptyState、JobProgress、SectionTree、Upload
  router/      路由表、守卫、旧 hash resolver
  styles/      tokens.css（天工变量）、element-overrides.css、print.css
```

- 路由懒加载；布局与权限守卫；`meta: { roles }` 仅用于 settings；按钮权限用统一 `can()`（与后端矩阵同源，最好由生成脚本导出）。
- API 类型由 OpenAPI 生成；金额、日期、0/1 标志位在客户端不私自转换；错误统一读取 `detail`。
- 业务字典（公告类型、状态、角色、6 类资料、6 种改写）集中定义，避免页面各自硬编码。
- 测试：Vitest 组件测试；Playwright 覆盖 6 角色、关键 CRUD、上传/导出、任务轮询、旧链接、折叠导航、禁止弹窗详情。
- 构建：pnpm；生产构建产物同时供 Nginx 与桌面版 Spring Boot 静态资源使用；不使用运行时 CDN。

### 6.9 与旧 UI 的明确偏离（均保留功能）

| # | 旧形态 | 新形态 | 理由 |
|---|---|---|---|
| 1 | 3 组导航（日常/资料/管理） | 7 个一级模块 + 2 处二级导航 | 天工 72/160 布局；模块边界更清楚；所有旧入口保留 |
| 2 | “主体与订阅”单页 | 企业主体、订阅规则两个二级页 | 记录详情/编辑走独立路由；避免超长混合页面 |
| 3 | 设置页 5 个 tab | 5 个二级路由 | 可收藏/刷新/分享；满足设置分区可深链 |
| 4 | 标讯详情 drawer | `/notices/:id/*` 页面 | 天工硬规则；可分享、可刷新 |
| 5 | 记录编辑 modal | 独立新增/编辑页 | 天工硬规则；复杂表单更稳 |
| 6 | 报价编辑 modal | `/projects/:id/bid-doc/price` 页面 | 行项目表格复杂，属记录编辑；保留全部字段 |
| 7 | 通知 popover | `/notifications` 页面 | 列表类内容走页面；保留铃铛与角标 |
| 8 | 版本预览 modal | 版本独立页 | 版本是记录详情；可对比/恢复 |
| 9 | 设置 tab 的用户编辑 modal | 用户独立编辑页 | 记录编辑必须走页面 |

仍允许的 modal：删除/退回/强制通过等确认；AI 改写预设选择；引用资料选择；新增章节短表单。它们不是“列表记录详情/编辑”，且属于短动作。

## 7. 数据迁移与上线

### 7.1 迁移工具

提供一次性 Java 迁移程序（独立 profile/命令，使用 sqlite-jdbc 只读打开旧库）：

- `--dry-run`：只读取、输出每表行数、异常字段、冲突与计划；不写新库。
- 正式运行：按依赖顺序复制 24 张表；保留 id；把 JSON 转 jsonb、0/1 转 boolean、时间转 timestamptz/date；文件与快照上传 MinIO/local；设置加密；会话哈希；密码保持；写迁移日志。
- 结束：重置所有 identity 序列；校验每表行数、外键关联、金额/日期抽样、文件 SHA-256、设置可解密、用户可用旧密码登录、旧 token 仍可鉴权。
- 幂等：按主键 upsert；重复执行不重复文件/不重复审计。

### 7.2 迁移步骤

1. **备份**：停写后备份 `bidding.db`、`data/files`、`data/snapshots`、`data/exports`、`data/初始管理员密码.txt`、`.env`；校验可恢复。旧容器/镜像保留。
2. **搭新栈**：在 `8601` 起新 compose（web/app/postgres/redis/minio），不碰旧 8600。
3. **迁移**：dry-run；迁移；校验；启动；跑 API 差分（只读 + 克隆库写测试）。
4. **业务验收**：用当前真实数据检查登录、3717 条公告筛选、3 个来源、匹配、统计；用测试数据走完整标书流程。
5. **冻结窗口**：公告/写入暂停（停旧调度与写入；页面提示维护）；记录旧库最后位置。
6. **增量迁移**：再次运行迁移（upsert 旧库新数据）；校验行数/哈希；确认无新增写入。
7. **切换**：停旧容器；新 compose 将 web 发布到 8600；检查 health、登录、Cookie、上传/下载、导出、隧道；SakuraFrp 映射不变。
8. **观察与回滚**：观察 24–72 小时；旧容器/旧数据保留至少 30 天。回滚为停新、启旧容器；回滚前记录切换窗口新写入的数据，避免丢失。

当前库只有 3717 条公告与少量基础数据，迁移窗口预计 10–20 分钟；仍按上述可回滚流程执行。

### 7.3 文件与配置

- `files.stored_path` → MinIO key；迁移时按原路径读文件、校验 SHA-256、上传、改写。缺失文件要报清单，不能静默丢。
- `snapshots` 目录 → `snapshots/` 前缀；`snapshot_sha256` 保留。`exports` 是生成物，不被业务表引用；按需归档，不强制迁入。
- `settings` 中的 AI key/Webhook 改为加密 envelope；`GET /api/settings` 仍脱敏；旧值仅在迁移进程内存中解密/加密，不写日志。
- `sessions` 旧 token 哈希迁移，旧 Cookie 可继续使用；新登录生成新 token。过期会话不迁移。
- 初始管理员密码文件若存在，保留提示；生产建议确认密码后删除该文件（原 README 也提示）。

### 7.4 备份与运维

- 每日 `pg_dump`（自定义格式）+ MinIO 数据目录/对象镜像 + `.env`/密钥的安全离线备份；保留至少 30 天，每季度演练恢复。
- backup 不放在同一磁盘唯一副本；`APP_ENCRYPTION_KEY` 单独保管，否则敏感设置不可恢复。
- 备份/恢复脚本纳入 compose 文档；升级前手动备份。
- 监控：/actuator/health 内网探活、Docker healthcheck、日志轮转、磁盘/队列积压告警；公网只暴露 8600。

## 8. 测试与验收

### 8.1 分层测试

| 层面 | 方法 | 通过标准 |
|---|---|---|
| 单元 | JUnit 5 覆盖匹配、文本、合规、导出辅助、日期规则 | 黄金样例逐条一致 |
| API 差分 | 旧 Python 服务 vs 新 Java 服务，同一 fixture 库；逐接口请求/状态/JSON/数据库副作用比对 | 95 个业务 API 全部覆盖；允许差异仅限已批准清单（版本号、redirect 路径、错误校验结构等） |
| 权限 | 6 角色 × 关键接口矩阵；admin 绕过；未登录 401；无权限 403 | 与 §5.2 完全一致 |
| 采集 | 离线 fixture HTML 覆盖 ccgp_list/ccgp_search/ggzy/custom_list、列表/详情 | 解析字段、去重、数量、日志、附件一致 |
| 文本/匹配 | Python 生成黄金向量：分词、SimHash、Jaccard/containment、BM25、分数/等级/理由/缺项 | 字符串/数值逐条相等 |
| AI | WireMock 录制服务，比较请求 prompt/参数、JSON 修复重试、usage 记录；未配置/失败分支 | 提示词与行为一致；不真实调用付费模型 |
| 文档 | 同一资料/项目生成 DOCX；解包比较正文、表格、图片、页码/页眉页脚、样式；PDF 文本抽取比对 | 语义与结构一致；人工抽查样式 |
| 迁移 | 真实旧库副本；dry-run + 正式；每表行数/哈希/文件 SHA/登录/会话 | 0 丢失；可重复；旧 token 可登录 |
| UI | Playwright 覆盖 6 角色、全部路由、CRUD、上传下载、任务轮询、旧链接、导航折叠、无 modal 详情 | 所有旧功能可完成 |
| 视觉 | 对照 V2 p11 导航、p30 表格、p18 表单、p31 描述、p38 卡片、p40–42 反馈，1440×900 截图 | 无未解释的偏差；披露未验证项 |
| 性能 | 10k 公告下筛选分页、20 并发、100 MB 上传、长任务 | 查询 P95 目标 < 800 ms；无内存泄漏/任务重复；大上传稳定 |
| 安全 | 401/403、登录限速、会话过期、上传越界、路径穿越、密钥脱敏/加密、安全头 | 无高危问题；不记录明文密钥 |

原 13 个测试场景全部纳入回归集，不以“新写测试”为由漏掉旧场景。

### 8.2 差分测试方法

1. 固定旧库 fixture（含 sources、notices、matches、projects、bid_docs、checks、notifications、jobs 等）；用原代码生成基线响应，字段/时间做可控归一。
2. 同一组请求分别打到旧/新服务，比较 HTTP 状态、JSON 结构、值、数据库行变化；对上传/导出比较内容哈希与结构。
3. 每个端点至少一个成功路径 + 一个失败路径 + 一个权限路径；写接口要比较副作用，不只响应。
4. 差异必须解释：属于有意变更 → 写入 `deviations.md` 并经用户确认；否则修到一致。
5. 最终产出一张 97 行的覆盖表（95 业务 + health + root），每行标记负责人、测试、状态。

### 8.3 验收门槛

- 覆盖表 100% 通过；24 表迁移行数/校验通过；9 个页面与全部动作通过；8 种 job、10 类合规、7 个 AI feature 均有测试。
- 无 P0/P1 缺陷；P2 有明确处理计划；已批准偏离项全部记录。
- UI 通过天工规则检查（浅色侧栏、72/160、详情/编辑独立页、折叠、状态覆盖、Medium 标题、语义色）；截图归档。
- 真实旧数据副本上完成一次迁移 + 回滚演练；切换窗口有备份与负责人。
- 用户验收：邀请使用旧系统的人员按角色各走一遍核心流程。

## 9. 实施计划与估算

| 阶段 | 内容 | 交付物 | 预估（人日） |
|---|---|---|---|
| P0 基线冻结 | 枚举 97 路由/9 页面/24 表/8 job/10 检查/7 AI feature；抽 OpenAPI；造 fixture；确认 5 个决策；写等价清单与偏离表 | parity-matrix、fixture、测试脚手架 | 3–5 |
| P1 底座 | compose、Flyway、24 表、security/session、settings、files、companies、library、subscriptions、accounts | 可登录/可存主体资料的文件服务 + 首批差分 | 8–12 |
| P2 标讯 | 来源适配器、公告、匹配/文本算法、AI、jobs、Quartz、通知、导入/立项 | 采集→匹配→通知闭环通过差分 | 12–16 |
| P3 项目 | projects、tender_docs、checklist、bid_docs、sections/versions、price、compliance、export、审核/投递/结果、stats | 标书全链路通过差分 | 15–20 |
| P4 前端 | 全部页面与路由、天工主题、6 角色、旧链接、任务轮询、视觉验收 | 可用的 Vue 前端 + Playwright + 截图 | 16–22 |
| P5 迁移与切换 | 迁移工具、真实库演练、全量差分、性能/安全、切换/回滚 | 上线、回滚演练记录 | 6–10 |
| P6 桌面版 | jpackage/jlink、内嵌 PostgreSQL、安装包、自动登录/退出/首次演示数据询问 | Mac/Windows 安装包 | 8–12 |

**合计**：服务端 + 前端约 70–100 人日；桌面版另加 8–12 人日。按 1 后端 + 1 前端并行，约 10–14 周；单人全栈约 4–6 个月。估算以功能等价与差分测试为准，不含采购、操作系统签名/公证等待；P0 后按等价清单再校准。

交付顺序：P0 → P1 → P2/P3 与 P4 并行 → P5 → P6（桌面不影响服务端上线）。每个阶段都必须有可运行的测试与验收，不做“最后一次性联调”。

## 10. 主要风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| 外部招标网站 HTML 改版 | 采集失效 | 与原系统一样可通过来源配置/解析适配修正；用历史 fixture 做回归；上线后保留错误日志与运行记录 |
| Python jieba 与 Java 分词差异 | 匹配分数/理由变化 | 锁定词典/版本；以 Python 输出为黄金向量；差异影响分数时调整适配层而非改规则 |
| PDFBox/pypdf、POI/python-docx 文本抽取差异 | 解析/清单/AI 输入变化 | 固定样本逐条比对；文本归一化规则显式记录；人工抽查 |
| 提示词/模型升级导致 AI 输出漂移 | 标书/摘要质量变化 | 提示词逐字移植；WireMock 比对请求；模型升级另行验收，不与本次改造绑定 |
| 旧权限过宽 | 安全风险 | 基线先保持；单独提出收紧清单；不混入还原验收 |
| 切换窗口数据漂移 | 丢公告/项目更新 | 冻结写、幂等迁移、最终行数/哈希校验；旧库/旧容器保留 |
| 迁移时间/空字符串/JSON 脏数据 | 启动失败或数据错 | dry-run 先跑真实库；异常清单；字段级转换；备份回滚 |
| 对象存储/MinIO 运维 | 附件不可用 | 私有桶、健康检查、每日备份、SHA 校验、恢复演练 |
| 桌面版内嵌 PostgreSQL 与签名 | 无法安装/启动 | 先做技术验证（spike）；Mac 签名/公证单独评估；必要时推迟桌面里程碑，不阻塞服务端 |
| 天工 UI 验收分歧 | 返工 | 先做 2–3 个代表页（导航/表格/编辑）评审，再批量铺开；偏离表前置确认 |
| 公网隧道暴露 | 安全风险 | 保留 8600 映射不变；HTTPS/访问限制/更严限速另行评估；至少确保登录限速、密钥脱敏与安全头 |
| 长任务/AI 成本 | 重复计费/排队 | 任务幂等、状态锁、重启不自动重跑 AI；用量表可审计 |
| 并发编辑 | 后写覆盖 | 先保持旧行为；可选版本列 + 409 冲突提示；单独确认 |

## 11. 待确认事项（请回复）

1. 桌面单机版：保留（推荐）还是不保留？若保留，服务端先上线、桌面版后补是否可接受？
2. 现有数据：直接迁移（推荐）还是新栈空库起步？
3. 旧权限：先原样保留（推荐），还是本次一起收紧？如收紧，请给出哪些角色可改项目/章节。
4. UI 信息架构：接受 7 个一级模块、拆分“主体与订阅”和设置五分区、旧详情/编辑 modal 改独立页，并保留旧 hash 重定向？
5. API 兼容：按“路径/方法/主要字段/副作用兼容 + 允许新增”执行？`/api/health` 的 version 是否允许升级？
6. 现有 SakuraFrp 隧道的 8600 映射是否在切换时保持不变？

**如果以上都按建议执行，回复“按建议执行”即可。** 确认后先进入 P0（只产出等价清单、fixture 与测试脚手架，不直接改业务功能）；P0 结果再评审，确认后才进入编码。

## 附录 A：P0 必须产出的文件

| 文件 | 内容 |
|---|---|
| docs/parity-matrix.md | 97 路由 × 方法 × 权限 × 页面/动作 × 测试 × 状态；9 页面所有按钮/字段；24 表；8 job；10 合规；7 AI feature；8 预设 |
| docs/api-contract.md | 旧响应样例、字段类型、错误文案、日期格式、0/1 标志位、分页/排序；与 FastAPI OpenAPI 对齐 |
| docs/deviations.md | 已批准的偏离（版本号、redirect 路径、校验错误结构、Tiangong 布局变化等） |
| docs/migration-plan.md | 字段级类型映射、SQLite 脏数据清单、文件映射、回滚步骤 |
| fixtures/ | 旧库快照、HTML/PDF/DOCX 样本、固定 AI 响应、期望输出/哈希 |
| 测试脚手架 | Python 旧服务启动脚本、差分 runner、JUnit/Testcontainers/WireMock/Playwright 基线 |

这些文件是开发前的“合同”；没有它们，不进入 P1。

