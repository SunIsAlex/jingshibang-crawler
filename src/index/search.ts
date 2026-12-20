import { execFile } from "node:child_process";
import fs from "node:fs/promises";
import path from "node:path";
import { promisify } from "node:util";
import { config } from "../config.js";
import type { SqliteDatabase } from "../database/database.js";
import { ensureDir, pathExists } from "../utils/files.js";
import { normalizeForSearch } from "./text-extract.js";

const execFileAsync = promisify(execFile);

export interface SearchPagesOptions {
  query?: string | undefined;
  regex?: string | undefined;
  mustMatch?: string | undefined;
  subject?: string | undefined;
  grade?: string | undefined;
  region?: string | undefined;
  year?: number | undefined;
  minYear?: number | undefined;
  maxYear?: number | undefined;
  examType?: string | undefined;
  paper?: string | undefined;
  scope?: "all" | "question" | "answer" | undefined;
  compilationsOnly?: boolean | undefined;
  limit?: number | undefined;
}

export interface MatchedQuestionRef {
  questionNo: string;
  sourceLabel: string | null;
  questionPages: number[];
  answerPages: number[];
}

export interface SearchPageHit {
  paperId: string;
  title: string;
  year: number | null;
  region: string | null;
  grade: string | null;
  subject: string | null;
  examType: string | null;
  pdfPath: string | null;
  pageNo: number;
  isAnswerPage: boolean;
  textQuality: string;
  score: number;
  pairedPages: number[];
  sourceTags: string[];
  questionNumbers: string[];
  matchedQuestions: MatchedQuestionRef[];
  matchedClauses: string[];
  snippets: string[];
}

export interface SearchPagesResult {
  query: string | null;
  regex: string | null;
  totalMatched: number;
  returned: number;
  elapsedMs: number;
  unreadableWarning: {
    papersWithImageOnlyPages: number;
    samplePapers: Array<{ paperId: string; title: string; imageOnlyPages: number }>;
  };
  hits: SearchPageHit[];
}

export interface RenderedPageInfo {
  paper: string;
  pageNo: number;
  imagePath: string;
  byteSize: number;
}

export function parseQueryClauses(query: string): string[][] {
  const clauses: string[][] = [];
  for (const branch of query.split("|")) {
    const terms = branch
      .split(/[+\s]+/u)
      .map((term) => normalizeForSearch(term))
      .filter((term) => term.length > 0);
    if (terms.length > 0) clauses.push(terms);
  }
  return clauses;
}

function escapeFtsPhrase(term: string): string {
  return `"${term.replace(/"/g, '""')}"`;
}

function compileUserRegex(pattern: string): RegExp {
  try {
    return new RegExp(pattern, "giu");
  } catch {
    return new RegExp(pattern, "gi");
  }
}

function buildMetadataWhere(options: SearchPagesOptions): { sql: string; params: unknown[] } {
  const conditions: string[] = [];
  const params: unknown[] = [];

  if (options.subject) {
    conditions.push("p.subject = ?");
    params.push(options.subject);
  }
  if (options.grade) {
    conditions.push("p.grade = ?");
    params.push(options.grade);
  }
  if (options.region) {
    const like = `%${options.region}%`;
    conditions.push("(p.region LIKE ? OR p.title LIKE ? OR ppt.source_tags_json LIKE ?)");
    params.push(like, like, like);
  }
  if (options.year !== undefined) {
    conditions.push("(p.year = ? OR p.title LIKE ?)");
    params.push(options.year, `%${options.year}%`);
  }
  if (options.minYear !== undefined) {
    conditions.push("p.year >= ?");
    params.push(options.minYear);
  }
  if (options.maxYear !== undefined) {
    conditions.push("p.year <= ?");
    params.push(options.maxYear);
  }
  if (options.examType) {
    const like = `%${options.examType}%`;
    conditions.push("(p.exam_type LIKE ? OR p.title LIKE ? OR ppt.source_tags_json LIKE ?)");
    params.push(like, like, like);
  }
  if (options.paper) {
    conditions.push("p.remote_id = ?");
    params.push(options.paper);
  }
  if (options.scope === "question") {
    conditions.push("ppt.is_answer_page = 0");
  } else if (options.scope === "answer") {
    conditions.push("ppt.is_answer_page = 1");
  }
  if (options.compilationsOnly) {
    conditions.push("(p.exam_type = '汇编' OR p.title LIKE '%汇编%' OR p.title LIKE '%章节综合%')");
  }

  return {
    sql: conditions.length > 0 ? conditions.join(" AND ") : "1 = 1",
    params,
  };
}

function buildPaperOnlyWhere(options: SearchPagesOptions): { sql: string; params: unknown[] } {
  const conditions: string[] = [];
  const params: unknown[] = [];

  if (options.subject) {
    conditions.push("p.subject = ?");
    params.push(options.subject);
  }
  if (options.grade) {
    conditions.push("p.grade = ?");
    params.push(options.grade);
  }
  if (options.region) {
    const like = `%${options.region}%`;
    conditions.push("(p.region LIKE ? OR p.title LIKE ?)");
    params.push(like, like);
  }
  if (options.year !== undefined) {
    conditions.push("(p.year = ? OR p.title LIKE ?)");
    params.push(options.year, `%${options.year}%`);
  }
  if (options.minYear !== undefined) {
    conditions.push("p.year >= ?");
    params.push(options.minYear);
  }
  if (options.maxYear !== undefined) {
    conditions.push("p.year <= ?");
    params.push(options.maxYear);
  }
  if (options.examType) {
    const like = `%${options.examType}%`;
    conditions.push("(p.exam_type LIKE ? OR p.title LIKE ?)");
    params.push(like, like);
  }
  if (options.paper) {
    conditions.push("p.remote_id = ?");
    params.push(options.paper);
  }
  if (options.compilationsOnly) {
    conditions.push("(p.exam_type = '汇编' OR p.title LIKE '%汇编%' OR p.title LIKE '%章节综合%')");
  }

  return {
    sql: conditions.length > 0 ? conditions.join(" AND ") : "1 = 1",
    params,
  };
}

interface CandidateRow {
  id: number;
  paper_id: number;
  remote_id: string;
  title: string;
  year: number | null;
  region: string | null;
  grade: string | null;
  subject: string | null;
  exam_type: string | null;
  pdf_path: string | null;
  page_no: number;
  is_answer_page: number;
  text_quality: string;
  raw_text: string;
  search_text: string;
  question_numbers_json: string;
  source_tags_json: string;
}

function safeJsonArray<T>(raw: string): T[] {
  try {
    const parsed = JSON.parse(raw) as unknown;
    return Array.isArray(parsed) ? (parsed as T[]) : [];
  } catch {
    return [];
  }
}

function extractSnippets(text: string, needles: string[], regex: RegExp | null): string[] {
  const source = text.replace(/\s+/g, " ").trim();
  if (!source) return [];
  const lower = source.toLowerCase();
  const spans: Array<{ start: number; end: number }> = [];

  for (const needle of needles) {
    const idx = lower.indexOf(needle.toLowerCase());
    if (idx !== -1) {
      spans.push({
        start: Math.max(0, idx - 45),
        end: Math.min(source.length, idx + needle.length + 75),
      });
    }
    if (spans.length >= 2) break;
  }

  if (spans.length < 2 && regex) {
    regex.lastIndex = 0;
    const match = regex.exec(source);
    if (match) {
      spans.push({
        start: Math.max(0, match.index - 45),
        end: Math.min(source.length, match.index + match[0].length + 75),
      });
    }
  }

  if (spans.length === 0) {
    return [source.slice(0, 120)];
  }

  // Merge overlapping snippets and return at most 2.
  const merged: Array<{ start: number; end: number }> = [];
  for (const span of spans.sort((a, b) => a.start - b.start)) {
    const prev = merged[merged.length - 1];
    if (prev && span.start <= prev.end + 10) {
      prev.end = Math.max(prev.end, span.end);
    } else {
      merged.push({ ...span });
    }
  }

  return merged.slice(0, 2).map((span) => {
    const prefix = span.start > 0 ? "…" : "";
    const suffix = span.end < source.length ? "…" : "";
    return `${prefix}${source.slice(span.start, span.end)}${suffix}`;
  });
}

function countRegexMatches(regex: RegExp, text: string): number {
  regex.lastIndex = 0;
  let count = 0;
  let match: RegExpExecArray | null;
  while ((match = regex.exec(text)) !== null) {
    count += 1;
    if (count >= 10) break;
    if (match[0].length === 0) {
      regex.lastIndex += 1;
    }
  }
  return count;
}

function loadQuestionPairing(
  db: SqliteDatabase,
  paperId: number,
  pageNo: number,
  isAnswerPage: boolean,
  questionNumbers: string[],
): { pairedPages: number[]; matchedQuestions: MatchedQuestionRef[] } {
  const rows = db
    .prepare(
      `SELECT question_no, question_pages_json, answer_pages_json, source_label
       FROM paper_question_map WHERE paper_id = ?`,
    )
    .all(paperId) as Array<{
    question_no: string;
    question_pages_json: string;
    answer_pages_json: string;
    source_label: string | null;
  }>;

  const qNumSet = new Set(questionNumbers);
  const matchedQuestions: MatchedQuestionRef[] = [];
  const pairedSet = new Set<number>();

  for (const row of rows) {
    const questionPages = safeJsonArray<number>(row.question_pages_json);
    const answerPages = safeJsonArray<number>(row.answer_pages_json);
    const hitOnThisPage =
      qNumSet.has(row.question_no) ||
      questionPages.includes(pageNo) ||
      answerPages.includes(pageNo);
    if (!hitOnThisPage) continue;

    matchedQuestions.push({
      questionNo: row.question_no,
      sourceLabel: row.source_label,
      questionPages,
      answerPages,
    });

    const targets = isAnswerPage ? questionPages : answerPages;
    for (const p of targets) pairedSet.add(p);
  }

  return {
    pairedPages: [...pairedSet].sort((a, b) => a - b),
    matchedQuestions: matchedQuestions.sort((a, b) => Number(a.questionNo) - Number(b.questionNo)),
  };
}

export function searchIndexedPages(
  db: SqliteDatabase,
  options: SearchPagesOptions,
): SearchPagesResult {
  const startedAt = Date.now();
  const limit = Math.max(1, Math.min(200, options.limit ?? 20));
  const clauses = options.query ? parseQueryClauses(options.query) : [];
  const mustTerms = options.mustMatch
    ? options.mustMatch
        .split(/[,，\s]+/u)
        .map((t) => normalizeForSearch(t))
        .filter((t) => t.length > 0)
    : [];
  const regex = options.regex ? compileUserRegex(options.regex) : null;
  const metaWhere = buildMetadataWhere(options);

  let candidateIds: Set<number> | null = null;
  if (clauses.length > 0) {
    candidateIds = new Set<number>();
    for (const terms of clauses) {
      const ftsTerms = terms.filter((t) => t.length >= 3);
      const shortTerms = terms.filter((t) => t.length < 3);

      const clauseConds: string[] = [metaWhere.sql];
      const clauseParams: unknown[] = [...metaWhere.params];
      let fromSql =
        "FROM paper_page_texts ppt JOIN papers p ON p.id = ppt.paper_id";

      if (ftsTerms.length > 0) {
        fromSql =
          "FROM paper_page_fts fts JOIN paper_page_texts ppt ON ppt.id = fts.rowid JOIN papers p ON p.id = ppt.paper_id";
        clauseConds.push("paper_page_fts MATCH ?");
        clauseParams.push(ftsTerms.map(escapeFtsPhrase).join(" AND "));
      }

      for (const term of shortTerms) {
        clauseConds.push("(ppt.search_text LIKE ? OR p.title LIKE ? OR ppt.source_tags_json LIKE ?)");
        const like = `%${term}%`;
        clauseParams.push(like, like, like);
      }

      const rows = db
        .prepare(`SELECT ppt.id ${fromSql} WHERE ${clauseConds.join(" AND ")}`)
        .all(...clauseParams) as Array<{ id: number }>;
      for (const row of rows) candidateIds.add(row.id);
    }
  }

  let rows: CandidateRow[];
  if (candidateIds !== null) {
    if (candidateIds.size === 0) {
      rows = [];
    } else {
      const ids = [...candidateIds];
      rows = [];
      // Chunk IN (...) lists to stay well under SQLite variable limits.
      const chunkSize = 500;
      for (let i = 0; i < ids.length; i += chunkSize) {
        const chunk = ids.slice(i, i + chunkSize);
        const placeholders = chunk.map(() => "?").join(",");
        const part = db
          .prepare(
            `SELECT ppt.id, ppt.paper_id, p.remote_id, p.title, p.year, p.region, p.grade,
                    p.subject, p.exam_type, pd.local_path AS pdf_path,
                    ppt.page_no, ppt.is_answer_page, ppt.text_quality, ppt.raw_text,
                    ppt.search_text, ppt.question_numbers_json, ppt.source_tags_json
             FROM paper_page_texts ppt
             JOIN papers p ON p.id = ppt.paper_id
             LEFT JOIN paper_documents pd ON pd.paper_id = p.id AND pd.kind = 'preview_pdf'
             WHERE ppt.id IN (${placeholders})`,
          )
          .all(...chunk) as CandidateRow[];
        rows.push(...part);
      }
    }
  } else {
    rows = db
      .prepare(
        `SELECT ppt.id, ppt.paper_id, p.remote_id, p.title, p.year, p.region, p.grade,
                p.subject, p.exam_type, pd.local_path AS pdf_path,
                ppt.page_no, ppt.is_answer_page, ppt.text_quality, ppt.raw_text,
                ppt.search_text, ppt.question_numbers_json, ppt.source_tags_json
         FROM paper_page_texts ppt
         JOIN papers p ON p.id = ppt.paper_id
         LEFT JOIN paper_documents pd ON pd.paper_id = p.id AND pd.kind = 'preview_pdf'
         WHERE ${metaWhere.sql}`,
      )
      .all(...metaWhere.params) as CandidateRow[];
  }

  const scored: Array<{ row: CandidateRow; score: number; matchedClauses: string[]; matchedTerms: string[]; sourceTags: string[]; questionNumbers: string[] }> = [];

  for (const row of rows) {
    const sourceTags = safeJsonArray<string>(row.source_tags_json);
    const haystack = `${row.title}\n${sourceTags.join(" ")}\n${row.search_text}`;
    const haystackLower = haystack.toLowerCase();

    if (mustTerms.length > 0 && !mustTerms.every((t) => haystackLower.includes(t.toLowerCase()))) {
      continue;
    }

    let regexHits = 0;
    if (regex) {
      regexHits = countRegexMatches(regex, row.search_text);
      if (regexHits === 0) continue;
    }

    const matchedClauses: string[] = [];
    const matchedTermsSet = new Set<string>();
    let score = 0;

    for (const terms of clauses) {
      const allPresent = terms.every((t) => haystackLower.includes(t.toLowerCase()));
      if (!allPresent) continue;
      matchedClauses.push(terms.join("+"));
      score += 10;
      if (terms.length > 1) score += 4 * terms.length;
      for (const term of terms) matchedTermsSet.add(term);
    }

    if (clauses.length > 0 && matchedClauses.length === 0) continue;

    if (regexHits > 0) {
      score += Math.min(24, regexHits * 8);
    }

    const headerLower = `${row.title} ${sourceTags.join(" ")}`.toLowerCase();
    if (options.region && headerLower.includes(options.region.toLowerCase())) {
      score += 5;
    }
    for (const term of matchedTermsSet) {
      if (headerLower.includes(term.toLowerCase())) {
        score += 5;
        break;
      }
    }

    if (row.exam_type === "汇编" || /汇编|章节综合/u.test(row.title)) {
      score += 3;
    }

    scored.push({
      row,
      score,
      matchedClauses,
      matchedTerms: [...matchedTermsSet],
      sourceTags,
      questionNumbers: safeJsonArray<string>(row.question_numbers_json),
    });
  }

  scored.sort((a, b) => {
    if (b.score !== a.score) return b.score - a.score;
    const yearDiff = (b.row.year ?? 0) - (a.row.year ?? 0);
    if (yearDiff !== 0) return yearDiff;
    return a.row.page_no - b.row.page_no;
  });

  const hits: SearchPageHit[] = scored.slice(0, limit).map((item) => {
    const isAnswerPage = item.row.is_answer_page === 1;
    const { pairedPages, matchedQuestions } = loadQuestionPairing(
      db,
      item.row.paper_id,
      item.row.page_no,
      isAnswerPage,
      item.questionNumbers,
    );
    const snippetSource = item.row.search_text || item.row.raw_text;
    const snippets = extractSnippets(snippetSource, [...item.matchedTerms, ...mustTerms], regex);

    return {
      paperId: item.row.remote_id,
      title: item.row.title,
      year: item.row.year,
      region: item.row.region,
      grade: item.row.grade,
      subject: item.row.subject,
      examType: item.row.exam_type,
      pdfPath: item.row.pdf_path,
      pageNo: item.row.page_no,
      isAnswerPage,
      textQuality: item.row.text_quality,
      score: item.score,
      pairedPages,
      sourceTags: item.sourceTags,
      questionNumbers: item.questionNumbers,
      matchedQuestions,
      matchedClauses: item.matchedClauses,
      snippets,
    };
  });

  const paperOnlyWhere = buildPaperOnlyWhere(options);
  const unreadableRows = db
    .prepare(
      `SELECT p.remote_id AS paperId,
              p.title AS title,
              SUM(CASE WHEN ppt.text_quality = 'image_only' THEN 1 ELSE 0 END) AS imageOnlyPages
       FROM paper_page_texts ppt
       JOIN papers p ON p.id = ppt.paper_id
       WHERE ${paperOnlyWhere.sql}
       GROUP BY ppt.paper_id
       HAVING imageOnlyPages > 0
       ORDER BY imageOnlyPages DESC`,
    )
    .all(...paperOnlyWhere.params) as Array<{
    paperId: string;
    title: string;
    imageOnlyPages: number;
  }>;

  return {
    query: options.query ?? null,
    regex: options.regex ?? null,
    totalMatched: scored.length,
    returned: hits.length,
    elapsedMs: Date.now() - startedAt,
    unreadableWarning: {
      papersWithImageOnlyPages: unreadableRows.length,
      samplePapers: unreadableRows.slice(0, 5),
    },
    hits,
  };
}

export async function renderPdfPages(
  db: SqliteDatabase,
  options: {
    paper: string;
    pages: number[];
    dpi?: number | undefined;
    outDir?: string | undefined;
  },
): Promise<RenderedPageInfo[]> {
  const docRow = db
    .prepare(
      `SELECT pd.local_path
       FROM paper_documents pd
       JOIN papers p ON p.id = pd.paper_id
       WHERE p.remote_id = ? AND pd.kind = 'preview_pdf'`,
    )
    .get(options.paper) as { local_path: string } | undefined;

  let pdfPath = docRow?.local_path;
  if (!pdfPath || !(await pathExists(pdfPath))) {
    const candidate = path.join(config.pdfDir, `${options.paper}.pdf`);
    if (await pathExists(candidate)) {
      pdfPath = candidate;
    } else {
      throw new Error(`PDF not found locally for paper ${options.paper}`);
    }
  }

  const dpi = Math.max(72, Math.min(400, options.dpi ?? 160));
  const outDir = options.outDir ?? path.join(config.cacheDir, "rendered", options.paper);
  await ensureDir(outDir);

  const uniquePages = [...new Set(options.pages.filter((p) => Number.isInteger(p) && p > 0))].sort(
    (a, b) => a - b,
  );
  if (uniquePages.length === 0) {
    throw new Error("No valid page numbers provided to render-pages");
  }

  const results: RenderedPageInfo[] = [];
  for (const pageNo of uniquePages) {
    const prefix = path.join(outDir, `p${String(pageNo).padStart(3, "0")}`);
    await execFileAsync("pdftoppm", [
      "-png",
      "-r",
      String(dpi),
      "-f",
      String(pageNo),
      "-l",
      String(pageNo),
      pdfPath,
      prefix,
    ]);
    const files = await fs.readdir(outDir);
    const matchName = files
      .filter((f) => f.startsWith(`p${String(pageNo).padStart(3, "0")}-`) && f.endsWith(".png"))
      .sort()
      .pop();
    if (!matchName) {
      throw new Error(`pdftoppm did not produce PNG for paper ${options.paper} page ${pageNo}`);
    }
    const imagePath = path.resolve(path.join(outDir, matchName));
    const stat = await fs.stat(imagePath);
    results.push({
      paper: options.paper,
      pageNo,
      imagePath,
      byteSize: stat.size,
    });
  }

  return results;
}
