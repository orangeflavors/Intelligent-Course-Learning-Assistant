# 知课 ICLA · 面向课程学习的智能回答与知识检索系统

**Intelligent Course Learning Assistant** · 首期 P0 完整可运行实现

知课面向正在复习课程的学生和负责维护讲义的教师：在已发布的课程资料范围内做**混合检索**，围绕资料进行**有引用、可核验的 RAG 问答**，点开引用即可回到**版本、位置与相邻上下文**；教师可以上传资料、核对解析结果、确认发布、换版、撤回与恢复，并管理邀请码、成员、任务与课程审计。

本仓库严格以 `docs/requirements/需求规格说明书.md`、`docs/design/软件设计报告.md`、`docs/api/接口文档.md` 与 `docs/api/openapi.json` 为契约基线，交付了 **61 个 `/api/v1` 端点**、设计 7.2 页面地图的完整前端、23 张业务表、演示课程与资料、自动化冒烟测试与可执行的成品 JAR。实现取舍与设计差异集中列在[第 10 节](#10-实现边界与设计差异)。

> 回答由 AI 依据课程资料生成，不构成教师正式答复或成绩认定。请核对引用原文。

---

## 1. 快速开始（零依赖成品）

成品只需要 **Java 21+**，不需要 Node、Maven、MySQL、Redis、Qdrant 或联网。首次启动会自动载入演示课程、资料与问答。

### Windows

双击根目录的 **`启动知课.cmd`**，保持终端窗口开启；打开 <http://127.0.0.1:8090/>。按 `Ctrl+C` 停止。

> `启动知课.cmd` 以 **GBK（ANSI）+ CRLF** 保存并显式 `chcp 936`，以兼容 Windows cmd.exe 对中文批处理的解析；编辑时请保持该编码与换行，不要另存为 UTF-8/LF，否则会出现“'xxx' is not recognized”之类的逐行误解析。

### macOS / Linux

```sh
sh start.sh
# 打开 http://127.0.0.1:8090/
```

### 命令行直接运行

```sh
java -jar release/icla.jar
```

默认监听 `127.0.0.1:8090`，数据保存在当前工作目录的 `./data/`。首次启动时 Flyway 会执行 `V1 schema → V2 reference data → V3 demo seed`，随后即可登录。**没有沿用 8080 默认端口**（常见的本地服务/MySQL 管理端可能占用）；若 8090 也被占用，可切换端口：`ICLA_PORT=8091 java -jar release/icla.jar`。

需要改代码、单独调试或用前端热更新时，不必使用启动脚本，见第 6 节「开发模式：分别启动后端与前端」。

| 演示账号 | 密码 | 角色 | 可体验内容 |
| --- | --- | --- | --- |
| `student` | `Study123!` | 学生 | 选课、检索原文、提问与追问、引用核对、历史回放/改名/删除、邀请码加入课程 |
| `teacher` | `Study123!` | 教师 | 学生全部学习能力 + 建课、知识库、上传/预览/发布/换版/撤回/恢复/删除、邀请码、成员、任务、课程审计 |
| `teacher2` | `Study123!` | 教师 | 负责《人工智能导论》，用于验证教师之间互相隔离 |
| `admin` | `Study123!` | 管理员 | 账号创建/启停/重置密码、课程元数据与启停、平台任务、审计日志、运行状态 |
| `student2` | `Study123!` | 学生 | 仅加入《数据结构》《操作系统》，用于验证学生之间的数据隔离 |

**演示邀请码**：`JK25-QF02-J0V9`（课程《人工智能导论》，`student` 尚未加入）。登录 `student` → “我的课程” → “用邀请码加入课程” → 填入即可。该码仅适用于随包 V3 演示数据。

> 演示账号为共享演示用途，请勿把演示服务暴露到公网，也不要上传真实的个人隐私或未授权资料。生产部署请使用 `mysql` profile 并修改全部默认密码与密钥（见第 11 节）。

---

## 2. 三分钟走查

1. **登录**：打开首页，在“演示账号·一键体验”中选择 **学生**（或手动 `student / Study123!`）。登录页也展示演示账号与安全说明。
2. **知识检索**：进入《计算机网络》→“知识检索” → 输入「TCP 为什么需要三次握手？」→ “检索”。点“查看原文”打开**文本定位视图**（完整片段、版本、位置、前后上下文）；关闭后结果会按原条件重新校验并回到原来的浏览位置。
3. **有据问答**：进入“智能问答” → 选择知识库范围 → 开始新会话 → 输入「TCP 为什么需要三次握手？」。可以看到阶段（检索→生成→引用核验）、流式草稿、终态“有据回答”、来源列表；点正文 `[1]` 打开**引用详情**（版本关系、定位、引文、上下文）。
4. **五类结果**：在《数据库原理》问「实验 85 分、作业 90 分、期末 88 分，总评是多少？」看**有据计算**；“我的总评是多少？”看**需澄清**；“事务的 ACID 特性和 CAP 定理分别是什么？”看**部分有据**；在《软件工程》问「软件工程课程的总评成绩怎么计算？」看**来源冲突**；在《计算机网络》问「火星上有什么水果？」看**证据不足**。`student` 的问答首页已预置这些演示会话。
5. **停止 / 重试 / 历史**：生成中点击“停止生成”，保留未核验草稿（不可点引用），随后可“重试”；历史会话支持游标加载、改名、确认删除；删除后旧链接与引用立即失效。
6. **教师工作台**：退出后一键登录 **教师** → 打开《数据结构》→“教学管理”。在“资料目录”里找到待发布的 **《图算法补充讲义》**（草稿 v1，`PENDING_PUBLISH`）→ “查看草稿” → 核对 ETag 预览与警告 → 勾选确认并“确认发布”；新发起的提问/检索即可使用新版。
   - 也可新建知识库并上传资料（支持 PDF / DOCX / PPTX / TXT / Markdown；≤50 MiB、≤200 页/幻灯片）；上传后在“入库任务”查看解析、向量化、建索引进度，失败可重试；预览页检查解析文本与警告后发布。
   - “成员与邀请”：生成/重置邀请码（**只显示一次**）、查看学生名单、移除学生（下一次请求即失效，进行中的回答停止）。
   - “课程审计”仅显示本课程 `COURSE` 受众元数据。
7. **管理员**：一键登录 **管理员**。查看账号管理（创建教师/管理员、一次性临时密码、停用/恢复、重置密码、详情只读课程关系）、课程治理（元数据与启停）、平台任务（无资料标题）、审计日志（可筛选受众/动作/结果/请求号）、运行状态。
   - 任何 `/courses/...`、`/teacher/...` 或问答/引用链接对管理员均返回 403 或按设计拒绝；管理员不能读取正文或会话。

---

## 3. 功能范围与页面地图

严格限定在需求规格的 **P0** 范围（FR-01～FR-12）；P1/P2（反馈、收藏、批量上传、ECharts 统计、wangEditor、OCR、跨课程检索、移动端适配等）不进入本实现。

### 端点覆盖（61/61）

| 组 | 数量 | 内容 |
| --- | --- | --- |
| A 认证与本人账号 | 6 | 学生注册、登录、刷新轮换、退出、当前账号、改密（含强制改密） |
| B 管理端 | 11 | 账号列表/创建/详情/启停/重置密码；课程元数据/详情/启停；平台审计；平台任务；健康摘要 |
| C 课程、邀请与成员 | 9 | 我的课程、创建/摘要/修改课程、邀请码元数据/生成重置、邀请码加入、学生名单/移除 |
| D 知识库 | 4 | 列表、创建、修改、删除空库 |
| E 资料/版本/发布/任务/课程审计 | 17 | 资料目录/详情/重命名；新建资料上传；修订版上传；版本列表/详情/预览 ETag/条件发布/重试/删除；撤回/恢复/永久删除；任务列表/详情；课程审计 |
| F 检索与来源 | 2 | 混合检索（筛选、分页、降级、空结果、100 条上限）；当前生效来源原文 |
| G 问答与引用 | 12 | 会话创建/列表/详情/改名/删除；轮次列表/提问；尝试详情/SSE/停止/重试；引用详情 |

接口契约细节见 [接口文档](docs/api/接口文档.md) 与 [openapi.json](docs/api/openapi.json)。实现中的字段级差异与取舍见第 10 节。

### 页面地图（设计 7.2）

| 路由 | 页面 | 角色 |
| --- | --- | --- |
| `/login`、`/register` | 登录、注册学生账号（含演示账号一键体验） | 访客 |
| `/courses` | 我的课程（课程卡片、创建课程、邀请码加入、演示流程卡） | 学生 / 教师 |
| `/courses/:courseId` | 课程空间（课程摘要、已发布资料目录、知识库筛选、最近会话、学习/工作台入口） | 本课成员 |
| `/courses/:courseId/search` | 知识检索（筛选、结果高亮、分页、来源原文抽屉、返回重校验） | 本课成员 |
| `/courses/:courseId/qa` | 问答首页（范围选择+新建会话、历史会话、建议问题） | 本课成员 |
| `/courses/:courseId/qa/:sessionId` | 会话回放与追问（SSE、阶段、草稿、停止、重试、五类结果、引用抽屉、改名/删除） | 会话所有者 |
| `/teacher/courses/:courseId/materials` | 教学管理（知识库 / 资料目录 / 成员与邀请；上传、预览发布入口、版本历史、撤回恢复、删除） | 本课教师 |
| `/teacher/versions/:versionId/preview` | 预览与发布（警告确认、ETag/If-Match 发布、分页片段、阻塞原因） | 本课教师 |
| `/teacher/courses/:courseId/tasks` | 入库任务（进度、阶段、详情、失败重试） | 本课教师 |
| `/teacher/courses/:courseId/audit` | 课程审计（本课 COURSE 受众） | 本课教师 |
| `/admin/users`、`/admin/courses`、`/admin/tasks`、`/admin/audit`、`/admin/system` | 管理控制台（账号/课程治理/平台任务/审计/运行状态） | 管理员 |
| `/account/password` | 修改密码（强制改密时唯一业务页） | 已登录 |
| `/403`、`/404`、兜底 | 安全错误页 | 任意 |

桌面优先（首期 P0 不承诺移动端）；页面在 980px 以下提供可用的折叠导航与单列布局。无外部 CDN、无字体下载、无外链图片。

---

## 4. 技术架构

```
frontend/   Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Axios + SCSS + lucide-vue-next
backend/    Java 21 + Spring Boot 3.5.15 + Spring MVC + Spring JDBC + Flyway + H2/MySQL 8
            + Argon2id（spring-security-crypto + BouncyCastle）+ RS256 JWT（jjwt 0.12.6）
            + PDFBox 3.0.7 + 自研 OOXML/TXT/Markdown 解析与分段
database/   MySQL 8 建库建表脚本与数据说明（Flyway 迁移为权威）
demo-data/  7 门演示课程、32 份 Markdown 资料与元数据；extra/ 含可现场上传的编译原理示例
release/    icla.jar（前端静态资源 + 后端 + 依赖的可执行成品）
scripts/    build.ps1 / build.sh、smoke-test.mjs、seed-demo.mjs、export-demo-seed.mjs
docs/       正式需求/设计/接口文档 + implementation/ 实现说明与验证报告
```

后端按业务域分包：`auth`、`admin`、`course`、`content`、`parser`、`search`、`qa`、`ai`、`audit`、`security`、`idempotency`、`bootstrap`。

### 关键实现要点

- **认证**：RS256 JWT，Header 带 `kid`；claims 仅 `iss/aud/sub/sid/av/iat/exp/jti`。访问令牌只存前端内存；刷新令牌为 256-bit 不透明串，只存 SHA-256 摘要，通过 `HttpOnly; SameSite=Strict; Path=/api/v1/auth` Cookie 轮换；30 秒宽限内重放 409 `REFRESH_RACE`，超宽限撤销会话族。密码使用 Argon2id，改密/停用/重置会使 `auth_version++` 并撤销全部会话。每请求回源校验会话、账号状态与 `auth_version`；管理员与内容边界在过滤器与业务两层校验。
- **资料入库**：TXT/MD、PDF（文本层，PDFBox）、DOCX/PPTX（OOXML ZIP 解析，禁 XXE）；真实格式/大小/加密/页数/空文件校验；按标题、页、段落、行号与幻灯片定位分段；异步入库任务阶段 `QUEUED→PARSING→EMBEDDING→INDEXING→DONE`；版本状态机 `PENDING→PROCESSING→PENDING_PUBLISH→PUBLISHED→SUPERSEDED`（失败/取消/软删分支）。失败任务可重试同一版本，不污染生效版本。
- **发布与版本**：预览 ETag 按接口文档公式计算（`sha256("ICLA-PREVIEW-V1|versionId|contentDigest|previewRevision|warningsDigest|effectiveVersionId|materialStatus")` 前 32 位，`"pv1-…"`）；E9 在资料行锁内重算并比对 `If-Match`；并发只有一个成功，另一个 `STALE_PREVIEW`；旧生效版本 `SUPERSEDED`，新版本 `PUBLISHED`；警告须确认。撤回保留版本与片段，恢复只恢复原生效版本；删除立即阻断并脱敏引用。
- **检索**：当前生效版本范围内，中文/英文分词 → 确定性 1024 维哈希向量余弦 + BM25 关键词两路 → RRF(k=60) 融合 → 内容指纹去重 → MySQL 回验 → 稳定排序 → 截断前 100 条 → 分页。片段 ≤240 码点，高亮按 Unicode 码点区间；来源原文带前后相邻片段。已实现 `degraded`/`notice` 组合、空结果/越页/上限提示，检索故障绝不伪装为空结果。
- **RAG 问答**：会话固定知识库范围；每轮捕获生效版本快照（重试复用）；查询规划（追问使用可见历史）；检索取证；本地确定性学习引擎做**五类结果**判定、抽取式生成、计算题解、冲突并列、缺证/澄清模板；`CitationValidator` 做引用标记、引用来源、结果类型门槛等结构校验；通过后同事务写入答案、引用快照、检索记录与唯一终态事件。新版本发布不改变旧快照，旧引用标 `HISTORICAL`；来源撤回/删除使回答整体 `HIDDEN`；`G12` 对撤回/删除返回 410。
- **流式与并发**：事件持久化 `qa_attempt_event`（seq 连续），SSE 只做重放/推送（先重放后轮询），`afterSeq`/`Last-Event-ID`、`stream.reset`、15s 心跳；停止/完成/撤权用行锁与条件更新竞争唯一终态；迟到写入被拒绝。停止保留未核验草稿；失败不返回草稿；重试不复制问题。
- **幂等**：DB 记录 `(actor, scope, key)` 与规范化请求指纹（含路径、query、解析后的 body、If-Match、确认头、multipart 文件摘要）；仅 2xx 保存脱敏快照；201 重放变 200、204 重放 204；一次性 `temporaryPassword` 与邀请码 `code` 不进入快照。纯删除的 204 重放不解析已删除资源。重放前复核当前权限。
- **隐私与审计**：审计与日志无正文/问题/回答/密码/令牌/邀请码明文；管理员仅元数据；教师不能读取学生会话；学生只能读已发布生效资料；非成员/跨课/非所有者统一 404 防枚举；`X-Request-Id` 贯穿。
- **UI**：以知课参考项目的紫白学习空间气质为灵感，自建设计系统（SCSS tokens + 组件 + 页面）；签名式 `CourseIcon` 区分课程；内容采用“先检索、再提问、核对引用”的视觉动线；全部页面含加载骨架、空状态、错误/重试与权限提示。

---

## 5. 目录结构

```
.
├─ backend/                         Spring Boot 工程（源码、迁移、测试）
│  ├─ src/main/java/cn/icla/        auth/admin/course/content/parser/search/qa/ai/... 
│  ├─ src/main/resources/
│  │  ├─ application.yml            本地 H2 配置（默认 profile）
│  │  ├─ application-mysql.yml      MySQL 生产配置
│  │  └─ db/migration/              V1 23 表、V2 向量空间
│  │  └─ db/demo/V3__demo_seed.sql  演示数据快照（仅本地演示加载）
│  └─ src/test/java/cn/icla/        各模块单元/契约/集成测试
├─ frontend/                        Vue 3 + TS + Vite 前端（页面、组件、stores、API、样式）
├─ database/                        MySQL 建库脚本与说明
├─ demo-data/                       演示课程资料（Markdown）+ meta.json + seed-result.json
├─ release/icla.jar                 可执行成品（内嵌前端）
├─ scripts/                         build.ps1/build.sh、smoke-test.mjs、seed-demo.mjs、export-demo-seed.mjs
├─ docs/                            需求、设计、接口（已有） + implementation/（实现与验证说明）
├─ 启动知课.cmd / start.sh          成品启动脚本
└─ README.md
```

---

## 6. 构建、测试与演示数据

### 开发模式：分别启动后端与前端（不使用启动脚本）

普通运行/演示直接用上面的 `启动知课.cmd`、`start.sh` 或 JAR 即可。要改代码、调试接口或使用前端热更新时，开两个终端分别启动，且都在**仓库根目录**开始。

**准备**：JDK 21+、Maven 3.9+、Node.js 22.12+（推荐 24）与 npm；首次运行需联网下载依赖（前端执行 `npm ci`，后端由 Maven 自动下载）。不需要先手工建库，首次启动仍会自动载入 V3 演示数据。

#### 终端 1：后端（Spring Boot，默认端口 8090）

PowerShell：

```powershell
# 在仓库根目录执行
$env:ICLA_DATA_DIR = (Join-Path (Get-Location) 'data')
mvn -f backend/pom.xml spring-boot:run
```

bash / zsh：

```sh
# 在仓库根目录执行
ICLA_DATA_DIR="$PWD/data" mvn -f backend/pom.xml spring-boot:run
```

- 看到 `Tomcat started on port 8090` 即启动成功；API 根地址为 `http://127.0.0.1:8090/api/v1`。**做前端开发时不要在浏览器打开 8090**，前端地址是下面的 5173。
- 上面把 `ICLA_DATA_DIR` 显式指向仓库根目录的 `data/`，与 `启动知课.cmd` / `start.sh` 共用同一份 H2 数据。**不设置该变量也可以**，但 `mvn` 的进程工作目录是 `backend/`，会另建一份 `backend/data/`（不会自动使用根目录的 `data/`）。
- 不需要先执行 `npm run build`：没有 `frontend/dist` 时 Maven 会跳过前端静态资源，前端由 Vite 直接提供。
- 后端代码改动后一般需重启此终端（`spring-boot:run` 不自动热重载）。
- 若 `mvn` 不在 PATH，把命令中的 `mvn` 换成 Maven 的 `mvn.cmd` / `mvn` 完整路径（与构建脚本 `-Maven` / `MAVEN` 参数一致）。
- 默认端口 8090；要用其他端口可设 `ICLA_PORT`（PowerShell：`$env:ICLA_PORT='8091'`；bash：`ICLA_PORT=8091`）。Vite 代理默认指向 8090，换端口时需同步修改 `frontend/vite.config.ts` 的 `proxy.target` 并重启 Vite。

#### 终端 2：前端（Vite 开发服务器，默认端口 5173）

```sh
cd frontend
npm ci          # 首次安装，或 package-lock.json 变化后；后续可直接 npm run dev
npm run dev
```

看到 `Local: http://127.0.0.1:5173/` 后，用浏览器打开 **http://127.0.0.1:5173/**。Vite 已将 `/api` 代理到 `http://127.0.0.1:8090`（见 `frontend/vite.config.ts`），修改 `frontend/src` 会即时热更新。演示账号（`student` / `teacher` / `admin` 等，密码 `Study123!`）和演示邀请码与成品一致。

- 两个终端都要保持运行；分别按 `Ctrl+C` 停止。
- 如果只想调前端、暂不改后端：终端 1 也可以在仓库根目录直接运行 `java -jar release/icla.jar`（同样监听 8090 并使用根目录 `data/`），再按上面启动 Vite。但这种用法不会加载后端源码改动。

### 构建

需要 JDK 21+、Maven 3.9+、Node.js 22.12+（推荐 24）与 npm，以及可用网络（首次安装依赖）。前端依赖也可从 npm 镜像安装。

```powershell
# Windows（脚本会自动寻找 Maven / JDK）
.\scripts\build.ps1
# 本机若 Maven 不在 PATH 且使用自定义 settings（换成你的 Maven 与 settings.xml 路径）：
.\scripts\build.ps1 -Maven 'C:\path\to\mvn.cmd' -MavenSettings 'C:\path\to\settings.xml'
```

```sh
sh scripts/build.sh
# 或：MAVEN=/path/to/mvn MAVEN_SETTINGS=/path/to/settings.xml sh scripts/build.sh
```

构建流程：`frontend/npm run build`（`vue-tsc --noEmit && vite build`）→ Maven 将 `frontend/dist` 打入 JAR 的 `static/` → `backend/target/icla.jar` 复制为 `release/icla.jar`。

### 自动化验证

```sh
# 后端测试（独立 H2 内存库；不会碰演示数据）
cd backend && mvn test

# 端到端 HTTP + SSE 冒烟（先启动演示实例）
node scripts/smoke-test.mjs
# 自定义地址：ICLA_BASE_URL=http://127.0.0.1:8090 node scripts/smoke-test.mjs

# 可选：前端类型检查（build 已含）
cd frontend && npm run typecheck
```

`scripts/smoke-test.mjs` 覆盖：登录/刷新轮换/宽限/登出撤销、角色边界与防枚举、检索/高亮/来源/无效筛选、临时知识库+上传 TXT→解析→预览 ETag→缺失/陈旧 ETag 拒绝→发布→检索→撤回/恢复→删除、草稿隔离、SSE 顺序/终态/重放/`ALREADY_TERMINAL`、引用详情、教师/管理员/其他学生拒绝、改名/删除及重放、管理端健康/审计/任务字段边界、非空知识库删除拒绝等。每次运行使用唯一标记，自动清理会话、临时资料与知识库。

**本次交付实测结果**：后端 `mvn test` **189 / 189** 通过（25 个测试类，0 失败、0 错误、0 跳过，H2 独立内存库）；在全新数据目录首次启动成品 JAR 时 Flyway V1–V3 全部成功，32 份资料、7 个演示问答会话直接可用；`node scripts/smoke-test.mjs` **131 / 131** 项断言通过；真实浏览器（Edge headless）主链路 **37 / 37** 项检查通过，留存 22 张截图（[docs/screenshots](docs/screenshots/)）；前端 `vue-tsc --noEmit` 与 `vite build` 通过。

### 重新生成演示数据

`release/icla.jar` 首次启动依赖 Flyway 的 `V3__demo_seed.sql`，无需运行脚本。若修改了演示资料或要迁移到 MySQL：

```sh
# 1) 启动一个干净的后端（本地 H2 可删除 data/ 后重启；MySQL 用新库 + mysql profile）
#    重新灌种子会连续上传 32 份资料，请把上传限流临时放宽到 100/小时（正常演示默认 20/小时）：
#    PowerShell: $env:ICLA_UPLOAD_LIMIT_PER_HOUR='100'   sh: ICLA_UPLOAD_LIMIT_PER_HOUR=100
# 2) 运行种子脚本，通过真实 API 创建账号/课程/资料/发布/问答
node scripts/seed-demo.mjs
# 3)（可选）重新生成 V3 演示快照：停止后端，然后导出 H2 数据
node scripts/export-demo-seed.mjs
```

`seed-demo.mjs` 会把实际生成的邀请码与问答结果写入 `demo-data/seed-result.json`；如重新生成演示数据，请把新的《人工智能导论》邀请码同步到 `frontend/src/pages/CoursesPage.vue` 的演示提示与 README。

---

## 7. 演示数据

| 课程 | 教师 | 知识库/资料 | 说明 |
| --- | --- | --- | --- |
| 数据结构 | teacher | 课程讲义 4 份；考核与复习 1 份草稿 | 《图算法补充讲义》为待发布草稿，用于教师预览发布走查 |
| 操作系统 | teacher | 课程讲义 4 份 | 进程/线程、调度、死锁、虚拟内存 |
| 计算机网络 | teacher | 课程讲义 5 份 | TCP 三次握手、可靠传输、DNS、HTTP/HTTPS 等 |
| 数据库原理 | teacher | 课程讲义 4 份；考核与复习 2 份 | 《课程考核办法》含总评/过程考核公式，用于计算题与澄清 |
| 软件工程 | teacher | 课程讲义 4 份；考核与复习 2 份 | 《课程考核办法（2025 秋季）》与《实验教学补充说明》权重冲突 |
| 高等数学 | teacher | 课程讲义 4 份 | 极限、导数、积分 |
| 人工智能导论 | teacher2 | 课程导论 2 份 | `student` 未加入；使用邀请码 `JK25-QF02-J0V9` 体验 C7 |

- 学生成员：`student` 加入前 6 门；`student2` 仅加入数据结构、操作系统。
- `student` 预置 7 个问答会话，覆盖 `GROUNDED`（TCP / 快速排序 / 计算题）、`PARTIALLY_GROUNDED`、`CONFLICTING_SOURCES`、`NEEDS_CLARIFICATION`、`INSUFFICIENT_EVIDENCE`。
- 演示资料为课程学习用途的原创合成内容（其中 6 门课程基础讲义来自随仓库的参考项目素材并转为 Markdown，考核与冲突文档、AI 课程资料为本项目新编）。所有示例账号、问题、成绩均为合成演示数据。

---

## 8. 配置项（环境变量）

| 变量 | 默认值 | 说明 |
| --- | --- | --- |
| `ICLA_PORT` | `8090` | 监听端口（故意避开易冲突的 8080；冲突时改这里） |
| `ICLA_BIND` | `127.0.0.1` | 绑定地址；生产经 Nginx 反代时按部署设为内网地址 |
| `ICLA_DATA_DIR` | `./data` | H2 数据、JWT 密钥与上传文件根目录 |
| `ICLA_UPLOAD_LIMIT_PER_HOUR` | `20` | E2/E6 每用户每小时上传次数；`seed-demo.mjs` 一次灌注 32 份资料，重灌时请临时设为 `100` |
| `ICLA_COOKIE_SECURE` | `false`（本地）/ `true`（mysql profile） | 刷新 Cookie 的 `Secure` 属性；生产 HTTPS 必为 true |
| `ICLA_ALLOWED_ORIGINS` | `http://localhost:5173,...:8090` | A2/A3/A4 的 Origin 白名单（逗号分隔）；同源请求自动允许 |
| `ICLA_HMAC_SECRET` | 开发默认值 | 邀请码 HMAC 密钥；生产必须覆盖为强随机值 |
| `ICLA_ADMIN_PASSWORD` | 空 | 首次启动空库时创建 `admin` 的密码（mysql profile / 关闭演示时必填；8–64 位且含字母数字） |
| `ICLA_DEMO_PASSWORD` | `Study123!` | 仅 `seed-demo.mjs` 使用的演示账号密码 |
| `ICLA_AI_MODE` | `local` | 当前仅内置本地确定性学习引擎；外部模型适配器未接入（见第 10 节） |
| `ICLA_DB_URL` / `ICLA_DB_USER` / `ICLA_DB_PASSWORD` | — | mysql profile 数据源 |
| `ICLA_SEED_SKIP_QA` | — | `seed-demo.mjs` 设为 `1` 时跳过问答种子 |

`icla.upload.*`、`icla.retrieval.*`、`icla.ai.*` 等阈值在 `application.yml` 中可配置，已通过带 getter/setter 的 `IclaProperties` 完成绑定（如 `icla.retrieval.dense-min-similarity`、`icla.upload.max-bytes`）。

---

## 9. 主要接口约定速览

- 前缀 `/api/v1`；成功直接返回对象或 `Page<T>`，无包装层；错误统一 `{requestId, code, message, details?, retryable}`；所有响应带 `X-Request-Id`。
- 认证：`Authorization: Bearer`；刷新 Cookie 命名 `icla_refresh`（Path `/api/v1/auth`）。A2/A3/A4 必须同源 `Origin`；无 `Access-Control-Allow-Origin: *`。
- 幂等：B2/B4/B5/B8、C2/C4/C6/C7/C9、D2/D3/D4、E2/E4/E6/E9–E14、G1/G5/G6/G7/G11 需 `Idempotency-Key`；G10 可选。缺失/非法 400；同键不同指纹 409；成功结果可重放并带 `Idempotency-Replayed: true`。
- 条件发布：E9 必须带 E8 返回的强 ETag `If-Match`；缺失/格式非法 400 `VALIDATION_FAILED`；不匹配 409 `STALE_PREVIEW`。
- 删除确认：C9/D4/E11/E14/G6 需 `X-Confirm-Resource` 等于路径目标；缺失/不等 400 `CONFIRMATION_REQUIRED`。
- SSE：`GET /api/v1/qa/attempts/{id}/stream?afterSeq=`，Bearer 头；事件类型 `attempt.accepted, stage.changed, answer.delta, sources.provisional, attempt.completed, attempt.stopped, attempt.failed, stream.reset`。
- 管理员：`/admin/**` 仅 ADMIN；管理员访问 `/courses/**`、`/teacher/**`、`/qa/**`、`/citations/**` 等 403；唯一例外是 `GET /tasks/{id}` 的元数据视图。
- 字段级说明以 `docs/api/接口文档.md` 为准；`openapi.json` 为机器可读索引。

更细的事务、锁序、状态机与安全设计见 `docs/design/软件设计报告.md` 与 `docs/implementation/实现说明.md`。

---

## 10. 实现边界与设计差异

本项目以“**接口/行为契约严格对齐 + 单机零依赖可运行**”为首要目标。正式设计中的生产基础设施在本机无法作为强依赖交付，因此采用等价语义的本地实现，并保留可替换边界。以下是需要评审知晓的差异（不改变权限、发布、引用与数据最小化语义）：

| 设计基线 | 本交付实现 | 影响/后续替换点 |
| --- | --- | --- |
| MySQL 8 为唯一事实源，Flyway 迁移 | **H2 文件库（MODE=MySQL）为本地默认**；`mysql` profile 直接切换 MySQL 8；同一 V1 迁移在 H2/MySQL 可运行；MySQL 脚本见 database/ | 本地零依赖；生产必须使用 mysql profile，H2 不作为多实例/高可用方案 |
| MyBatis-Plus | 使用 Spring JDBC + 参数化 SQL、事务模板与显式行锁 | 行为/事务边界按设计；未引入 ORM 注解层。测试覆盖行锁发布/幂等并发 |
| Redis 7 限流、幂等快路径、SSE 唤醒 | 幂等/SSE 完全走数据库；限流按设计允许的**进程内回退**实现（滑动窗口、同阈值、Retry-After） | 单实例有效；多实例部署需换 Redis 实现，设计已允许回退并告警 |
| Qdrant 1.x 向量库 | 进程内确定性 **1024 维哈希向量** + 余弦相似度；`embedding_space`/`index_build_id` 与一致性校验保留 | 无需 Qdrant 即可离线运行；语义召回能力有限，生产应按 `RetrievalPort`/`EmbeddingService` 替换 BGE-M3 + Qdrant |
| BGE-M3 Embedding + Qwen3 生成/分析/核验 + Spring AI | **本地确定性学习引擎**：证据分析五类结果、抽取式生成、输入/步骤/结果计算、权重冲突检测、引用结构校验；无外部模型调用 | 默认离线可复现、结果可核验；不等价于真实 LLM 的开放问答能力。生产接入外部模型时须保留快照/证据/核验门槛，当前未实现 Spring AI 适配器 |
| Apache Tika/POI + LibreOffice 页数、DOCX 稳定页数 | PDFBox + 自研 OOXML/TXT/MD 解析；PDF/PPTX 页数上限已实现；DOCX 以大小/字符/段落资源保护，不依赖 LibreOffice | 无 OCR、无原版面；不满足 DOCX“经 LibreOffice 统计 200 页”这一实现细节；PDF 扫描件判为无可提取文本 |
| Nginx 同源 HTTPS、Secure Cookie、CSP | Spring Boot 内嵌前端同源提供；本地 HTTP 下 `Secure=false`；生产 mysql profile 默认 `Secure=true`，由反代终止 TLS；已设 `nosniff`/`X-Frame-Options`/`Referrer-Policy` 等响应头 | 本地演示不启 HTTPS；公网部署必须按第 11 节加 TLS 与 Origin/密钥配置 |
| 24 小时延迟清理、备份 30 天、审计 180 天 | 删除立即阻断并按本地模式立即清理派生数据（写入 `purge_job` 记录）；不做定时 24h/180d 作业与备份恢复演练 | 数据可验证已阻断与删除；长期留存/备份流程需运维侧按设计落地 |
| P1/P2：反馈、收藏、批量上传、统计看板、OCR、跨课程等 | 不实现，导航与接口均无入口 | 按需求范围控制 |
| 文档管理、删除版本软删保留版本号、数据字典细节 | 实现 23 张业务表 + Flyway；增加少量内部列（`response_headers_json`、`qa_attempt.missing_points_json/clarification`、`version_chunk.locator_label` 等）；时间列用 UTC ISO 字符串，布尔用 INT | 对外 API 字段/格式不变；详见 `database/README.md` 的列级差异说明 |

**没有省略的 P0 关键安全/一致性能力**：角色与成员实时回源、防枚举、管理员无正文权、教师不读学生会话、邀请码一次性明文/HMAC 摘要、一次性临时密码、ETag 条件发布与并发唯一成功、警告确认、版本快照/历史引用、撤回/删除动态隐藏与引用 410、SSE 唯一终态/停止/重试/重放、幂等重放与脱敏、审计无正文、CSRF/Origin 校验、强制改密、登录失败限流、`X-Request-Id` 贯穿、Append-only 审计与只读边界。

---

## 11. 生产部署建议（MySQL profile）

1. 准备 MySQL 8 数据库与独立账号（`database/README.md` 有 SQL）。
2. 由 Nginx 终止 HTTPS，同源提供前端（也可直接由 JAR 内嵌静态资源提供）并反代 `/api/v1`；SSE 路径关闭缓冲（`proxy_buffering off`）。
3. 设置 `ICLA_DB_URL`、`ICLA_DB_USER`、`ICLA_DB_PASSWORD`、`ICLA_ADMIN_PASSWORD`、`ICLA_COOKIE_SECURE=true`、`ICLA_ALLOWED_ORIGINS=https://<host>`、`ICLA_HMAC_SECRET=<强随机>`。
4. 启动：`java -jar release/icla.jar --spring.profiles.active=mysql`。
5. 空库首次启动创建 `admin`；登录后立即在管理端创建教师账号（一次性临时密码），教师首次登录必须改密；管理员自身可在“修改密码”中更新。
6. 关闭演示：mysql profile 已将 `icla.demo.enabled=false`，且不加载 `db/demo` 演示迁移。`release/icla.jar` 的 `db/demo` 文件仍存在但不会被执行。
7. 生产环境请按设计报告补齐：外部 Embedding/LLM、Qdrant/Redis、24h 清理与 180 天审计留存、备份恢复演练、监控告警与 TLS/访问控制。当前成品不宣称这些为目标生产形态。

---

## 12. 验证与交付证据

- 前端类型检查与构建：`vue-tsc --noEmit`、`vite build`（见构建日志）。
- 后端测试：`mvn test`（报告见 `backend/target/surefire-reports/`）；覆盖认证、管理端、课程/成员/知识库、上传/解析/预览发布/撤回删除、检索/高亮、问答/SSE/StudyEngine、幂等/并发/边界。
- 自动冒烟：`node scripts/smoke-test.mjs`（**131 / 131** 通过；在首次启动的 V3 演示实例上运行）。
- 浏览器走查：`node frontend/scripts/browser-e2e.mjs`（**37 / 37** 通过，22 张截图，需本机 Edge；演示实例先启动在 `ICLA_BASE_URL`）。脚本会走查“预览→确认发布”草稿，因此请只对临时演示实例运行。
- 详细实现说明、验收对照、已修复问题与残余风险见 `docs/implementation/实现说明.md` 与 `docs/implementation/测试与验收报告.md`。
- 设计文档（正式输入）：[需求规格说明书](docs/requirements/需求规格说明书.md)、[软件设计报告](docs/design/软件设计报告.md)、[接口文档](docs/api/接口文档.md)、[OpenAPI](docs/api/openapi.json)。

---

## 13. 已知问题与后续建议

- 本地确定性引擎适合演示与契约验证，不宣称真实课程问答的语义泛化能力；生产需接入经校准的 Embedding/LLM，并保持核验硬门槛。
- 未实现 DOCX 的 LibreOffice 页数校验、OCR、原版面渲染与文件下载（设计明确 P0 不做原文件下载/OCR）。
- 多实例部署前必须将限流/唤醒/向量索引替换为 Redis/Qdrant 等共享设施；本地单节点实现不适用于集群。
- 尚未实现定时留存清理、备份恢复、完整监控指标；这些是运行保障工作包，不属于本可运行参考实现。
- 若重新运行 `seed-demo.mjs`，请同步新的演示邀请码与 `demo-data/seed-result.json`，并重新导出 V3；随包 V3 演示快照固定为本次交付状态。
