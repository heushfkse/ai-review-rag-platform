# ai-review-rag-platform

企业级**研发知识库 + 智能代码审查**后端（Spring Boot 3 单体应用，无 Docker、无 Spring Cloud）。
把团队规范/历史缺陷案例做成可检索知识库（RAG），再用本地 Ollama 模型对提交的代码做结构化审查，
输出可定位、带规范引用的 issue 列表；全链路具备幂等、状态机、超时补偿、降级与可观测能力。

## 1. 当前运行环境（本机实测）

| 项 | 值 |
| --- | --- |
| 运行端口 | `8082`（接口前缀 `/api`） |
| JDK / 构建 | JDK 21 + Maven 3.9.16 |
| 数据库 | MySQL 8.4 `127.0.0.1:3306`，库 `aireview`（测试库 `aireview_test`） |
| 缓存 | Redis `127.0.0.1:6379`（正式 DB 0 / 测试 DB 1） |
| **当前 embedding provider** | **`ollama`（模型 `nomic-embed-text`，768 维）** |
| **当前生成模型** | **`qwen2.5-coder:1.5b-instruct-q4_0`** |
| 降级兜底 embedding | `hash`（384 维，纯本地确定性，无外部依赖） |

> 说明：`app.embedding.provider=auto` 时启动会探测 `/api/tags`；若没有 `nomic-embed-text`，
> 自动切换到本地 hash 向量并打 WARN 日志（README 表里如显示 `hash` 就是兜底在生效）。
> 知识库建库时会把实际生效的 provider 与维度写进 `tb_kb`，检索时校验维度一致，
> 不一致的 chunk 会被跳过并计数（`aireview.retrieval.dim.mismatch`）。

## 2. 架构

```mermaid
graph TB
    subgraph API["接入层 (Spring MVC)"]
        KC[KbController]
        RC[ReviewController]
        EC[EvalController]
        MC[MetricsController]
        TF[TraceIdFilter + 统一返回/异常]
    end

    subgraph KB["知识库 (RAG 写入侧)"]
        TC[TextCleaner]
        CK[CodeAwareChunker]
        ES[EmbeddingService]
        OP[OllamaEmbeddingProvider]
        HP[HashingEmbeddingProvider]
        VS[(InMemoryVectorStore)]
    end

    subgraph RT["检索侧"]
        HR[HybridRetriever<br/>向量+关键词+RRF]
        RL[(tb_retrieval_log)]
    end

    subgraph RV["审查 (RAG 生成侧)"]
        RS[ReviewService<br/>幂等/缓存/提交]
        EX[reviewExecutor<br/>core4 max8 queue32]
        WK[ReviewWorker<br/>CAS 抢占]
        EN[ReviewEngine]
        SM[TaskStateMachine]
        PB[ReviewPromptBuilder v1/v2]
        LLM[LlmClient → Ollama /api/chat]
        JP[ReviewJsonParser]
        RU[RuleBasedReviewer 兜底]
        MK[SecretMasker]
        CJ[ReviewCompensationJob]
    end

    subgraph INFRA["基础设施"]
        DB[(MySQL 8)]
        RD[(Redis)]
        MT[Micrometer]
    end

    KC --> TC --> CK --> ES
    ES --> OP
    ES --> HP
    ES --> VS
    KC --> HR
    HR --> VS
    HR --> RL
    RC --> RS
    RS --> RD
    RS --> EX --> WK --> EN
    EN --> HR
    EN --> MK --> PB --> LLM --> JP
    JP -.解析失败/超时/不可用.-> RU
    WK --> SM
    CJ --> WK
    CK --> DB
    WK --> DB
    RC --> MT
```

### 2.1 ETL → 检索 → 生成（两阶段）

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant K as KbController
    participant S as DocumentIngestService
    participant V as VectorStore
    participant R as ReviewController
    participant E as ReviewService/Engine
    participant H as HybridRetriever
    participant M as Ollama

    C->>K: POST /api/kb/{id}/documents (name, content)
    K->>S: 清洗 → 分块 → Embedding
    S->>M: POST /api/embeddings (nomic-embed-text)
    M-->>S: 768 维向量
    S->>V: addAll(kbId, records)
    S-->>C: {docId, chunkCount, embeddingProvider, elapsedMs}

    C->>R: POST /api/reviews {code, kbId} + IdempotencyKey
    R->>E: 幂等查询 → Redis 缓存查询 → 落库 PENDING → 提交线程池
    R-->>C: 202 {taskId, state=PENDING, cached=false}
    E->>H: retrieve(code 关键词, topK)
    H->>V: 余弦 topN + 关键词覆盖率 topN
    H-->>E: RRF 融合后的规范片段（含 citation）
    E->>E: SecretMasker 脱敏
    E->>M: POST /api/chat (v2 prompt + 规范片段)
    M-->>E: JSON 文本
    E->>E: ReviewJsonParser 解析（失败重试→规则兜底）
    E->>E: CAS UPDATE state=SUCCESS + 写 citations + 写 Redis 缓存
    C->>R: GET /api/reviews/{taskId}
    R-->>C: {state=SUCCESS, result:{summary,score,issues[],citations[]}}
```

## 3. 分块策略（`kb.chunk`，可配）

| 参数 | 默认值 | 说明 |
| --- | --- | --- |
| `target-size` | 600 | 目标块长度（字符） |
| `overlap` | 80 | 滑窗重叠长度 |
| `max-size` | 1200 | 单块硬上限 |
| `min-size` | 30 | 小于该长度的块直接丢弃 |
| `keyword-top-n` | 12 | 每块预计算关键词数量 |

1. `TextCleaner`：去 BOM、统一换行、清行尾空格、压缩连续空行、Tab→4 空格。
2. **Markdown**：按 `#`~`######` 标题层级切分，维护标题栈生成 `headingPath`（如 `规范 > 命名 > 变量`）。
3. **代码**（.java/.py/.sql 等）：正则识别 `class/interface/enum/record` 与 `public|private|protected ...(...) {`
   方法边界，按「类 > 方法」切块；花括号配平确定块范围；超长方法再降级为滑窗。
4. **超长段落**：按空行段落 → 行 → 硬切生成 ≤ target 的单元，再贪心打包；
   相邻块之间用上一块尾部 `overlap` 字符做重叠。
5. **关键词**：英文标识符（含驼峰拆分）+ 中文 CJK 连续串与二元滑窗，按词频取 topN，落库 `keywords`。

## 4. 混合检索与 RRF

- 向量通道：`余弦相似度` 暴力检索，取 `topK * 4` 候选（维度不一致的 chunk 跳过并计数）。
- 关键词通道：`|query token ∩ chunk.keywords| / |query token|`（覆盖率），取候选 topN。
- 融合（Reciprocal Rank Fusion）：

```text
score(d) = 0.65 / (60 + rank_vec(d)) + 0.35 / (60 + rank_kw(d))
```

- 去重后按 `fusedScore` 降序，过滤 `< min-fused-score`（默认 `0.01`），取 topK；
  结果为空 → `degraded=true`，Prompt 里标注「未检索到规范，按通用最佳实践审查」。
- 每次检索写 `tb_retrieval_log`（query_hash / hit_count / top_score / degraded / latency / chunk_ids）。

> 参数取舍：`0.65/0.35` 让向量语义占主导、关键词负责精确命中（类名、SQL 关键字）；
> `k=60` 是 RRF 的常用阻尼值，弱化单通道排名差异；阈值按 RRF 原始分计算，
> 等价于「至少一个通道排进前 5」，embedding 降级时更容易触发 `degraded`（有意的保守策略）。

## 5. 关键设计取舍

| 主题 | 做法 | 为什么 |
| --- | --- | --- |
| 幂等 | `IdempotencyKey` 唯一键 + 查库复用；并发插入冲突（DuplicateKey）时回查复用 | 客户端重试不产生重复任务，DB 唯一键兜底 |
| 结果缓存 | Redis `review:cache:{codeHash}:{promptVersion}`，命中直接建 SUCCESS 任务（`cached=true`） | 相同代码+相同 Prompt 版本完全可复用，省一次模型调用 |
| 状态机 | `PENDING→RUNNING→SUCCESS/FAILED/TIMEOUT/CANCELLED`，非法流转抛 `ILLEGAL_TRANSITION` | 状态只能单向推进，避免野更新 |
| 并发执行 | `UPDATE ... SET state='RUNNING' WHERE task_id=? AND state='PENDING'` CAS 抢占 | 多线程/多实例都只会有一个执行者 |
| 背压 | core=4 / max=8 / queue=32，拒绝时立即置 `FAILED(BUSY)` | 宁可快速失败也不让队列无限堆积 |
| 超时兜底 | 模型调用 `Future.get(review.timeout-ms)`，超时 `cancel(true)`；补偿任务 10s 扫 `expire_at` | 阻塞线程不泄漏，任务状态一定收敛 |
| 降级 | 解析失败重试（追加「只输出 JSON」）→ 规则兜底(`source=RULE`, `degraded=true`)；Ollama 连不上直接规则兜底 | 主链路失败也能给出可解释结论，而不是 500 |
| 脱敏 | 调用模型前 `SecretMasker` 替换口令/密钥/token/私钥/手机号/身份证，`maskedCount` 入结果 | 敏感信息不出本机进程，也不落日志/结果 JSON |
| Prompt 版本 | `prompts/review-v1.md`（基础）/`review-v2.md`（规范片段+引用要求+few-shot+严格 schema） | 版本可切换、可对比、可缓存 |
| 向量库 | 接口 `VectorStore` + `InMemoryVectorStore`（懒加载 + 暴力余弦） | 可运行的最小向量库；上线换 Milvus/pgvector 只换实现 |

## 6. API

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/kb` | 建知识库 `{name, description}` |
| GET | `/api/kb` | 知识库列表 |
| GET | `/api/kb/{id}` | 知识库详情 |
| POST | `/api/kb/{id}/documents` | 导入文档：JSON `{name, content}` 或 multipart `file`（.md/.txt/.java/.sql 等） |
| GET | `/api/kb/{id}/documents` | 文档列表 |
| DELETE | `/api/kb/documents/{docId}` | 删除文档（同时清向量索引） |
| POST | `/api/kb/{id}/search` | 混合检索 `{query, topK}` |
| POST | `/api/kb/{id}/rebuild-index` | 重建内存向量索引 |
| POST | `/api/reviews` | 提交审查（202），请求头 `IdempotencyKey` 可选 → `{taskId, state, cached}` |
| GET | `/api/reviews/{taskId}` | 任务详情 + issues + citations |
| GET | `/api/reviews/{taskId}/stream` | SSE：先 `state` 事件，再 `result` 事件（30s 心跳 comment） |
| POST | `/api/reviews/{taskId}/cancel` | 取消任务（同时 cancel 进行中的模型调用） |
| GET | `/api/reviews?state=&page=&size=` | 任务分页 |
| POST | `/api/eval/run?mode=retrieval\|full&limit=10` | 跑内置评测集（另可传 `kbId`） |
| GET | `/api/metrics/summary` | 状态分布/缓存命中/降级/延迟/检索耗时 |
| GET | `/actuator/health`、`/swagger-ui.html` | 健康检查、OpenAPI |

统一返回 `{code, message, data, traceId}`，响应头带 `X-Trace-Id`。

## 7. 启动步骤

```powershell
# 0) 建库（应用启动时也会自动执行 sql/schema.sql，全部是 CREATE TABLE IF NOT EXISTS）
C:\laragon\bin\mysql\mysql-8.4.3-winx64\bin\mysql.exe --host=127.0.0.1 --user=root `
  -e "CREATE DATABASE IF NOT EXISTS aireview DEFAULT CHARSET utf8mb4; CREATE DATABASE IF NOT EXISTS aireview_test DEFAULT CHARSET utf8mb4;"

# 1) Ollama（生成模型必需；embedding 模型可选，缺失时自动 hash 兜底）
ollama pull qwen2.5-coder:1.5b-instruct-q4_0
ollama pull nomic-embed-text       # 可选

# 2) Redis 若有口令，用环境变量注入（本机开发实例口令见 application.yml 默认值）
$env:REDIS_PASSWORD = "123456"

# 3) 构建 + 测试 + 启动
mvn -q -DskipTests package
mvn test
java -jar target/ai-review-rag-platform.jar
```

启动后 `app.seed-demo=true` 会自动建「研发规范知识库」并导入
`src/main/resources/eval/kb-seed/*.md`（Java 编码规范 / SQL 安全规范 / 历史缺陷案例）。

## 8. 评测方法

- 评测集：`src/main/resources/eval/golden-set.jsonl`（12 条，字段 `id / kb_doc_titles / query / code / language / expected_issue_types`）。
- `mode=retrieval`：只跑检索，统计 **hitRate@3**（期望文档是否进 top3）与 **MRR**，不调用模型，秒级可复现。
- `mode=full`：额外逐条调模型，统计 **JSON 合法率**与**issue 类型召回**，耗时随模型变长（12 条 × 数秒~1 分钟）。
- 报告同时写入 `eval/reports/eval-<ts>.json`（`.gitignore` 忽略）。

### 实测结果（本机：qwen2.5-coder:1.5b + nomic-embed-text，2026-12-27 重跑）

| 指标 | 实测值 | 说明 |
| --- | --- | --- |
| cases | 12 | `mode=retrieval&limit=12` |
| hitRate@3 | **1.00** | 12/12 命中期望文档 |
| MRR | **1.00** | 命中均排第 1 |
| p95 检索耗时 | **122 ms** | 模型已预热；冷启动首查曾到 1.2s |
| `mode=full`（limit=2） | jsonValidRate **1.0**、issueTypeRecall **0.5** | 12 条全跑约数分钟，可自行补全 |
| 单次审查端到端 | **3.76 s**（模型已加载）/ 57 s（冷启动） | 1.5B 模型 CPU 推理，输出长度影响大 |
| 缓存复跑 | **cached=true，未调用模型** | 同 codeHash + promptVersion；同 IdempotencyKey 返回同一 taskId |
| 真实审查结果 | SQL 注入 HIGH + 5 条规范引用；硬编码口令脱敏 1 处 | 见下方示例 |

> 上表数值来自本机一次真实运行，换机器/换模型会变化。
>
> **指标口径的诚实说明**：当前演示语料只有 3 篇文档（约 6k 字符），12 条评测 query 与文档主题一一对应，
> 所以 hitRate/MRR 已经饱和在 1.0。这组数字只能证明「ETL → 检索 → 引用」链路正确、可复现，
> **不代表检索质量上限**；拿到真实规范库（数百篇、主题重叠）后应重新评测，届时 hitRate 会明显下降，
> 这也是引入 Rerank 与更细分块策略的依据。

真实审查返回的 issues（`qwen2.5-coder:1.5b-instruct-q4_0`，kbId=1 的「研发规范知识库」）：

```json
{
  "summary": "存在 SQL 拼接注入风险",
  "score": 40,
  "issues": [{
    "severity": "HIGH", "type": "SQL_INJECTION", "line": 1,
    "title": "SQL 字符串拼接",
    "detail": "用户输入直接拼进 SQL，可被注入（依据：规范片段 1）",
    "suggestion": "改用 PreparedStatement 参数化查询",
    "source": "MODEL"
  }],
  "citations": [
    {"chunkId": 15, "docId": 3, "score": 0.016393, "rankNo": 1},
    {"chunkId": 9,  "docId": 2, "score": 0.015953, "rankNo": 2}
  ],
  "degraded": false,
  "maskedCount": 1
}
```

## 9. 已知限制

1. **内存向量库**：单机进程内 `ConcurrentHashMap` + 暴力余弦，只适合万级 chunk；重启需要 `rebuild-index`（首次访问自动懒加载）。
2. **单机单体**：任务队列和向量索引都在进程内，多实例部署需要换成 MQ + 外部向量库；`tb_review_task` 已用 CAS 保证多实例不会重复执行同一任务。
3. **模型质量有限**：1.5B 小模型倾向只报 1~2 条最明显问题（实测稳定命中 SQL 注入），
   对空 catch / System.out / 硬编码口令这类问题依赖规则兜底（`RuleBasedReviewer`）补齐。
4. **embedding 冷启动**：Ollama 卸载模型后首次 embedding 可能 > 3s，因此本机把 `app.embedding.timeout-ms` 放宽到 8s 并在启动时预热；
   真超时会熔断 30s 并用 hash 兜底，此时该文档整体切 hash（维度一致，避免同库混维）。
5. **任务代码不落库**：`tb_review_task` 只存 `code_hash`，代码原文在进程内暂存，进程重启后未执行的 PENDING 任务会被补偿任务判为 `FAILED(REQUEUE_TIMEOUT)`。
6. **Redis 口令**：本机 Redis 开启了 `requirepass`，配置用 `${REDIS_PASSWORD:123456}` 可被环境变量覆盖，生产必须注入。

## 10. 后续演进

- 向量库替换 Milvus / pgvector（实现 `VectorStore` 即可），支持增量 upsert 与元数据过滤。
- 引入 Rerank 模型（bge-reranker）做二次排序，提升长文档命中精度。
- 多租户：`tenant_id` 落到 kb/doc/chunk/task，检索与缓存键带租户前缀。
- 流式审查：`/api/chat` 改 SSE 增量输出，前端边生成边展示。
- 评测自动化：full 模式接 CI，历史报告做回归对比。

## 11. 目录结构

```text
src/main/java/com/aireview
├── common/            统一返回、异常、TraceId、Hash、分页
├── config/            AppProperties、MyBatis-Plus、线程池、OpenAPI、demo 数据初始化
├── kb/                实体与 Mapper（kb / document / chunk）
│   ├── chunk/         清洗、代码感知分块、关键词分词
│   ├── embedding/     EmbeddingProvider（ollama / hash）、熔断、Provider 选择
│   ├── store/         VectorStore + InMemoryVectorStore + 向量编解码
│   ├── retrieve/      HybridRetriever（向量+关键词+RRF）、检索日志
│   ├── service/       知识库服务、同步 ETL
│   └── controller/    知识库 API
├── review/            任务实体、状态机、Mapper
│   ├── llm/           LlmClient + OllamaLlmClient
│   ├── service/       Prompt、解析、脱敏、规则兜底、引擎、任务入口
│   ├── worker/        CAS 执行者、超时补偿、代码暂存
│   └── controller/    审查 API（含 SSE）
├── eval/              评测集加载与执行
└── observability/     MetricsRecorder、指标汇总接口
src/main/resources
├── application.yml
├── prompts/           review-v1.md / review-v2.md
└── eval/              golden-set.jsonl + kb-seed/*.md
sql/schema.sql         建表脚本（pom 会把它打进 classpath:db/，应用启动自动执行）
```
