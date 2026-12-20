# 菁师帮题目采集器

在用户本人正常登录、正常页面访问和账号额度范围内，将菁师帮试卷预览转换为结构化题目、SQLite、Markdown 与 JSON。采集器默认**不依赖 Playwright/浏览器**，直接通过 HTTPS 调用列表、详情与预览接口获取原始 PDF（仅在 `PREVIEW_SOURCE=canvas` 或安装 Playwright 兜底时才按需启动浏览器）；资料下载是独立且默认关闭的模块。

## 原始 PDF 与无浏览器架构

登录（微信扫码）、列表检索和试卷预览都已改为直接 HTTPS 请求（每张试卷只需详情 + `/api/public/filepreview` 两个请求），不再为等待 PDF.js 加载而启动 Chromium，不产生页面静态资源流量，也不消耗下载额度。拿到原始 PDF 后：

1. **本地高分辨率渲染**：用 pdf.js 在本地按 `PDF_RENDER_SCALE`（默认 2.5，约 180 DPI）渲染页面，不再截取 1215×1718 的预览 Canvas。
2. **读取 PDF 内嵌文字层**：按严格连续的题号（1、2、3……）把页面切成"一题一块"，识别"一、选择题"等大题标题、跨页续题、"参考答案"标题以及题间的【答案】【解析】块，答案内容不会进入 AI 或数据库。
3. **纯文字题不调用 AI**：题干和选项不含拉丁字母或数学符号、没有上下标、文字之外没有图形墨迹时，直接用 PDF 文字生成题目（`extraction_method=pdf_text`）。
4. **其余题目带文字参考调用 AI**：含公式或图形的题目仍交给视觉模型转成 LaTeX，但会附上该区域的 PDF 文字层，汉字、标点和数字以原文为准（`extraction_method=vision+pdf_text`）。
5. **题图精确裁切**：遮掉所有文字框后剩下的墨迹即为图形，题图直接按该区域裁切，不再保存整块题目截图。
6. **可选浏览器兜底**：若某张试卷没有原始 PDF 或显式设置 `PREVIEW_SOURCE=canvas`，且本地安装了可选依赖 Playwright，才会按需启动浏览器截取 Canvas；扫描件、乱码等没有可靠文字层的页面退回图像分割 + 视觉识别（`extraction_method=vision`）。

## 安全默认值

- `MAX_DOWNLOADS_PER_DAY=0`：任何资料下载都被拒绝。
- 只接受列表正常发现的 `paperId`，或用户在 `--paper` 中明确提供的单个 ID；不支持范围或枚举。
- 401、403、429 会停止相关批次并保留 checkpoint；不更换账号、Cookie、IP 或代理。
- `.env`、`.local/`、`data/`、`output/` 均被 Git 忽略；日志会遮蔽认证字段、token、API Key 和手机号。
- AI 只负责忠实转录，不解题，不补答案；默认导出不含答案。

## 初始化

要求 Node.js 22.13 或更新版本。

```bash
npm install
copy .env.example .env
npm run db:init
```

项目兼容 OpenAI Chat Completions 风格的多模态服务。当前已验证模型为 `Qwen/Qwen3-VL-32B-Instruct`。在 `.env` 中配置 `API_KEY`、`API_URL`，其余配置可沿用示例。

首次运行直接用微信扫码登录（无需浏览器、无需显示器，二维码保存为 PNG，用已关注"北京题库"的微信扫码，可"从相册选取"），授权状态保存在 `.local/auth-state.json`：

```bash
npm run auth
```

如需指定二维码输出路径，可用 `--qr-file`；如果安装了可选依赖 Playwright 且希望打开浏览器手动登录，可用 `--browser`（可在 `.env` 中设置 `BROWSER_EXECUTABLE_PATH=/usr/bin/chromium`）：

```bash
npm run auth -- --qr-file login-qr.png
npm run auth -- --browser
```

## CLI

```bash
npm run crawl -- --paper 192455 --dry-run
npm run crawl -- --paper 192455
npm run crawl -- --keyword "对数函数"
npm run crawl -- --keyword "解三角形" --year 2025
npm run crawl -- --region "北京" --grade "高三"
npm run crawl -- --resume
npm run crawl -- --paper 192455 --refresh

npm run pdf -- --paper 192455
npm run pdf -- --keyword "对数函数" --page 2
npm run pdf -- --subject 数学 --grade 高三 --year 2026

npm run review
npm run assets:refine -- --paper 192455
npm run export -- --paper 192455
npm run export -- --paper 192455 --format json
npm run export -- --paper 192455 --include-answer
npm run export:topic -- --keyword "对数函数"

npm run vision:probe
npm run typecheck
npm test
```

## 本地页级索引与快速检索（漏斗式）

为避免对所有 PDF 全量跑视觉模型，采集器内置了基于 Node 内置 `node:sqlite` + FTS5（`trigram`）的分层索引与检索流水线（在 Termux/Android 上可直接编译到 `dist/` 后用 `node dist/src/cli.js` 运行）：

```bash
npm run build

# 1. 将本地已有 PDF 增量建入 SQLite 页级全文与题号索引（无网络、无 AI）
node dist/src/cli.js index-pdfs
node dist/src/cli.js index-stats

# 2. 混合检索（FTS5 trigram + 短词 LIKE + 正则 + 自动配对题干/答案页）
node dist/src/cli.js search-pages --subject 化学 --query "质子守恒|物料守恒+电荷守恒" --regex "T.*c\(HA\)|2c\(" --json
node dist/src/cli.js search-pages --subject 语文 --region 大兴 --query "老经验|新技术" --scope question --json

# 3. 仅渲染命中页供 AI 视觉精读核对
node dist/src/cli.js render-pages --paper 192373 --pages 8 --dpi 160 --json

# 4. 批量发现并安全缓存原始 PDF（默认硬链接复用 output、可汇编优先、自动建索引）
node dist/src/cli.js batch-pdf --subject 化学 --grade 高三 --year 2026 --pages 2 --max-new 10 --compilations-first --dry-run

# 5. 检索已视觉核对回写的精选题目
node dist/src/cli.js curate-search --subject 化学 --tag PBE --json

# 运行索引与数据库适配层单元测试（Node 内置 test runner）
npm run test:index
```

`pdf` 只保存原始 PDF（`data/pdfs/<paperId>.pdf`，并以试卷标题复制到 `output/<paperId>/`），不调用 AI。

相关配置（`.env`）：

| 变量 | 默认 | 说明 |
| --- | --- | --- |
| `PREVIEW_SOURCE` | `auto` | `auto` 优先原始 PDF、失败退回 Canvas；`pdf` 必须拿到 PDF；`canvas` 为旧的截图模式 |
| `PDF_TEXT_MODE` | `auto` | `auto` 纯文字题直接解析；`hint` 全部走视觉但附文字参考；`off` 忽略文字层 |
| `PDF_RENDER_SCALE` | `2.5` | 本地渲染倍率（1 = 72 DPI） |
| `HTTP_TIMEOUT_MS` | `60000` | 直接 HTTPS 请求（列表/详情/预览 PDF）超时时间 |
| `PDF_MAX_BYTES` | `104857600` | 单个预览 PDF 最大允许字节数（100 MiB） |

`crawl` 永远不会进入下载模块。`npm run download -- --resource <id>` 也会在默认额度为 0 或下载 endpoint 尚未由用户授权验证时 fail-closed。

## 数据目录

```text
data/
├── jingshibang.db
├── pdfs/<paperId>.pdf
├── raw-pages/<paperId>/page-001.png
├── question-crops/<paperId>/...
├── formula-crops/<paperId>/...
└── assets/<sha256>.png

output/
├── <paperId>/index.md | index.json | <试卷标题>.pdf
└── topics/topic-<hash>/index.md
```

重复整卷通过页面像素 SHA-256 与试卷内容 hash 跳过；重复 crop 通过 `image_hash + model + prompt_version` 命中 Vision Cache；相同题目通过标准化正文、选项顺序和图片 hash 去重。

站点实测结果见 [docs/site-analysis.md](docs/site-analysis.md)，模型选择见 [docs/model-selection.md](docs/model-selection.md)，实现与已知边界见 [docs/implementation.md](docs/implementation.md)，真实采集验收见 [docs/acceptance.md](docs/acceptance.md)。
