# 数据库说明

ICLA 使用 **23 张业务表**（另含 Flyway 的 `flyway_schema_history`）。所有结构由 Flyway 版本化迁移维护，应用启动时自动执行。

| 文件 | 用途 |
| --- | --- |
| `backend/src/main/resources/db/migration/V1__schema.sql` | 23 张表的建表/索引/唯一约束（H2 `MODE=MySQL` 与 MySQL 8 共用） |
| `backend/src/main/resources/db/migration/V2__reference_data.sql` | 内置 `local-hash-1024` 向量空间登记 |
| `backend/src/main/resources/db/demo/V3__demo_seed.sql` | 由真实 API 流程生成的演示数据快照（仅 H2 本地/演示模式加载） |
| `database/icla-mysql.sql` | 与 V1 + V2 等价的 MySQL 手工建库脚本（不含演示数据） |

## 本地模式（默认，零依赖）

- H2 文件库：`./data/icla.mv.db`，URL 为 `jdbc:h2:file:${ICLA_DATA_DIR}/icla;MODE=MySQL;...`。
- 首次启动执行 V1 → V2 → V3，自动得到演示账号、7 门课程、知识库、已发布资料、1 份待发布草稿与 7 个演示问答会话。
- 无需安装 MySQL / Redis / Qdrant，也无需联网。

## MySQL 8 部署模式

1. 创建数据库与独立账号（不要使用 root）：

   ```sql
   CREATE DATABASE icla DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
   CREATE USER 'icla'@'%' IDENTIFIED BY '替换为强密码';
   GRANT ALL PRIVILEGES ON icla.* TO 'icla'@'%';
   FLUSH PRIVILEGES;
   ```

2. 设置环境变量并启动：

   ```powershell
   $env:ICLA_DB_URL = 'jdbc:mysql://127.0.0.1:3306/icla?useUnicode=true&characterEncoding=UTF-8&serverTimezone=UTC&useSSL=false&allowPublicKeyRetrieval=true'
   $env:ICLA_DB_USER = 'icla'
   $env:ICLA_DB_PASSWORD = '替换为强密码'
   $env:ICLA_ADMIN_PASSWORD = '首次管理员强密码（8–64 位，含字母与数字）'
   $env:ICLA_COOKIE_SECURE = 'true'   # 生产必须经 HTTPS/Nginx 访问
   $env:ICLA_ALLOWED_ORIGINS = 'https://icla.example.edu'
   $env:ICLA_HMAC_SECRET = '至少 32 字节的随机密钥'
   java -jar release/icla.jar --spring.profiles.active=mysql
   ```

   - `mysql` profile 只执行 `db/migration`（V1 + V2），**不会**载入 V3 演示数据。
   - 空库启动时由 `BootstrapAdminRunner` 创建 `admin` 账号（密码来自 `ICLA_ADMIN_PASSWORD`，Argon2id 存储，不写日志）。如未设置该变量，启动会明确报错，避免创建弱口令管理员。
   - 需要演示内容时，可在空库启动后运行 `node scripts/seed-demo.mjs`（通过真实 API 写入；管理员密码取 `ICLA_ADMIN_PASSWORD`，其余演示账号密码取 `ICLA_DEMO_PASSWORD`），或由教师在工作台创建课程与资料。

3. 演示/生产边界：
   - 生产环境请保持 `mysql` profile，它会将 `icla.demo.enabled` 置为 false，且不执行演示种子。
   - 演示邀请码（UI 中“演示环境提示”）只对随包 V3 演示数据有效；MySQL 手工种子生成的邀请码以 `demo-data/seed-result.json` 为准。
   - 备份建议：每日全量 + binlog；备份恢复后先重放删除/撤回记录并吊销恢复点前会话（P0 运维建议，见设计报告 4.7/10.5）。

## 表清单（23）

**身份与访问**：`app_user`、`auth_session`、`auth_refresh_token`、`audit_event`

**课程与内容**：`course`、`course_invite`、`course_member`、`knowledge_base`、`material`、`material_version`、`ingest_task`、`version_chunk`、`embedding_space`

**问答与取证**：`qa_session`、`qa_turn`、`qa_snapshot`、`qa_snapshot_version`、`qa_attempt`、`qa_attempt_event`、`qa_citation`、`qa_retrieval_record`

**支撑表**：`idempotency_record`、`purge_job`

### 与设计报告的列级差异（实现补充）

为支持本地可运行与确定性存储，P0 实现相对设计报告 4.3 的表字典增加了少量内部列/简化：

- 全部 `*_at` 时间列用 `VARCHAR(24)` 存 UTC ISO-8601 字符串，便于 H2/MySQL 一致排序与序列化；对外 API 时间格式不变。
- 布尔列用 `INT` 0/1；列表/JSON 字段用 `TEXT`。
- `idempotency_record` 增加 `response_headers_json`（保存 `Location` 等响应头，重放时原样返回）；`qa_attempt` 增加 `missing_points_json`、`clarification`（保存终态结果的缺口/澄清点，供 G8 与终态事件使用）；`version_chunk` 增加 `locator_label`，避免每次查询重复计算中文定位标签。
- 本地向量检索不建立独立 Qdrant collection；`version_chunk` 仍保存 `embedding_space_id` 与 `index_build_id`，向量由确定性 1024 维哈希 Embedding 在检索时重算或内存缓存，MySQL 事实源仍是权限/生效版本/引用的唯一权威。
- `audit_event` 不建外键；`purge_job` 保留，用于记录删除清理目标与状态（本地模式立即执行并标记完成）。
- 不实现 P1/P2 能力（反馈、收藏、批量上传、统计看板、OCR、跨课程检索等）。

## 清理与演示重置

- 重置本地演示数据：停止服务，删除 `./data/` 后重新启动，Flyway 会重新应用 V3 演示种子。
- 重置 MySQL 演示/测试环境：`DROP DATABASE icla; CREATE DATABASE icla ...;` 后用 `--spring.profiles.active=mysql` 重启并设置 `ICLA_ADMIN_PASSWORD`。
- 原始上传文件、JWT 签名密钥在 `./data/files/`、`./data/keys/`；删除 `data/` 会同时清理它们。演示种子无需原始文件，因为片段与定位已写入数据库。
