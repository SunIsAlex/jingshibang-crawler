import type { SqliteDatabase } from "../database/database.js";

export interface CuratedQuestionInput {
  paperRemoteId: string;
  questionNo?: string | undefined;
  sourceLabel?: string | null | undefined;
  subject?: string | null | undefined;
  grade?: string | null | undefined;
  year?: number | null | undefined;
  region?: string | null | undefined;
  questionPages?: number[] | undefined;
  answerPages?: number[] | undefined;
  tags?: string[] | undefined;
  summary: string;
  stemMarkdown: string;
  notesMarkdown?: string | null | undefined;
  verifiedBy?: string | undefined;
}

export interface CuratedQuestionRecord {
  id: number;
  paperRemoteId: string;
  questionNo: string;
  sourceLabel: string | null;
  subject: string | null;
  grade: string | null;
  year: number | null;
  region: string | null;
  questionPages: number[];
  answerPages: number[];
  tags: string[];
  summary: string;
  stemMarkdown: string;
  notesMarkdown: string | null;
  verifiedBy: string;
  createdAt: string;
  updatedAt: string;
}

export interface SearchCuratedOptions {
  subject?: string | undefined;
  grade?: string | undefined;
  region?: string | undefined;
  tag?: string | undefined;
  query?: string | undefined;
  limit?: number | undefined;
}

function safeJsonArray<T>(raw: string): T[] {
  try {
    const parsed = JSON.parse(raw) as unknown;
    return Array.isArray(parsed) ? (parsed as T[]) : [];
  } catch {
    return [];
  }
}

interface CuratedRow {
  id: number;
  paper_remote_id: string;
  question_no: string;
  source_label: string | null;
  subject: string | null;
  grade: string | null;
  year: number | null;
  region: string | null;
  question_pages_json: string;
  answer_pages_json: string;
  tags_json: string;
  summary: string;
  stem_markdown: string;
  notes_markdown: string | null;
  verified_by: string;
  created_at: string;
  updated_at: string;
}

function mapRow(row: CuratedRow): CuratedQuestionRecord {
  return {
    id: row.id,
    paperRemoteId: row.paper_remote_id,
    questionNo: row.question_no,
    sourceLabel: row.source_label,
    subject: row.subject,
    grade: row.grade,
    year: row.year,
    region: row.region,
    questionPages: safeJsonArray<number>(row.question_pages_json),
    answerPages: safeJsonArray<number>(row.answer_pages_json),
    tags: safeJsonArray<string>(row.tags_json),
    summary: row.summary,
    stemMarkdown: row.stem_markdown,
    notesMarkdown: row.notes_markdown,
    verifiedBy: row.verified_by,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
}

export function saveCuratedQuestion(
  db: SqliteDatabase,
  input: CuratedQuestionInput,
): CuratedQuestionRecord {
  const questionNo = input.questionNo ?? "";
  const timestamp = new Date().toISOString();

  db.prepare(
    `INSERT INTO curated_questions(
       paper_remote_id, question_no, source_label, subject, grade, year, region,
       question_pages_json, answer_pages_json, tags_json, summary, stem_markdown,
       notes_markdown, verified_by, created_at, updated_at
     ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
     ON CONFLICT(paper_remote_id, question_no) DO UPDATE SET
       source_label = excluded.source_label,
       subject = excluded.subject,
       grade = excluded.grade,
       year = excluded.year,
       region = excluded.region,
       question_pages_json = excluded.question_pages_json,
       answer_pages_json = excluded.answer_pages_json,
       tags_json = excluded.tags_json,
       summary = excluded.summary,
       stem_markdown = excluded.stem_markdown,
       notes_markdown = excluded.notes_markdown,
       verified_by = excluded.verified_by,
       updated_at = excluded.updated_at`,
  ).run(
    input.paperRemoteId,
    questionNo,
    input.sourceLabel ?? null,
    input.subject ?? null,
    input.grade ?? null,
    input.year ?? null,
    input.region ?? null,
    JSON.stringify(input.questionPages ?? []),
    JSON.stringify(input.answerPages ?? []),
    JSON.stringify(input.tags ?? []),
    input.summary,
    input.stemMarkdown,
    input.notesMarkdown ?? null,
    input.verifiedBy ?? "vision",
    timestamp,
    timestamp,
  );

  const row = db
    .prepare("SELECT * FROM curated_questions WHERE paper_remote_id = ? AND question_no = ?")
    .get(input.paperRemoteId, questionNo) as CuratedRow;
  return mapRow(row);
}

export function searchCuratedQuestions(
  db: SqliteDatabase,
  options: SearchCuratedOptions = {},
): CuratedQuestionRecord[] {
  const conditions: string[] = [];
  const params: unknown[] = [];
  const limit = Math.max(1, Math.min(200, options.limit ?? 20));

  if (options.subject) {
    conditions.push("subject = ?");
    params.push(options.subject);
  }
  if (options.grade) {
    conditions.push("grade = ?");
    params.push(options.grade);
  }
  if (options.region) {
    const like = `%${options.region}%`;
    conditions.push("(region LIKE ? OR source_label LIKE ?)");
    params.push(like, like);
  }
  if (options.tag) {
    conditions.push("tags_json LIKE ?");
    params.push(`%${options.tag}%`);
  }
  if (options.query) {
    const like = `%${options.query}%`;
    conditions.push(
      "(summary LIKE ? OR stem_markdown LIKE ? OR COALESCE(notes_markdown, '') LIKE ? OR tags_json LIKE ? OR COALESCE(source_label, '') LIKE ?)",
    );
    params.push(like, like, like, like, like);
  }

  const whereSql = conditions.length > 0 ? conditions.join(" AND ") : "1 = 1";
  const rows = db
    .prepare(
      `SELECT * FROM curated_questions WHERE ${whereSql} ORDER BY year DESC, updated_at DESC LIMIT ?`,
    )
    .all(...params, limit) as CuratedRow[];

  return rows.map(mapRow);
}
