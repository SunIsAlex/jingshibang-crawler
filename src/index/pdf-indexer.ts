import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import type { SqliteDatabase } from "../database/database.js";
import { routes } from "../jingshibang/routes.js";
import { pathExists } from "../utils/files.js";
import { sha256File } from "../utils/hash.js";
import { parsePaperMetadata, type ParsedPaperMetadata } from "./metadata.js";
import { analyzePaperPages, extractPdfPagesText } from "./text-extract.js";

export interface LocalPdfEntry {
  remoteId: string;
  pdfPath: string;
  titleFromOutput: string | null;
}

export interface IndexSingleInput {
  remoteId: string;
  pdfPath: string;
  title?: string | undefined;
  metadata?: Partial<ParsedPaperMetadata> | undefined;
  force?: boolean | undefined;
}

export interface IndexSingleResult {
  remoteId: string;
  title: string;
  status: "indexed" | "skipped";
  pageCount: number;
  goodPages: number;
  partialFormulaPages: number;
  imageOnlyPages: number;
  answerStartPage: number | null;
  mappedQuestions: number;
}

export interface ImageOnlyPaperInfo {
  remoteId: string;
  title: string;
  subject: string | null;
  year: number | null;
  pageCount: number;
  imageOnlyPages: number;
}

export interface IndexRunSummary {
  totalFound: number;
  indexed: number;
  skipped: number;
  failed: number;
  totalPages: number;
  goodPages: number;
  partialFormulaPages: number;
  imageOnlyPages: number;
  elapsedMs: number;
  failures: Array<{ remoteId: string; message: string }>;
  imageOnlyPapers: ImageOnlyPaperInfo[];
}

export interface IndexStats {
  totalPapers: number;
  totalPages: number;
  byQuality: Record<string, number>;
  bySubject: Array<{ subject: string; papers: number; pages: number }>;
  byYear: Array<{ year: string; papers: number; pages: number }>;
  imageOnlyPapers: ImageOnlyPaperInfo[];
}

export async function discoverLocalPdfs(options: {
  paperIds?: string[] | undefined;
  pdfDir?: string | undefined;
  outputDir?: string | undefined;
} = {}): Promise<LocalPdfEntry[]> {
  const pdfDir = options.pdfDir ?? config.pdfDir;
  const outputDir = options.outputDir ?? config.outputDir;
  const wanted = options.paperIds?.length ? new Set(options.paperIds) : null;
  const map = new Map<string, LocalPdfEntry>();

  if (await pathExists(pdfDir)) {
    const entries = await fs.readdir(pdfDir, { withFileTypes: true });
    for (const entry of entries) {
      if (!entry.isFile() || !entry.name.toLowerCase().endsWith(".pdf")) continue;
      const remoteId = entry.name.slice(0, -4);
      if (wanted && !wanted.has(remoteId)) continue;
      map.set(remoteId, {
        remoteId,
        pdfPath: path.join(pdfDir, entry.name),
        titleFromOutput: null,
      });
    }
  }

  if (await pathExists(outputDir)) {
    const entries = await fs.readdir(outputDir, { withFileTypes: true });
    for (const entry of entries) {
      if (!entry.isDirectory() || !/^\d+$/.test(entry.name)) continue;
      const remoteId = entry.name;
      if (wanted && !wanted.has(remoteId)) continue;
      const subDir = path.join(outputDir, remoteId);
      const files = await fs.readdir(subDir);
      const pdfFile = files.find((f) => f.toLowerCase().endsWith(".pdf"));
      if (!pdfFile) continue;
      const titleFromOutput = pdfFile.slice(0, -4);
      const existing = map.get(remoteId);
      if (existing) {
        existing.titleFromOutput = titleFromOutput;
      } else {
        map.set(remoteId, {
          remoteId,
          pdfPath: path.join(subDir, pdfFile),
          titleFromOutput,
        });
      }
    }
  }

  return [...map.values()].sort((a, b) => Number(a.remoteId) - Number(b.remoteId));
}

interface ExistingPaperRow {
  id: number;
  title: string;
  year: number | null;
  region: string | null;
  grade: string | null;
  subject: string | null;
  semester: string | null;
  exam_type: string | null;
}

export async function indexSinglePdf(
  db: SqliteDatabase,
  input: IndexSingleInput,
): Promise<IndexSingleResult> {
  const [pdfSha, stat] = await Promise.all([sha256File(input.pdfPath), fs.stat(input.pdfPath)]);
  const existingPaper = db
    .prepare(
      "SELECT id, title, year, region, grade, subject, semester, exam_type FROM papers WHERE remote_id = ?",
    )
    .get(input.remoteId) as ExistingPaperRow | undefined;

  const title = input.title || existingPaper?.title || input.remoteId;
  const parsed = parsePaperMetadata(title);
  const mergedMeta = {
    year: input.metadata?.year ?? existingPaper?.year ?? parsed.year,
    region: input.metadata?.region ?? existingPaper?.region ?? parsed.region,
    grade: input.metadata?.grade ?? existingPaper?.grade ?? parsed.grade,
    subject: input.metadata?.subject ?? existingPaper?.subject ?? parsed.subject,
    semester: input.metadata?.semester ?? existingPaper?.semester ?? parsed.semester,
    examType: input.metadata?.examType ?? existingPaper?.exam_type ?? parsed.examType,
  };

  if (!input.force && existingPaper) {
    const cachedStats = db
      .prepare(
        `SELECT
          COUNT(*) AS total,
          SUM(CASE WHEN pdf_sha256 = ? THEN 1 ELSE 0 END) AS matching,
          SUM(CASE WHEN text_quality = 'good' THEN 1 ELSE 0 END) AS good_pages,
          SUM(CASE WHEN text_quality = 'partial_formula' THEN 1 ELSE 0 END) AS partial_pages,
          SUM(CASE WHEN text_quality = 'image_only' THEN 1 ELSE 0 END) AS image_pages,
          MIN(CASE WHEN is_answer_page = 1 THEN page_no ELSE NULL END) AS answer_start
         FROM paper_page_texts WHERE paper_id = ?`,
      )
      .get(pdfSha, existingPaper.id) as {
      total: number;
      matching: number | null;
      good_pages: number | null;
      partial_pages: number | null;
      image_pages: number | null;
      answer_start: number | null;
    };

    if (cachedStats.total > 0 && (cachedStats.matching ?? 0) === cachedStats.total) {
      // Backfill null paper metadata without touching the page index.
      const needsMetaBackfill =
        existingPaper.title !== title ||
        (existingPaper.year === null && mergedMeta.year !== null) ||
        (existingPaper.region === null && mergedMeta.region !== null) ||
        (existingPaper.grade === null && mergedMeta.grade !== null) ||
        (existingPaper.subject === null && mergedMeta.subject !== null) ||
        (existingPaper.semester === null && mergedMeta.semester !== null) ||
        (existingPaper.exam_type === null && mergedMeta.examType !== null);
      if (needsMetaBackfill) {
        db.prepare(
          `UPDATE papers
           SET title = ?, year = ?, region = ?, grade = ?, subject = ?, semester = ?, exam_type = ?, last_seen_at = ?
           WHERE id = ?`,
        ).run(
          title,
          mergedMeta.year,
          mergedMeta.region,
          mergedMeta.grade,
          mergedMeta.subject,
          mergedMeta.semester,
          mergedMeta.examType,
          new Date().toISOString(),
          existingPaper.id,
        );
      }
      const mapped = db
        .prepare("SELECT COUNT(*) AS count FROM paper_question_map WHERE paper_id = ?")
        .get(existingPaper.id) as { count: number };
      return {
        remoteId: input.remoteId,
        title,
        status: "skipped",
        pageCount: cachedStats.total,
        goodPages: cachedStats.good_pages ?? 0,
        partialFormulaPages: cachedStats.partial_pages ?? 0,
        imageOnlyPages: cachedStats.image_pages ?? 0,
        answerStartPage: cachedStats.answer_start ?? null,
        mappedQuestions: mapped.count,
      };
    }
  }

  const rawPages = await extractPdfPagesText(input.pdfPath);
  const analyzed = analyzePaperPages(rawPages);
  const timestamp = new Date().toISOString();

  let goodPages = 0;
  let partialFormulaPages = 0;
  let imageOnlyPages = 0;
  for (const page of analyzed.pages) {
    if (page.textQuality === "good") goodPages += 1;
    else if (page.textQuality === "partial_formula") partialFormulaPages += 1;
    else imageOnlyPages += 1;
  }
  const textLayerPages = goodPages + partialFormulaPages;

  db.transaction(() => {
    let paperId: number;
    if (existingPaper) {
      paperId = existingPaper.id;
      db.prepare(
        `UPDATE papers
         SET title = ?, year = ?, region = ?, grade = ?, subject = ?, semester = ?,
             exam_type = ?, source_url = ?, last_seen_at = ?, content_hash = ?
         WHERE id = ?`,
      ).run(
        title,
        mergedMeta.year,
        mergedMeta.region,
        mergedMeta.grade,
        mergedMeta.subject,
        mergedMeta.semester,
        mergedMeta.examType,
        routes.paperDetail(input.remoteId, title),
        timestamp,
        pdfSha,
        paperId,
      );
    } else {
      const insertPaper = db
        .prepare(
          `INSERT INTO papers(remote_id, title, year, region, grade, subject, semester, exam_type, source_url, first_seen_at, last_seen_at, content_hash)
           VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .run(
          input.remoteId,
          title,
          mergedMeta.year,
          mergedMeta.region,
          mergedMeta.grade,
          mergedMeta.subject,
          mergedMeta.semester,
          mergedMeta.examType,
          routes.paperDetail(input.remoteId, title),
          timestamp,
          timestamp,
          pdfSha,
        );
      paperId = Number(insertPaper.lastInsertRowid);
    }

    db.prepare(
      `INSERT INTO paper_documents(paper_id, kind, source_url_redacted, local_path, sha256, byte_size, page_count, text_layer_pages, captured_at)
       VALUES(?, 'preview_pdf', NULL, ?, ?, ?, ?, ?, ?)
       ON CONFLICT(paper_id, kind) DO UPDATE SET
         local_path = excluded.local_path,
         sha256 = excluded.sha256,
         byte_size = excluded.byte_size,
         page_count = excluded.page_count,
         text_layer_pages = excluded.text_layer_pages,
         captured_at = excluded.captured_at`,
    ).run(paperId, input.pdfPath, pdfSha, stat.size, analyzed.pages.length, textLayerPages, timestamp);

    db.prepare(
      "DELETE FROM paper_page_fts WHERE rowid IN (SELECT id FROM paper_page_texts WHERE paper_id = ?)",
    ).run(paperId);
    db.prepare("DELETE FROM paper_page_texts WHERE paper_id = ?").run(paperId);
    db.prepare("DELETE FROM paper_question_map WHERE paper_id = ?").run(paperId);

    const insertPage = db.prepare(
      `INSERT INTO paper_page_texts(
         paper_id, page_no, pdf_sha256, raw_text, search_text, char_count, cjk_count,
         garbled_ratio, text_quality, is_answer_page, question_numbers_json, source_tags_json, indexed_at
       ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    );
    const insertFts = db.prepare(
      "INSERT INTO paper_page_fts(rowid, title, search_text, source_tags) VALUES(?, ?, ?, ?)",
    );

    for (const page of analyzed.pages) {
      const inserted = insertPage.run(
        paperId,
        page.pageNo,
        pdfSha,
        page.rawText,
        page.searchText,
        page.charCount,
        page.cjkCount,
        page.garbledRatio,
        page.textQuality,
        page.isAnswerPage ? 1 : 0,
        JSON.stringify(page.questionNumbers),
        JSON.stringify(page.sourceTags),
        timestamp,
      );
      insertFts.run(
        Number(inserted.lastInsertRowid),
        title,
        page.searchText,
        page.sourceTags.join(" "),
      );
    }

    const insertQMap = db.prepare(
      `INSERT INTO paper_question_map(paper_id, question_no, question_pages_json, answer_pages_json, source_label)
       VALUES(?, ?, ?, ?, ?)`,
    );
    for (const entry of analyzed.questionMap) {
      insertQMap.run(
        paperId,
        entry.questionNo,
        JSON.stringify(entry.questionPages),
        JSON.stringify(entry.answerPages),
        entry.sourceLabel,
      );
    }
  })();

  return {
    remoteId: input.remoteId,
    title,
    status: "indexed",
    pageCount: analyzed.pages.length,
    goodPages,
    partialFormulaPages,
    imageOnlyPages,
    answerStartPage: analyzed.answerStartPage,
    mappedQuestions: analyzed.questionMap.length,
  };
}

export async function indexLocalPdfs(
  db: SqliteDatabase,
  options: {
    paperIds?: string[] | undefined;
    subject?: string | undefined;
    force?: boolean | undefined;
    limit?: number | undefined;
    pdfDir?: string | undefined;
    outputDir?: string | undefined;
  } = {},
): Promise<IndexRunSummary> {
  const startedAt = Date.now();
  let entries = await discoverLocalPdfs({
    paperIds: options.paperIds,
    pdfDir: options.pdfDir,
    outputDir: options.outputDir,
  });

  if (options.subject) {
    const subjectFilter = options.subject;
    entries = entries.filter((entry) => {
      if (!entry.titleFromOutput) return true;
      const meta = parsePaperMetadata(entry.titleFromOutput);
      return meta.subject === subjectFilter || entry.titleFromOutput.includes(subjectFilter);
    });
  }

  if (options.limit !== undefined && options.limit > 0) {
    entries = entries.slice(0, options.limit);
  }

  const summary: IndexRunSummary = {
    totalFound: entries.length,
    indexed: 0,
    skipped: 0,
    failed: 0,
    totalPages: 0,
    goodPages: 0,
    partialFormulaPages: 0,
    imageOnlyPages: 0,
    elapsedMs: 0,
    failures: [],
    imageOnlyPapers: [],
  };

  for (const entry of entries) {
    try {
      const result = await indexSinglePdf(db, {
        remoteId: entry.remoteId,
        pdfPath: entry.pdfPath,
        ...(entry.titleFromOutput ? { title: entry.titleFromOutput } : {}),
        ...(options.force ? { force: true } : {}),
      });
      if (result.status === "indexed") summary.indexed += 1;
      else summary.skipped += 1;
      summary.totalPages += result.pageCount;
      summary.goodPages += result.goodPages;
      summary.partialFormulaPages += result.partialFormulaPages;
      summary.imageOnlyPages += result.imageOnlyPages;

      if (result.imageOnlyPages > 0) {
        const meta = parsePaperMetadata(result.title);
        summary.imageOnlyPapers.push({
          remoteId: result.remoteId,
          title: result.title,
          subject: meta.subject,
          year: meta.year,
          pageCount: result.pageCount,
          imageOnlyPages: result.imageOnlyPages,
        });
      }
    } catch (error) {
      summary.failed += 1;
      summary.failures.push({
        remoteId: entry.remoteId,
        message: error instanceof Error ? error.message : String(error),
      });
    }
  }

  summary.imageOnlyPapers.sort((a, b) => b.imageOnlyPages - a.imageOnlyPages);
  summary.elapsedMs = Date.now() - startedAt;
  return summary;
}

export function getIndexStats(
  db: SqliteDatabase,
  options: { subject?: string | undefined } = {},
): IndexStats {
  const whereClause = options.subject ? "WHERE p.subject = ?" : "";
  const params = options.subject ? [options.subject] : [];

  const totals = db
    .prepare(
      `SELECT COUNT(DISTINCT ppt.paper_id) AS papers, COUNT(*) AS pages
       FROM paper_page_texts ppt
       JOIN papers p ON p.id = ppt.paper_id
       ${whereClause}`,
    )
    .get(...params) as { papers: number; pages: number };

  const qualityRows = db
    .prepare(
      `SELECT ppt.text_quality AS quality, COUNT(*) AS count
       FROM paper_page_texts ppt
       JOIN papers p ON p.id = ppt.paper_id
       ${whereClause}
       GROUP BY ppt.text_quality`,
    )
    .all(...params) as Array<{ quality: string; count: number }>;

  const byQuality: Record<string, number> = { good: 0, partial_formula: 0, image_only: 0 };
  for (const row of qualityRows) {
    byQuality[row.quality] = row.count;
  }

  const bySubject = db
    .prepare(
      `SELECT COALESCE(p.subject, '未分类') AS subject,
              COUNT(DISTINCT ppt.paper_id) AS papers,
              COUNT(*) AS pages
       FROM paper_page_texts ppt
       JOIN papers p ON p.id = ppt.paper_id
       ${whereClause}
       GROUP BY COALESCE(p.subject, '未分类')
       ORDER BY papers DESC`,
    )
    .all(...params) as Array<{ subject: string; papers: number; pages: number }>;

  const byYear = db
    .prepare(
      `SELECT COALESCE(CAST(p.year AS TEXT), '未知') AS year,
              COUNT(DISTINCT ppt.paper_id) AS papers,
              COUNT(*) AS pages
       FROM paper_page_texts ppt
       JOIN papers p ON p.id = ppt.paper_id
       ${whereClause}
       GROUP BY COALESCE(CAST(p.year AS TEXT), '未知')
       ORDER BY year DESC`,
    )
    .all(...params) as Array<{ year: string; papers: number; pages: number }>;

  const imageOnlyPapers = db
    .prepare(
      `SELECT p.remote_id AS remoteId,
              p.title AS title,
              p.subject AS subject,
              p.year AS year,
              COUNT(*) AS pageCount,
              SUM(CASE WHEN ppt.text_quality = 'image_only' THEN 1 ELSE 0 END) AS imageOnlyPages
       FROM paper_page_texts ppt
       JOIN papers p ON p.id = ppt.paper_id
       ${whereClause}
       GROUP BY ppt.paper_id
       HAVING imageOnlyPages > 0
       ORDER BY imageOnlyPages DESC, p.year DESC`,
    )
    .all(...params) as ImageOnlyPaperInfo[];

  return {
    totalPapers: totals.papers,
    totalPages: totals.pages,
    byQuality,
    bySubject,
    byYear,
    imageOnlyPapers,
  };
}
