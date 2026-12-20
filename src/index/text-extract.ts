import { execFile } from "node:child_process";
import fs from "node:fs/promises";
import { promisify } from "node:util";
import { PdfDocument } from "../pdf/pdf-document.js";
import { isAnswerHeading, repairPdfText } from "../pdf/text-layout.js";

const execFileAsync = promisify(execFile);

export type TextQualityLevel = "good" | "partial_formula" | "image_only";

export interface PageQualityReport {
  charCount: number;
  cjkCount: number;
  garbledRatio: number;
  textQuality: TextQualityLevel;
}

export interface AnalyzedPage {
  pageNo: number;
  rawText: string;
  searchText: string;
  charCount: number;
  cjkCount: number;
  garbledRatio: number;
  textQuality: TextQualityLevel;
  isAnswerPage: boolean;
  questionNumbers: string[];
  sourceTags: string[];
}

export interface QuestionPageMapping {
  questionNo: string;
  questionPages: number[];
  answerPages: number[];
  sourceLabel: string | null;
}

export interface AnalyzedPaper {
  pages: AnalyzedPage[];
  answerStartPage: number | null;
  questionMap: QuestionPageMapping[];
}

const explicitAnswerHeading =
  /^(?:参考答案(?:与|及)?(?:解析|详解|评分标准)?|答案(?:与|及)(?:解析|详解)|试题解析|评分标准)$/u;
const answerMarkerPattern = /【(?:答案|详解|解析|分析|点睛|解答|考点|评析|点评)】|故选\s*[A-D]/gu;
const coverInstructionPattern = /注意事项|考生须知|本试卷共/u;
const questionStartLine = /^\s*(\d{1,2})\s*[．.、](?!\d)\s*/u;
const answerStartLine = /^\s*(\d{1,2})\s*[．.、](?!\d)\s*(?:[A-D]{1,4}(?:\s|$)|【|\(|（|解|答|选|略|$)/u;
const embeddedSourcePattern = /[（(]((?:20\d{2}|19\d{2})[^）)\n]{2,35})[）)]/g;
const questionWithSourcePattern =
  /^\s*(\d{1,2})\s*[．.、](?!\d)\s*[（(]((?:20\d{2}|19\d{2})[^）)\n]{2,35})[）)]/u;
const pageFurnitureLine = /^\s*(?:第\s*\d+\s*页|共\s*\d+\s*页|[-—]?\s*\d{1,3}\s*[-—]?)\s*$/u;

export async function extractPdfPagesText(pdfPath: string): Promise<string[]> {
  try {
    const { stdout } = await execFileAsync("pdftotext", ["-enc", "UTF-8", pdfPath, "-"], {
      maxBuffer: 64 * 1024 * 1024,
      encoding: "utf8",
    });
    const pages = stdout.split("\f");
    if (pages.length > 0 && pages[pages.length - 1] === "") pages.pop();
    return pages;
  } catch (error) {
    const code = (error as NodeJS.ErrnoException).code;
    if (code !== "ENOENT") throw error;
    const buffer = await fs.readFile(pdfPath);
    const doc = await PdfDocument.open(buffer);
    try {
      const pages: string[] = [];
      for (let pageNo = 1; pageNo <= doc.pageCount; pageNo += 1) {
        const pageText = await doc.extractText(pageNo, 1);
        pages.push(pageText.lines.map((line) => line.text).join("\n"));
      }
      return pages;
    } finally {
      await doc.close();
    }
  }
}

export function normalizeForSearch(raw: string): string {
  const repaired = repairPdfText(raw);
  let out = "";
  for (const char of repaired) {
    const code = char.codePointAt(0)!;
    // Strip Private Use Area symbols (common in MathType PDFs) and non-whitespace controls.
    if (code >= 0xe000 && code <= 0xf8ff) continue;
    if (code < 0x20 && code !== 0x09 && code !== 0x0a && code !== 0x0d) continue;
    if (code === 0xfffd || code >= 0xf0000) continue;
    if (code === 0x3000) {
      out += " ";
    } else if (code >= 0xff01 && code <= 0xff5e) {
      out += String.fromCodePoint(code - 0xfee0);
    } else if (char === "−" || char === "－" || char === "–") {
      out += "-";
    } else if (char === "•" || char === "⋅") {
      out += "·";
    } else {
      out += char;
    }
  }
  return out.replace(/\s+/g, " ").trim();
}

export function analyzePageQuality(raw: string): PageQualityReport {
  let charCount = 0;
  let cjkCount = 0;
  let asciiAlnumCount = 0;
  let garbled = 0;

  for (const char of raw) {
    if (/\s/u.test(char)) continue;
    charCount += 1;
    const code = char.codePointAt(0)!;
    if (code >= 0x4e00 && code <= 0x9fff) {
      cjkCount += 1;
    } else if (
      (code >= 0x30 && code <= 0x39) ||
      (code >= 0x41 && code <= 0x5a) ||
      (code >= 0x61 && code <= 0x7a)
    ) {
      asciiAlnumCount += 1;
    }
    if (code === 0xfffd || (code >= 0xe000 && code <= 0xf8ff) || code >= 0xf0000 || code < 0x20) {
      garbled += 1;
    }
  }

  const readableCount = cjkCount + asciiAlnumCount;
  const garbledRatio = garbled / Math.max(1, charCount);
  const textQuality: TextQualityLevel =
    readableCount < 25 ? "image_only" : garbledRatio >= 0.05 ? "partial_formula" : "good";

  return { charCount, cjkCount, garbledRatio, textQuality };
}

function cleanSourceTag(rawTag: string): string {
  return normalizeForSearch(rawTag);
}

function extractSourceTags(rawText: string): string[] {
  const seen = new Set<string>();
  const tags: string[] = [];
  for (const match of rawText.matchAll(embeddedSourcePattern)) {
    const rawTag = match[1];
    if (!rawTag) continue;
    const cleaned = cleanSourceTag(rawTag);
    if (cleaned.length < 4 || seen.has(cleaned)) continue;
    seen.add(cleaned);
    tags.push(cleaned);
  }
  return tags;
}

function detectAnswerStartPage(rawPages: string[]): number | null {
  for (let index = 0; index < rawPages.length; index += 1) {
    const pageNo = index + 1;
    const raw = rawPages[index] ?? "";
    const lines = raw.split(/\r?\n/).map((line) => line.trim()).filter((line) => line.length > 0);
    const hasHeading = lines.some((line) => {
      const normalized = normalizeForSearch(line).replace(/\s+/g, "");
      return isAnswerHeading(normalized) || explicitAnswerHeading.test(normalized);
    });
    if (hasHeading) return pageNo;

    if (pageNo >= 2 && !coverInstructionPattern.test(raw)) {
      const markers = raw.match(answerMarkerPattern);
      if (markers && markers.length >= 2) return pageNo;
    }
  }
  return null;
}

function isSubstantiveLine(line: string): boolean {
  const trimmed = line.trim();
  if (!trimmed || pageFurnitureLine.test(trimmed)) return false;
  return normalizeForSearch(trimmed).length > 0;
}

export function analyzePaperPages(rawPages: string[]): AnalyzedPaper {
  const answerStartPage = detectAnswerStartPage(rawPages);
  const pages: AnalyzedPage[] = [];

  const qMap = new Map<
    string,
    { questionPages: Set<number>; answerPages: Set<number>; sourceLabel: string | null }
  >();

  const ensureEntry = (qNo: string) => {
    let entry = qMap.get(qNo);
    if (!entry) {
      entry = { questionPages: new Set(), answerPages: new Set(), sourceLabel: null };
      qMap.set(qNo, entry);
    }
    return entry;
  };

  let activeQuestionNo: string | null = null;
  let activeAnswerNo: string | null = null;

  for (let index = 0; index < rawPages.length; index += 1) {
    const pageNo = index + 1;
    const rawText = rawPages[index] ?? "";
    const searchText = normalizeForSearch(rawText);
    const quality = analyzePageQuality(rawText);
    const isAnswerPage = answerStartPage !== null && pageNo >= answerStartPage;
    const sourceTags = extractSourceTags(rawText);

    const lines = rawText.split(/\r?\n/);
    const pageQuestionNumbers: string[] = [];
    const seenOnPage = new Set<string>();
    const addQNo = (qNo: string) => {
      if (!seenOnPage.has(qNo)) {
        seenOnPage.add(qNo);
        pageQuestionNumbers.push(qNo);
      }
    };

    // Detect whether there is substantive text before the first new question number on this page.
    let sawQuestionStartOnPage = false;
    let hadTextBeforeFirstQuestion = false;

    for (const line of lines) {
      const trimmed = line.trim();
      if (!trimmed || pageFurnitureLine.test(trimmed)) continue;

      if (!isAnswerPage) {
        const match = trimmed.match(questionStartLine);
        if (match && match[1]) {
          const qNo = String(Number(match[1]));
          if (qNo !== "0") {
            if (!sawQuestionStartOnPage && hadTextBeforeFirstQuestion && activeQuestionNo) {
              ensureEntry(activeQuestionNo).questionPages.add(pageNo);
              addQNo(activeQuestionNo);
            }
            sawQuestionStartOnPage = true;
            activeQuestionNo = qNo;
            const entry = ensureEntry(qNo);
            entry.questionPages.add(pageNo);
            addQNo(qNo);

            const srcMatch = trimmed.match(questionWithSourcePattern);
            if (srcMatch && srcMatch[2] && !entry.sourceLabel) {
              entry.sourceLabel = cleanSourceTag(srcMatch[2]);
            }
            continue;
          }
        }
        if (!sawQuestionStartOnPage && isSubstantiveLine(trimmed)) {
          hadTextBeforeFirstQuestion = true;
        }
      } else {
        // Never carry question-section activeQuestionNo into answer pages.
        activeQuestionNo = null;
        const match = trimmed.match(answerStartLine);
        if (match && match[1]) {
          const qNo = String(Number(match[1]));
          if (qNo !== "0") {
            if (!sawQuestionStartOnPage && hadTextBeforeFirstQuestion && activeAnswerNo) {
              ensureEntry(activeAnswerNo).answerPages.add(pageNo);
              addQNo(activeAnswerNo);
            }
            sawQuestionStartOnPage = true;
            activeAnswerNo = qNo;
            ensureEntry(qNo).answerPages.add(pageNo);
            addQNo(qNo);
            continue;
          }
        }
        if (!sawQuestionStartOnPage && isSubstantiveLine(trimmed)) {
          hadTextBeforeFirstQuestion = true;
        }
      }
    }

    // Pure continuation page (no new question header started on this page).
    if (!sawQuestionStartOnPage && hadTextBeforeFirstQuestion) {
      if (!isAnswerPage && activeQuestionNo) {
        ensureEntry(activeQuestionNo).questionPages.add(pageNo);
        addQNo(activeQuestionNo);
      } else if (isAnswerPage && activeAnswerNo) {
        ensureEntry(activeAnswerNo).answerPages.add(pageNo);
        addQNo(activeAnswerNo);
      }
    }

    pages.push({
      pageNo,
      rawText,
      searchText,
      charCount: quality.charCount,
      cjkCount: quality.cjkCount,
      garbledRatio: quality.garbledRatio,
      textQuality: quality.textQuality,
      isAnswerPage,
      questionNumbers: pageQuestionNumbers,
      sourceTags,
    });
  }

  const questionMap: QuestionPageMapping[] = [...qMap.entries()]
    .map(([questionNo, entry]) => ({
      questionNo,
      questionPages: [...entry.questionPages].sort((a, b) => a - b),
      answerPages: [...entry.answerPages].sort((a, b) => a - b),
      sourceLabel: entry.sourceLabel,
    }))
    .sort((a, b) => Number(a.questionNo) - Number(b.questionNo));

  return { pages, answerStartPage, questionMap };
}
