#!/usr/bin/env node
const promiseCtor = Promise as typeof Promise & {
  withResolvers?: <T>() => {
    promise: Promise<T>;
    resolve: (value: T | PromiseLike<T>) => void;
    reject: (reason?: unknown) => void;
  };
};
if (typeof promiseCtor.withResolvers === "undefined") {
  promiseCtor.withResolvers = function <T>() {
    let resolve!: (value: T | PromiseLike<T>) => void;
    let reject!: (reason?: unknown) => void;
    const promise = new Promise<T>((res, rej) => {
      resolve = res;
      reject = rej;
    });
    return { promise, resolve, reject };
  };
}
import { Command } from "commander";
import { qrCodeLogin } from "./auth/auth-state.js";
import { Crawler, type CrawlOptions } from "./crawler/crawler.js";
import { fetchOriginalPdfs, type FetchPdfOptions } from "./crawler/pdf-fetcher.js";
import { DownloadQuotaGuard } from "./crawler/quota.js";
import { AppDatabase } from "./database/database.js";
import { Repository } from "./database/repository.js";
import { Downloader } from "./downloader/downloader.js";
import { MarkdownExporter } from "./exporters/markdown.js";
import { batchFetchPdfs } from "./index/batch-fetch.js";
import { searchCuratedQuestions } from "./index/curated.js";
import { getIndexStats, indexLocalPdfs } from "./index/pdf-indexer.js";
import { renderPdfPages, searchIndexedPages } from "./index/search.js";
import { reviewQuestions } from "./review/review.js";
import { logger } from "./utils/logger.js";
import { FigureAssetRefiner } from "./vision/figure-asset-refiner.js";
import { OpenAICompatibleVisionProvider } from "./vision/openai.js";

const program = new Command();
program.name("jingshibang").description("菁师帮题目采集器（正常预览、默认零下载）");

program.command("auth").description("由用户亲自登录并保存本地授权状态（默认微信扫码，无需浏览器）")
  .option("--qr-file <path>", "微信登录二维码 PNG 的保存位置", ".local/login-qr.png")
  .option("--browser", "改用 Playwright 打开浏览器手动登录（需安装可选依赖 playwright 和显示器）")
  .action(async ({ qrFile, browser }: { qrFile: string; browser?: boolean }) => {
    if (!browser) return qrCodeLogin(qrFile);
    const { interactiveLogin } = await import("./browser/session.js");
    return interactiveLogin();
  });

program.command("crawl")
  .description("搜索/打开正常详情、读取正常预览、识别并缓存题目")
  .option("--keyword <keyword>").option("--year <year>", "年份", Number)
  .option("--region <region>").option("--grade <grade>").option("--subject <subject>", "学科，如 数学").option("--paper <paperId>")
  .option("--page <page>", "列表页", Number).option("--resume").option("--dry-run")
  .option("--refresh", "重新处理已存在且内容未变化的试卷")
  .action(async (options: CrawlOptions) => new Crawler().run(options));

program.command("pdf")
  .description("保存试卷原始预览 PDF（直接 HTTPS、无浏览器、不调用 AI、不消耗下载额度）")
  .option("--paper <paperId>").option("--keyword <keyword>").option("--year <year>", "年份", Number)
  .option("--region <region>").option("--grade <grade>").option("--subject <subject>", "学科，如 数学")
  .option("--page <page>", "列表页", Number)
  .action(async (options: FetchPdfOptions) => fetchOriginalPdfs(options));

program.command("download").description("显式资料下载模块（默认和未验证 endpoint 均 fail-closed）")
  .requiredOption("--resource <resourceId>").action(async ({ resource }) => {
    const database = new AppDatabase(); database.migrate();
    try { await new Downloader(new DownloadQuotaGuard(database.db)).download(resource); }
    finally { database.close(); }
  });

program.command("review").description("人工复核低置信度题目").action(async () => {
  const database = new AppDatabase(); database.migrate(); try { await reviewQuestions(database.db); } finally { database.close(); }
});

program.command("export").description("导出单张试卷")
  .requiredOption("--paper <paperId>").option("--include-answer").option("--format <format>", "markdown|json", "markdown")
  .action(async ({ paper, includeAnswer, format }) => {
    if (!new Set(["markdown", "json"]).has(format)) throw new Error("--format must be markdown or json");
    const database = new AppDatabase(); database.migrate();
    try { console.log(await new MarkdownExporter(new Repository(database.db)).exportPaper(paper, includeAnswer, format)); }
    finally { database.close(); }
  });

program.command("export-topic").description("按专题导出去重题目").requiredOption("--keyword <keyword>")
  .action(async ({ keyword }) => {
    const database = new AppDatabase(); database.migrate();
    try { console.log(await new MarkdownExporter(new Repository(database.db)).exportTopic(keyword)); }
    finally { database.close(); }
  });

program.command("refine-assets").description("从原始来源页重新定位并精确裁切题图")
  .requiredOption("--paper <paperId>").action(async ({ paper }) => {
    const database = new AppDatabase(); database.migrate();
    try {
      const summary = await new FigureAssetRefiner(database.db, new OpenAICompatibleVisionProvider()).refinePaper(paper);
      console.log(JSON.stringify(summary, null, 2));
    } finally { database.close(); }
  });

program.command("db-init").description("初始化 SQLite schema").action(() => {
  const database = new AppDatabase(); database.migrate(); database.close(); logger.info("DATABASE", { initialized: true });
});

program.command("index-pdfs")
  .description("将本地 PDF 增量建入 SQLite 页级全文与题号索引（无网络、无 AI）")
  .option("--paper <paperId>", "仅索引指定 paperId")
  .option("--subject <subject>", "仅索引指定学科")
  .option("--force", "强制重建已索引 PDF")
  .option("--limit <n>", "最多处理份数", Number)
  .option("--json", "输出 JSON")
  .action(async (opts: { paper?: string; subject?: string; force?: boolean; limit?: number; json?: boolean }) => {
    const database = new AppDatabase();
    database.migrate();
    try {
      const summary = await indexLocalPdfs(database.db, {
        ...(opts.paper ? { paperIds: [opts.paper] } : {}),
        ...(opts.subject ? { subject: opts.subject } : {}),
        ...(opts.force ? { force: true } : {}),
        ...(opts.limit !== undefined ? { limit: opts.limit } : {}),
      });
      if (opts.json) {
        console.log(JSON.stringify(summary, null, 2));
      } else {
        console.log("========== Index Summary ==========");
        console.log(`发现 PDF: ${summary.totalFound}  新索引: ${summary.indexed}  跳过(缓存): ${summary.skipped}  失败: ${summary.failed}`);
        console.log(`页数统计: 总计 ${summary.totalPages}  good=${summary.goodPages}  partial_formula=${summary.partialFormulaPages}  image_only=${summary.imageOnlyPages}`);
        console.log(`耗时: ${summary.elapsedMs} ms`);
        if (summary.imageOnlyPapers.length > 0) {
          console.log(`含无文字层页的试卷 (${summary.imageOnlyPapers.length} 份):`);
          for (const item of summary.imageOnlyPapers.slice(0, 15)) {
            console.log(`  ${item.remoteId}\t${item.imageOnlyPages}/${item.pageCount}p\t${item.title}`);
          }
        }
        if (summary.failures.length > 0) {
          console.log("失败列表:");
          for (const f of summary.failures) console.log(`  ${f.remoteId}\t${f.message}`);
        }
      }
    } finally {
      database.close();
    }
  });

program.command("index-stats")
  .description("查看本地页级索引统计与无文字层清单")
  .option("--subject <subject>", "按学科过滤")
  .option("--json", "输出 JSON")
  .action((opts: { subject?: string; json?: boolean }) => {
    const database = new AppDatabase();
    database.migrate();
    try {
      const stats = getIndexStats(database.db, opts.subject ? { subject: opts.subject } : {});
      if (opts.json) {
        console.log(JSON.stringify(stats, null, 2));
      } else {
        console.log("========== Index Stats ==========");
        console.log(`已索引试卷: ${stats.totalPapers}  总页数: ${stats.totalPages}`);
        console.log(`文本质量: good=${stats.byQuality.good ?? 0}  partial_formula=${stats.byQuality.partial_formula ?? 0}  image_only=${stats.byQuality.image_only ?? 0}`);
        console.log("按学科:");
        for (const row of stats.bySubject) console.log(`  ${row.subject}\t${row.papers} 份\t${row.pages} 页`);
        console.log("按年份:");
        for (const row of stats.byYear) console.log(`  ${row.year}\t${row.papers} 份\t${row.pages} 页`);
        if (stats.imageOnlyPapers.length > 0) {
          console.log(`含无文字层页 (${stats.imageOnlyPapers.length} 份，Top 15):`);
          for (const item of stats.imageOnlyPapers.slice(0, 15)) {
            console.log(`  ${item.remoteId}\t${item.imageOnlyPages}/${item.pageCount}p\t${item.title}`);
          }
        }
      }
    } finally {
      database.close();
    }
  });

program.command("search-pages")
  .description("在本地页级索引中混合检索（FTS5 trigram + 短词 LIKE + 正则 + 自动配对题干/答案页）")
  .option("--query <expr>", "关键词表达式（| 表示 OR，+ 或空格表示 AND）")
  .option("--regex <pattern>", "对规范化文本应用的正则表达式")
  .option("--must <terms>", "必须全部包含的词（逗号或空格分隔）")
  .option("--subject <subject>", "学科")
  .option("--grade <grade>", "年级")
  .option("--region <region>", "地区/城区（同时匹配标题与内嵌真题来源）")
  .option("--year <year>", "年份", Number)
  .option("--min-year <year>", "起始年份", Number)
  .option("--max-year <year>", "结束年份", Number)
  .option("--exam-type <type>", "试卷类型（汇编/高考真题/一模/二模/期末/期中）")
  .option("--paper <paperId>", "限定单个 paperId")
  .option("--scope <scope>", "all|question|answer", "all")
  .option("--compilations-only", "仅搜索汇编/章节综合")
  .option("--limit <n>", "最多返回页数", Number)
  .option("--json", "输出 JSON")
  .action((opts: {
    query?: string; regex?: string; must?: string; subject?: string; grade?: string;
    region?: string; year?: number; minYear?: number; maxYear?: number; examType?: string;
    paper?: string; scope: string; compilationsOnly?: boolean; limit?: number; json?: boolean;
  }) => {
    if (!new Set(["all", "question", "answer"]).has(opts.scope)) {
      throw new Error("--scope must be all, question, or answer");
    }
    const database = new AppDatabase();
    database.migrate();
    try {
      const result = searchIndexedPages(database.db, {
        query: opts.query,
        regex: opts.regex,
        mustMatch: opts.must,
        subject: opts.subject,
        grade: opts.grade,
        region: opts.region,
        year: opts.year,
        minYear: opts.minYear,
        maxYear: opts.maxYear,
        examType: opts.examType,
        paper: opts.paper,
        scope: opts.scope as "all" | "question" | "answer",
        compilationsOnly: opts.compilationsOnly,
        limit: opts.limit,
      });
      if (opts.json) {
        console.log(JSON.stringify(result, null, 2));
      } else {
        console.log(`命中 ${result.totalMatched} 页（返回 ${result.returned} 页，耗时 ${result.elapsedMs} ms）`);
        if (result.unreadableWarning.papersWithImageOnlyPages > 0) {
          console.log(`⚠ 同范围有 ${result.unreadableWarning.papersWithImageOnlyPages} 份试卷含无文字层页，必要时请视觉抽检`);
        }
        for (const hit of result.hits) {
          const kind = hit.isAnswerPage ? "解析页" : "题干页";
          const pair = hit.pairedPages.length ? `  配对页:[${hit.pairedPages.join(",")}]` : "";
          const tags = hit.sourceTags.length ? `  来源:[${hit.sourceTags.slice(0, 3).join("; ")}]` : "";
          console.log(`\n[${hit.score}] ${hit.paperId} p${hit.pageNo} (${kind})${pair}  ${hit.title}${tags}`);
          for (const snippet of hit.snippets) console.log(`    ${snippet}`);
        }
      }
    } finally {
      database.close();
    }
  });

program.command("render-pages")
  .description("仅将命中的指定 PDF 页渲染为 PNG 供视觉精读")
  .requiredOption("--paper <paperId>", "试卷 paperId")
  .requiredOption("--pages <csv>", "页码列表，如 8,9,30")
  .option("--dpi <dpi>", "渲染 DPI", Number)
  .option("--out-dir <dir>", "输出目录")
  .option("--json", "输出 JSON")
  .action(async (opts: { paper: string; pages: string; dpi?: number; outDir?: string; json?: boolean }) => {
    const pages = opts.pages.split(",").map((s) => Number(s.trim())).filter((n) => Number.isInteger(n) && n > 0);
    const database = new AppDatabase();
    database.migrate();
    try {
      const rendered = await renderPdfPages(database.db, {
        paper: opts.paper,
        pages,
        dpi: opts.dpi,
        outDir: opts.outDir,
      });
      if (opts.json) {
        console.log(JSON.stringify(rendered, null, 2));
      } else {
        for (const item of rendered) {
          console.log(`${item.paper}\tp${item.pageNo}\t${item.byteSize}B\t${item.imagePath}`);
        }
      }
    } finally {
      database.close();
    }
  });

program.command("batch-pdf")
  .description("批量发现并安全缓存原始预览 PDF（硬链接复用、可选汇编优先、自动建索引）")
  .option("--keyword <keyword>")
  .option("--subject <subject>")
  .option("--grade <grade>")
  .option("--region <region>")
  .option("--year <year>", "年份", Number)
  .option("--start-page <n>", "起始列表页", Number)
  .option("--pages <n>", "最多翻页数", Number)
  .option("--max-new <n>", "最多新下载 PDF 数", Number)
  .option("--compilations-first", "优先下载汇编/章节综合")
  .option("--include <regex>", "标题必须匹配该正则")
  .option("--exclude <regex>", "标题匹配该正则时跳过")
  .option("--catalog-only", "仅写入 papers 目录，不下载 PDF")
  .option("--dry-run", "仅预览列表与本地命中情况")
  .option("--no-index", "下载后不自动建页级索引")
  .option("--json", "输出 JSON")
  .action(async (opts: {
    keyword?: string; subject?: string; grade?: string; region?: string; year?: number;
    startPage?: number; pages?: number; maxNew?: number; compilationsFirst?: boolean;
    include?: string; exclude?: string; catalogOnly?: boolean; dryRun?: boolean;
    index: boolean; json?: boolean;
  }) => {
    const database = new AppDatabase();
    database.migrate();
    try {
      const summary = await batchFetchPdfs(database.db, {
        ...(opts.keyword !== undefined ? { keyword: opts.keyword } : {}),
        ...(opts.subject !== undefined ? { subject: opts.subject } : {}),
        ...(opts.grade !== undefined ? { grade: opts.grade } : {}),
        ...(opts.region !== undefined ? { region: opts.region } : {}),
        ...(opts.year !== undefined ? { year: opts.year } : {}),
        ...(opts.startPage !== undefined ? { startPage: opts.startPage } : {}),
        ...(opts.pages !== undefined ? { maxPages: opts.pages } : {}),
        ...(opts.maxNew !== undefined ? { maxNew: opts.maxNew } : {}),
        ...(opts.compilationsFirst !== undefined ? { compilationsFirst: opts.compilationsFirst } : {}),
        ...(opts.include !== undefined ? { include: opts.include } : {}),
        ...(opts.exclude !== undefined ? { exclude: opts.exclude } : {}),
        ...(opts.catalogOnly !== undefined ? { catalogOnly: opts.catalogOnly } : {}),
        ...(opts.dryRun !== undefined ? { dryRun: opts.dryRun } : {}),
        autoIndex: opts.index,
      });
      if (opts.json) {
        console.log(JSON.stringify(summary, null, 2));
      } else {
        console.log("========== Batch PDF Summary ==========");
        console.log(`发现: ${summary.discovered}  过滤后: ${summary.afterFilter}  目录入库: ${summary.catalogUpserted}`);
        console.log(`新下载: ${summary.downloaded}  本地命中: ${summary.localCacheHits}  已索引: ${summary.indexed}  失败: ${summary.failed}`);
        console.log(`网络请求: ${summary.networkRequests}${summary.stoppedEarly ? `  提前停止: ${summary.stopReason}` : ""}`);
        for (const item of summary.items) {
          console.log(`  [${item.action}] ${item.id}\t${item.title}`);
        }
      }
    } finally {
      database.close();
    }
  });

program.command("curate-search")
  .description("检索已视觉核对并回写的精选题目库")
  .option("--subject <subject>")
  .option("--grade <grade>")
  .option("--region <region>")
  .option("--tag <tag>")
  .option("--query <text>")
  .option("--limit <n>", "最多返回条数", Number)
  .option("--json", "输出 JSON")
  .action((opts: { subject?: string; grade?: string; region?: string; tag?: string; query?: string; limit?: number; json?: boolean }) => {
    const database = new AppDatabase();
    database.migrate();
    try {
      const items = searchCuratedQuestions(database.db, opts);
      if (opts.json) {
        console.log(JSON.stringify(items, null, 2));
      } else {
        console.log(`找到 ${items.length} 道精选题目`);
        for (const item of items) {
          console.log(`- ${item.paperRemoteId} #${item.questionNo} [${item.sourceLabel ?? ""}] ${item.summary}  tags=${JSON.stringify(item.tags)}`);
        }
      }
    } finally {
      database.close();
    }
  });

program.parseAsync().catch((error: unknown) => {
  logger.error("FATAL", { message: error instanceof Error ? error.message : String(error) });
  process.exitCode = 1;
});
