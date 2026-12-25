# 前端开发约定（AItoubiao Vue 3 改造）

## 技术栈与已存在的基础设施
- Vue 3.5 + TypeScript `<script setup lang="ts">` + Vite + Pinia + Vue Router 4 + Element Plus + ECharts + Axios。
- HTTP 封装：`@/api/http` 导出 `get, post, put, del, qs, upload, download, pickFiles, request, errorMessage`。所有请求 baseURL 为 `''`，Cookie 会话（bid_session），401 自动跳登录。`upload(file, kind)` 以 multipart 字段 file + kind 上传到 `/api/files`。
- 格式化：`@/utils/format` 导出 `fmtAmount, toDate, daysLeft, short, nowStr, fmtDateTime, fmtMd`。
- 全局状态：`@/stores/auth` -> `useAuthStore()`，字段 `me`（含 id, username, display_name, role）、`companies`、`cid`（当前主体 id，0 全部）、`roleName`，方法 `loadCompanies()`、`setCompany(id)`、`can(...roles)`、`companyName(id)`。
- 后台任务：`@/stores/jobs` -> `useJobsStore()`，`jobs.run(title, () => post(...))` 启动 job 并显示全局进度弹窗；若接口返回 `{job_id}` 会自动轮询 `/api/jobs/{id}` 并在完成后 resolve 最终 job（job.result 为结果）。启动接口返回非 job 时直接返回结果。页面按钮 loading 可用 try/finally。
- 共享组件：`components/PageHeader.vue`（props title/sub，默认插槽放操作按钮）、`CompanySelect.vue`（v-model number，allowAll，width）、`DeadlineSeal.vue`（deadline）、`LevelTag.vue`（level、by）。图标用 `@element-plus/icons-vue`。
- 样式：`styles/theme.css` 已引入（main.ts），提供全局 token 与类：`.page-card, .page-head, .toolbar, .spacer, .section-title, .hint, .kpi-grid, .kpi-card (.v/.k/.s), .grid-2, .grid-2-wide, .stack, .step-grid, .step-card, .notice-row, .notice-title, .notice-meta, .score-num, .seal(.mid/.far/.over/.unk/.sm), .level-tag, .muted, .small, .mono, .flex, .flex-between, .grow, .mt, .mt-16, .mb, .mb-16, .empty-box`。Element Plus 已按天工 token 改主题（主色 #006FF7，页面 #F7F9FF，表头 #F7F8FA，选中 #EAF1FD）。页面优先复用这些类，不要写深色卡片、渐变、大圆角或重阴影。

## 设计规范（tiangong-admin-ui，必须遵守）
- 浅色界面，白底内容卡片（`page-card` 12px 圆角，内边距 16px），页面背景 #F7F9FF。控件默认高度 32px，圆角 4px。标题字重 500。
- 所有列表的「详情 / 编辑」动作必须 `router.push` 到独立路由页面，**禁止**用 dialog / drawer / popover / 展开行来做记录详情或编辑。确认操作、短输入、切换状态可以用 `ElMessageBox` / 小 dialog。
- 每个列表页顶部用 `PageHeader`：左侧标题+副标题，右侧主操作（只放一个主按钮 + 次要按钮）；筛选工具条放 `toolbar`。表格用 `el-table`，列多时横向滚动；分页用 `el-pagination`（如接口支持）。空态用 `el-empty` 或 `.empty-box`。
- 操作按钮根据权限隐藏（见下）。删除等破坏性操作用 `ElMessageBox.confirm` 二次确认。
- 不要引入新依赖。不要修改 `package.json / vite.config.ts / main.ts / router / stores / components 既有文件`。需要新增仅限分配给你的页面文件。
- 路由已固定（见 `src/router/index.ts`）：请用 `useRoute()` 读取 `route.params.id` 等，用 `useRouter()` 跳转。项目详情子页需在顶部提供项目内页签导航：概览与节点 `/projects/:id`、招标文件与清单 `/projects/:id/tender`、标书编写 `/projects/:id/bid`、合规体检 `/projects/:id/check`、审核与投递 `/projects/:id/submit`（可用 `el-tabs` + router.push，active 同步当前路由）。
- 页面代码要可 `vue-tsc --noEmit` 通过：弹窗/接口数据可用 `any`，但模板里访问可能为 null 的属性要加 `?.` 或 v-if；不要留下未定义变量。

## 权限（与原后端 require 一致；admin 自动拥有全部权限）
- 企业主体 companies：GET 登录即可；POST `manager,sales`；PUT `manager,sales,writer`；DELETE `admin`。
- 资料库 library：GET 登录即可；新增/编辑/导入/删除 `manager,sales,writer`。
- 订阅规则 subscriptions：GET/preview 登录即可；新增/编辑/删除/rematch `manager,sales`。
- 平台账号 platform_accounts：GET 登录即可；新增/编辑/删除 `manager,sales`。
- 标讯 notices：全部登录即可（含导入、抓详情、AI 摘要、rematch、matches 状态切换、AI 复核）——但仍保持非 admin 视图功能完整。
- 采集来源 sources：GET/crawl runs 登录即可；新增/编辑/删除/test `admin`；run / run_all / crawl 按钮 `admin,manager,sales`。
- 投标项目 projects：GET/POST? POST `/api/projects` 为 `manager,sales,writer`；GET/编辑/状态/审核/投递/结果/下载附件 登录即可；DELETE `admin,manager`。标书 `POST /api/projects/{pid}/bid_doc` 为 `manager,sales,writer`；`rebuild` 为 `manager,writer`；改报价 `manager,sales,writer,finance`；其余章节/生成/导出登录即可。
- 系统设置全部 `admin`（只有 admin 菜单可见；页面内再兜底）。

## 旧版地址兼容
- 旧的 `#/xxx` 已在入口转换。设置旧 tab 已重定向到 `/settings/llm|crawl|notify|users|audit`；项目旧 `?tab=overview|tender|doc|check|submit` 重定向到对应子路由；旧 `/settings?tab=users` 等也已处理。
- 通知、项目里保存的 `link` 可能是旧格式 `#/projects/1` 或 `#/notices/2`：跳转前用 `String(link).replace(/^#/, '')` 再用 `router.push`。

## 后端 API 响应约定
- 错误统一 `{detail: "中文错误信息"}`，HTTP 封装已自动弹 ElMessage（可传 `{quiet:true}` 静默）。
- 列表接口多数直接返回数组；分页/包装接口请以原 `app/routers/*.py` 与 `static/js/page-*.js` 为准。Java 后端尽量保持旧字段名与 0/1 标志。
- 新增的 Java 后端：`controller/CoreController.java`（companies/files/library/subscriptions/platform_accounts）、`SystemController.java`（settings/stats/notifications/jobs/audit/digest）、`AuthController.java`、`UserController.java`；标讯与项目控制器按原 Python 行为移植，字段同旧版。

## 完成要求
- 每个页面要做到原页面 100% 功能还原：所有按钮、字段、表格列、筛选、排序、批量操作、导出、轮询、确认弹窗都要有；不要遗漏原页面中的小功能（例如复制、示例、模板下载、导入、AI 复核等）。
- 完成后自查：无 TS 语法错误、模板引用的变量都已定义、无未使用的 import 导致 vue-tsc 报错（如 tsconfig 严格）。不要运行 npm install / npm run build（lead 统一构建）。
- 回报：创建的文件列表、每个页面对应的旧功能覆盖情况、你发现但未实现的任何点（必须如实列出）。
