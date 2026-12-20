import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import { safeFileName } from "../crawler/pdf-fetcher.js";
import { StopCrawlError } from "../crawler/scheduler.js";
import type { SqliteDatabase } from "../database/database.js";
import { PAGE_SIZE, type SearchOptions } from "../jingshibang/client.js";
import { emptyNetworkStats } from "../jingshibang/http.js";
import { routes } from "../jingshibang/routes.js";
import { openJingshibang, type JingshibangSession } from "../jingshibang/session.js";
import type { PaperListItem } from "../parsing/schemas.js";
import { ensureDir, pathExists } from "../utils/files.js";
import { logger } from "../utils/logger.js";
import { parsePaperMetadata } from "./metadata.js";
import { indexSinglePdf } from "./pdf-indexer.js";

export interface BatchFetchOptions extends SearchOptions {
  startPage?: number | undefined;
  maxPages?: number | undefined;
  maxNew?: number | undefined;
  compilationsFirst?: boolean | undefined;
  include?: string | undefined;
  exclude?: string | undefined;
  catalogOnly?: boolean | undefined;
  dryRun?: boolean | undefined;
  autoIndex?: boolean | undefined;
  linkOutput?: boolean | undefined;
}

export interface BatchFetchItemReport {
  id: string;
  title: string;
  localExists: boolean;
  priority: number;
  action: "would_download" | "would_skip_local" | "cataloged" | "downloaded" | "local_cached" | "failed";
  indexed?: boolean | undefined;
  message?: string | undefined;
}

export interface BatchFetchSummary {
  discovered: number;
  afterFilter: number;
  catalogUpserted: number;
  downloaded: number;
  localCacheHits: number;
  indexed: number;
  failed: number;
  stoppedEarly: boolean;
  stopReason: string | null;
  networkRequests: number;
  items: BatchFetchItemReport[];
}

function priorityRank(title: string): number {
  if (/汇编|章节综合/u.test(title)) return 0;
  if (/高考真题|高考/u.test(title)) return 1;
  if (/二模/u.test(title)) return 2;
  if (/一模/u.test(title)) return 3;
  if (/期末/u.test(title)) return 4;
  if (/期中/u.test(title)) return 5;
  return 6;
}

async function linkOrCopyPdf(sourcePath: string, targetPath: string): Promise<void> {
  await ensureDir(path.dirname(targetPath));
  if (await pathExists(targetPath)) return;
  try {
    await fs.link(sourcePath, targetPath);
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code;
    if (code === "EXDEV" || code === "EPERM" || code === "ENOTSUP") {
      await fs.copyFile(sourcePath, targetPath);
      return;
    }
    throw error;
  }
}

function upsertCatalogPaper(db: SqliteDatabase, item: PaperListItem): void {
  const parsed = parsePaperMetadata(item.store_name);
  const year = parsed.year;
  const region = item.district || parsed.region;
  const grade = item.store_grade || parsed.grade;
  const subject = item.store_subject || parsed.subject;
  const examType = parsed.isCompilation ? "汇编" : item.store_type || parsed.examType;
  const semester = parsed.semester;
  const sourceUrl = routes.paperDetail(item.id, item.store_name);
  const timestamp = new Date().toISOString();

  const existing = db
    .prepare("SELECT id, region, grade, subject, semester, exam_type, year FROM papers WHERE remote_id = ?")
    .get(item.id) as
    | {
        id: number;
        region: string | null;
        grade: string | null;
        subject: string | null;
        semester: string | null;
        exam_type: string | null;
        year: number | null;
      }
    | undefined;

  if (!existing) {
    db.prepare(
      `INSERT INTO papers(remote_id, title, year, region, grade, subject, semester, exam_type, source_url, first_seen_at, last_seen_at, content_hash)
       VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    ).run(
      item.id,
      item.store_name,
      year,
      region,
      grade,
      subject,
      semester,
      examType,
      sourceUrl,
      timestamp,
      timestamp,
      `catalog:${item.id}`,
    );
  } else {
    db.prepare(
      `UPDATE papers
       SET title = ?, year = ?, region = ?, grade = ?, subject = ?, semester = ?, exam_type = ?, source_url = ?, last_seen_at = ?
       WHERE id = ?`,
    ).run(
      item.store_name,
      existing.year ?? year,
      existing.region ?? region,
      existing.grade ?? grade,
      existing.subject ?? subject,
      existing.semester ?? semester,
      existing.exam_type ?? examType,
      sourceUrl,
      timestamp,
      existing.id,
    );
  }
}

export async function batchFetchPdfs(
  db: SqliteDatabase,
  options: BatchFetchOptions,
): Promise<BatchFetchSummary> {
  const startPage = Math.max(1, Math.trunc(options.startPage ?? options.page ?? 1));
  const maxPages = Math.max(1, Math.trunc(options.maxPages ?? 3));
  const maxNew = Math.max(0, Math.trunc(options.maxNew ?? 20));
  const autoIndex = options.autoIndex ?? true;
  const linkOutput = options.linkOutput ?? true;
  const includeRegex = options.include ? new RegExp(options.include, "iu") : null;
  const excludeRegex = options.exclude ? new RegExp(options.exclude, "iu") : null;

  const stats = emptyNetworkStats();
  const summary: BatchFetchSummary = {
    discovered: 0,
    afterFilter: 0,
    catalogUpserted: 0,
    downloaded: 0,
    localCacheHits: 0,
    indexed: 0,
    failed: 0,
    stoppedEarly: false,
    stopReason: null,
    networkRequests: 0,
    items: [],
  };

  let session: JingshibangSession | null = null;
  try {
    session = await openJingshibang({ stats });
    const { client } = session;

    const deduped = new Map<string, PaperListItem>();
    for (let offset = 0; offset < maxPages; offset += 1) {
      const page = startPage + offset;
      const pageItems = await client.discover({ ...options, page });
      for (const item of pageItems) {
        if (!deduped.has(item.id)) deduped.set(item.id, item);
      }
      if (pageItems.length < PAGE_SIZE) break;
    }
    summary.discovered = deduped.size;

    let candidates = [...deduped.values()].filter((item) => {
      if (includeRegex && !includeRegex.test(item.store_name)) return false;
      if (excludeRegex && excludeRegex.test(item.store_name)) return false;
      return true;
    });
    summary.afterFilter = candidates.length;

    if (options.compilationsFirst) {
      candidates = candidates.sort((a, b) => priorityRank(a.store_name) - priorityRank(b.store_name));
    }

    if (!options.dryRun) {
      db.transaction(() => {
        for (const item of candidates) {
          upsertCatalogPaper(db, item);
          summary.catalogUpserted += 1;
        }
      })();
    }

    for (const item of candidates) {
      const canonicalPdfPath = path.join(config.pdfDir, `${item.id}.pdf`);
      const localExists = await pathExists(canonicalPdfPath);
      const priority = priorityRank(item.store_name);

      if (options.dryRun) {
        summary.items.push({
          id: item.id,
          title: item.store_name,
          localExists,
          priority,
          action: localExists ? "would_skip_local" : "would_download",
        });
        continue;
      }

      if (options.catalogOnly) {
        summary.items.push({
          id: item.id,
          title: item.store_name,
          localExists,
          priority,
          action: "cataloged",
        });
        continue;
      }

      if (localExists) {
        summary.localCacheHits += 1;
        let indexed = false;
        if (autoIndex) {
          try {
            const parsed = parsePaperMetadata(item.store_name);
            const idxResult = await indexSinglePdf(db, {
              remoteId: item.id,
              pdfPath: canonicalPdfPath,
              title: item.store_name,
              metadata: {
                year: parsed.year,
                region: item.district || parsed.region,
                grade: item.store_grade || parsed.grade,
                subject: item.store_subject || parsed.subject,
                semester: parsed.semester,
                examType: parsed.isCompilation ? "汇编" : item.store_type || parsed.examType,
              },
            });
            if (idxResult.status === "indexed") summary.indexed += 1;
            indexed = true;
          } catch (error) {
            logger.warn("BATCH_INDEX", {
              paper: item.id,
              message: error instanceof Error ? error.message : String(error),
            });
          }
        }
        summary.items.push({
          id: item.id,
          title: item.store_name,
          localExists: true,
          priority,
          action: "local_cached",
          indexed,
        });
        continue;
      }

      if (summary.downloaded >= maxNew) {
        continue;
      }

      try {
        const { detail, pdf } = await client.fetchPdf(item.id, item.store_name, false);
        const title = detail.store_name || item.store_name || item.id;
        if (linkOutput) {
          const outputPath = path.join(config.outputDir, item.id, `${safeFileName(title) || item.id}.pdf`);
          await linkOrCopyPdf(pdf.localPath, outputPath);
        }
        summary.downloaded += 1;

        let indexed = false;
        if (autoIndex) {
          const parsed = parsePaperMetadata(title);
          const idxResult = await indexSinglePdf(db, {
            remoteId: item.id,
            pdfPath: pdf.localPath,
            title,
            metadata: {
              year: parsed.year,
              region: detail.district || parsed.region,
              grade: detail.store_grade || parsed.grade,
              subject: detail.store_subject || parsed.subject,
              semester: parsed.semester,
              examType: parsed.isCompilation ? "汇编" : detail.store_type || parsed.examType,
            },
          });
          if (idxResult.status === "indexed") summary.indexed += 1;
          indexed = true;
        }
        summary.items.push({
          id: item.id,
          title,
          localExists: true,
          priority,
          action: "downloaded",
          indexed,
        });
      } catch (error) {
        if (error instanceof StopCrawlError) {
          summary.stoppedEarly = true;
          summary.stopReason = error.message;
          logger.warn("BATCH_STOP", { paper: item.id, status: error.status, message: error.message });
          break;
        }
        summary.failed += 1;
        const message = error instanceof Error ? error.message : String(error);
        logger.warn("BATCH_PDF", { paper: item.id, saved: false, message });
        summary.items.push({
          id: item.id,
          title: item.store_name,
          localExists: false,
          priority,
          action: "failed",
          message,
        });
      }
    }
  } finally {
    summary.networkRequests = stats.requests;
    if (session) await session.close();
  }

  return summary;
}
