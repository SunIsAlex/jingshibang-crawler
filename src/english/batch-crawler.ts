import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import { safeFileName } from "../crawler/pdf-fetcher.js";
import { StopCrawlError } from "../crawler/scheduler.js";
import type { SearchOptions } from "../jingshibang/client.js";
import { emptyNetworkStats } from "../jingshibang/http.js";
import { openJingshibang, type JingshibangSession } from "../jingshibang/session.js";
import { PdfDocument } from "../pdf/pdf-document.js";
import { atomicWrite, ensureDir, pathExists } from "../utils/files.js";
import { logger } from "../utils/logger.js";

export type PaperTier = "gaokao" | "mock2" | "mock1" | "term" | "school";

export interface EnglishPaperManifestItem {
  id: string;
  title: string;
  tier: PaperTier;
  year: number | null;
  pageCount: number;
  textLayerPages: number;
  pdfPath: string;
  outputPath: string;
}

export interface BatchCrawlEnglishOptions {
  maxNewDownloads?: number;
  manifestPath?: string;
  queries?: Array<{ label: string; search: SearchOptions; filter?: (title: string) => boolean }>;
}

export function classifyPaperTier(title: string): PaperTier {
  if (/高考真题/.test(title)) return "gaokao";
  if (/二模/.test(title)) return "mock2";
  if (/一模/.test(title)) return "mock1";
  if (/(?:期末|期中)/.test(title) && !/中(?:学|附中|学校|一中|二中|四中|八中|九中|十二中|十四中|十五中|十八中|十九中|三十五中|五十中|五十五中|八十中|一六一中|一六六中)/.test(title)) {
    return "term";
  }
  return "school";
}

export function extractYearFromTitle(title: string): number | null {
  const match = title.match(/\b(20\d{2})\b/);
  return match ? Number(match[1]) : null;
}

export function isEligibleEnglishExamTitle(title: string): boolean {
  if (!title.includes("英语")) return false;
  if (/(?:汇编|范文|试卷解析|合格考|听力专项|词汇|语法专项|写作专项)/.test(title)) return false;
  return true;
}

const DEFAULT_QUERIES: Array<{ label: string; search: SearchOptions; filter: (title: string) => boolean }> = [
  {
    label: "北京高考真题英语",
    search: { keyword: "北京高考真题英语", page: 1 },
    filter: (title) => isEligibleEnglishExamTitle(title) && (extractYearFromTitle(title) ?? 0) >= 2018,
  },
  {
    label: "全国高考真题英语",
    search: { keyword: "高考真题英语", page: 1 },
    filter: (title) =>
      isEligibleEnglishExamTitle(title) &&
      /(?:全国|新课标)/.test(title) &&
      (extractYearFromTitle(title) ?? 0) >= 2023,
  },
  {
    label: "北京高三二模英语",
    search: { keyword: "高三二模英语", page: 1 },
    filter: (title) =>
      isEligibleEnglishExamTitle(title) &&
      title.includes("北京") &&
      (extractYearFromTitle(title) ?? 0) >= 2025,
  },
  {
    label: "北京高三一模英语",
    search: { keyword: "高三一模英语", page: 1 },
    filter: (title) =>
      isEligibleEnglishExamTitle(title) &&
      title.includes("北京") &&
      (extractYearFromTitle(title) ?? 0) >= 2025,
  },
  {
    label: "2026北京高三期末英语",
    search: { keyword: "高三（上）期末英语", page: 1 },
    filter: (title) =>
      isEligibleEnglishExamTitle(title) &&
      title.includes("北京") &&
      (extractYearFromTitle(title) ?? 0) >= 2026,
  },
  {
    label: "2026北京高三期中英语",
    search: { subject: "英语", grade: "高三", year: 2026, page: 1 },
    filter: (title) => isEligibleEnglishExamTitle(title) && /期中/.test(title),
  },
];

async function inspectLocalPdf(pdfPath: string): Promise<{ pageCount: number; textLayerPages: number }> {
  const buffer = await fs.readFile(pdfPath);
  const doc = await PdfDocument.open(buffer);
  try {
    let textLayerPages = 0;
    for (let pageNo = 1; pageNo <= doc.pageCount; pageNo += 1) {
      const text = await doc.extractText(pageNo, 1.0);
      if (text.reliable) textLayerPages += 1;
    }
    return { pageCount: doc.pageCount, textLayerPages };
  } finally {
    await doc.close();
  }
}

async function scanExistingEnglishPapers(): Promise<Map<string, EnglishPaperManifestItem>> {
  const existing = new Map<string, EnglishPaperManifestItem>();
  if (!(await pathExists(config.outputDir))) return existing;
  const entries = await fs.readdir(config.outputDir, { withFileTypes: true });
  for (const entry of entries) {
    if (!entry.isDirectory() || !/^\d+$/.test(entry.name)) continue;
    const id = entry.name;
    const subDir = path.join(config.outputDir, id);
    const files = await fs.readdir(subDir);
    const pdfFile = files.find((f) => f.toLowerCase().endsWith(".pdf"));
    if (!pdfFile) continue;
    const title = pdfFile.replace(/\.pdf$/i, "");
    if (!isEligibleEnglishExamTitle(title)) continue;
    const dataPdfPath = path.join(config.pdfDir, `${id}.pdf`);
    const outputPdfPath = path.join(subDir, pdfFile);
    const actualPdfPath = (await pathExists(dataPdfPath)) ? dataPdfPath : outputPdfPath;
    try {
      const { pageCount, textLayerPages } = await inspectLocalPdf(actualPdfPath);
      existing.set(id, {
        id,
        title,
        tier: classifyPaperTier(title),
        year: extractYearFromTitle(title),
        pageCount,
        textLayerPages,
        pdfPath: actualPdfPath,
        outputPath: outputPdfPath,
      });
    } catch (error) {
      logger.warn("ENGLISH_SCAN", {
        paper: id,
        message: error instanceof Error ? error.message : String(error),
      });
    }
  }
  return existing;
}

export async function crawlEnglishPapers(
  options: BatchCrawlEnglishOptions = {},
): Promise<EnglishPaperManifestItem[]> {
  const maxNewDownloads = options.maxNewDownloads ?? 38;
  const manifestPath = options.manifestPath ?? path.join(config.dataDir, "english-papers-manifest.json");
  const queries = options.queries ?? DEFAULT_QUERIES;

  const manifestMap = await scanExistingEnglishPapers();
  logger.info("ENGLISH_CRAWL", { localExisting: manifestMap.size, maxNewDownloads });

  const stats = emptyNetworkStats();
  let newDownloads = 0;
  let failed = 0;
  let session: JingshibangSession | null = null;

  try {
    session = await openJingshibang({ stats });
    const { client } = session;

    const candidates: Array<{ id: string; title: string }> = [];
    const seenIds = new Set<string>(manifestMap.keys());

    for (const query of queries) {
      const discovered = await client.discover(query.search);
      for (const item of discovered) {
        if (seenIds.has(item.id)) continue;
        const ok = query.filter ? query.filter(item.store_name) : isEligibleEnglishExamTitle(item.store_name);
        if (!ok) continue;
        seenIds.add(item.id);
        candidates.push({ id: item.id, title: item.store_name });
      }
    }

    logger.info("ENGLISH_DISCOVERED", { candidates: candidates.length });

    for (const candidate of candidates) {
      if (newDownloads >= maxNewDownloads) break;
      try {
        const { detail, pdf } = await client.fetchPdf(candidate.id, candidate.title, false);
        const title = detail.store_name || candidate.title;
        const outputPath = path.join(config.outputDir, candidate.id, `${safeFileName(title) || candidate.id}.pdf`);
        await ensureDir(path.dirname(outputPath));
        await fs.copyFile(pdf.localPath, outputPath);
        newDownloads += 1;
        manifestMap.set(candidate.id, {
          id: candidate.id,
          title,
          tier: classifyPaperTier(title),
          year: extractYearFromTitle(title),
          pageCount: pdf.pageCount,
          textLayerPages: pdf.textLayerPages,
          pdfPath: pdf.localPath,
          outputPath,
        });
        console.log(
          `[${newDownloads}/${maxNewDownloads}] ${candidate.id}\t${pdf.textLayerPages}/${pdf.pageCount}页文字层\t${title}`,
        );
      } catch (error) {
        if (error instanceof StopCrawlError) throw error;
        failed += 1;
        logger.warn("ENGLISH_PDF_SKIP", {
          paper: candidate.id,
          title: candidate.title,
          message: error instanceof Error ? error.message : String(error),
        });
      }
    }
  } finally {
    if (session) await session.close();
  }

  const tierOrder: Record<PaperTier, number> = {
    gaokao: 1,
    mock2: 2,
    mock1: 3,
    term: 4,
    school: 5,
  };

  const items = Array.from(manifestMap.values()).sort((a, b) => {
    const tierDiff = tierOrder[a.tier] - tierOrder[b.tier];
    if (tierDiff !== 0) return tierDiff;
    const yearDiff = (b.year ?? 0) - (a.year ?? 0);
    if (yearDiff !== 0) return yearDiff;
    return a.title.localeCompare(b.title, "zh-Hans-CN");
  });

  await ensureDir(path.dirname(manifestPath));
  await atomicWrite(manifestPath, Buffer.from(JSON.stringify(items, null, 2), "utf8"));
  logger.info("ENGLISH_MANIFEST_SAVED", {
    total: items.length,
    usableTextPdfs: items.filter((i) => i.textLayerPages >= 4).length,
    newDownloads,
    failed,
    networkRequests: stats.requests,
    manifestPath,
  });

  return items;
}
