import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import { PdfDocument } from "../pdf/pdf-document.js";
import type { PdfPageText, PdfTextLine } from "../pdf/text-layout.js";
import { atomicWrite, ensureDir, pathExists } from "../utils/files.js";
import type { EnglishPaperManifestItem, PaperTier } from "./batch-crawler.js";

export type TargetQuestionCategory = "best_title" | "main_idea" | "author_purpose";

export interface ReadingOptions {
  A: string;
  B: string;
  C: string;
  D: string;
}

export interface ParsedReadingQuestion {
  questionNo: number;
  stem: string;
  options: ReadingOptions;
}

export interface ParsedReadingPassage {
  passageLabel: "A" | "B" | "C" | "D";
  passageTitle: string | null;
  paragraphs: string[];
  passageText: string;
  questions: ParsedReadingQuestion[];
}

export interface TargetReadingQuestion {
  questionNo: number;
  stem: string;
  options: ReadingOptions;
  category: TargetQuestionCategory;
  categoryLabel: "最佳标题" | "主旨大意" | "写作目的";
  answer: "A" | "B" | "C" | "D" | null;
  explanation: string | null;
}

export interface ExtractedReadingPassageItem {
  id: string;
  paperId: string;
  paperTitle: string;
  tier: PaperTier;
  year: number | null;
  passageLabel: "A" | "B" | "C" | "D";
  passageTitle: string | null;
  paragraphs: string[];
  passageText: string;
  passageOverview: string | null;
  questions: TargetReadingQuestion[];
}

export interface TitleMainIdeaDataset {
  generatedAt: string;
  stats: {
    totalManifestPapers: number;
    usableTextLayerPapers: number;
    parsedPapers: number;
    papersWithTargetQuestions: number;
    totalPassages: number;
    totalQuestions: number;
    duplicatesRemoved: number;
    byCategory: Record<TargetQuestionCategory, number>;
    byTier: Record<PaperTier, number>;
    answeredQuestions: number;
    answerCoverageRate: number;
    withExplanationQuestions: number;
  };
  skippedPapers: Array<{ id: string; title: string; reason: string }>;
  items: ExtractedReadingPassageItem[];
}

export interface PaperAnswerData {
  answers: Map<number, "A" | "B" | "C" | "D">;
  explanations: Map<number, string>;
  overviews: Array<{ minQ: number; maxQ: number; text: string }>;
}

const CATEGORY_LABELS: Record<TargetQuestionCategory, "最佳标题" | "主旨大意" | "写作目的"> = {
  best_title: "最佳标题",
  main_idea: "主旨大意",
  author_purpose: "写作目的",
};

const TIER_ORDER: Record<PaperTier, number> = {
  gaokao: 1,
  mock2: 2,
  mock1: 3,
  term: 4,
  school: 5,
};

const PASSAGE_LABELS: Array<"A" | "B" | "C" | "D"> = ["A", "B", "C", "D"];

/** Clean PUA bullets, form feeds, and control chars in a single line. */
export function normalizeLineText(raw: string): string {
  let out = raw.replace(/\f/g, " ");
  // Map common PDF PUA bullet glyphs to standard bullet
  out = out.replace(/[\uF06C\uF09F\uF0A7\uF0B7\uF0D8\uF0FC\uE000-\uF8FF]/g, (ch) => {
    const code = ch.codePointAt(0)!;
    if (code === 0xf06c || code === 0xf09f || code === 0xf0a7 || code === 0xf0b7 || code === 0xf0d8 || code === 0xf0fc) {
      return "• ";
    }
    return "";
  });
  return out.replace(/[\u0000-\u0008\u000B-\u001F\u007F]/g, "").replace(/\s+/g, " ").trim();
}

const HEADER_FOOTER_TEXT_RE =
  /^(?:第\s*\d+\s*页\s*[/／]?\s*共\s*\d+\s*页|.*试卷\s*第\s*\d+\s*页.*|[-—]?\s*\d{1,3}\s*[-—]?|绝密★启用前.*|关注.*(?:公众号|微信).*|更多(?:资料|试卷).*|20\d{2}\s*(?:北京|全国|新课标).*(?:高考|一模|二模|期末|期中|联考|月考)?(?:真题)?(?:\s*英语)?|高三英语(?:试卷)?(?:\s*20\d{2}\.\d+)?)$/;

export function isPageFurnitureLine(line: PdfTextLine, pageHeight: number): boolean {
  const txt = line.text.trim();
  if (!txt) return true;
  if (/^第\s*\d+\s*页\s*[/／]?\s*共\s*\d+\s*页$/.test(txt)) return true;
  if (/^(?:英语)?试卷\s*第\s*\d+\s*页/.test(txt)) return true;
  if (line.top < pageHeight * 0.085 || line.bottom > pageHeight * 0.905) {
    if (HEADER_FOOTER_TEXT_RE.test(txt)) return true;
    if (/^\d{1,2}\s*[/／]\s*\d{1,2}$/.test(txt)) return true;
  }
  return false;
}

export interface CleanedLine extends PdfTextLine {
  pageNo: number;
  pageWidth: number;
  pageHeight: number;
}

export async function extractCleanedPages(pdfBuffer: Buffer): Promise<{ pages: PdfPageText[]; lines: CleanedLine[] }> {
  const doc = await PdfDocument.open(pdfBuffer);
  try {
    const pages: PdfPageText[] = [];
    const lines: CleanedLine[] = [];
    for (let p = 1; p <= doc.pageCount; p += 1) {
      const pageText = await doc.extractText(p, 1.0);
      const cleanedLines: PdfTextLine[] = [];
      for (const line of pageText.lines) {
        const text = normalizeLineText(line.text);
        if (!text) continue;
        const normalizedLine: PdfTextLine = { ...line, text };
        if (isPageFurnitureLine(normalizedLine, pageText.height)) continue;
        cleanedLines.push(normalizedLine);
        lines.push({
          ...normalizedLine,
          pageNo: p,
          pageWidth: pageText.width,
          pageHeight: pageText.height,
        });
      }
      pages.push({ ...pageText, lines: cleanedLines });
    }
    return { pages, lines };
  } finally {
    await doc.close();
  }
}

const ANSWER_SECTION_START_RE =
  /^(?:参考答案(?:与|及)?(?:解析|详解)?|答案(?:与|及)解析|高三英语参考答案.*|20\d{2}\s*.*?(?:参考答案|答案与解析)|（一）参考答案速查)$/;

const READING_SECTION_HEADING_RE =
  /^(?:第[二三]部分|[二三]、)\s*[：:_—\s]*阅读(?:理解)?(?:\s*[（(].*)?$/;

const SECTION2_HEADING_RE =
  /^(?:第二节(?:\s|$|[（(：:，,])|根据短文内容[，,]从短文后的(?:七个?|7\s*个)?选项中选出|阅读下面短文[，,]从短文后的选项中选出)/;

const AFTER_READING_SECTION_RE =
  /^(?:第[三四五六]部分|[三四五六]、)\s*[：:_—\s]*(?:语言|知识|书面|写作|单项|语法|完形|阅读表达)|^阅读下面?短文[，,]根据题目要求用英文回答/;

const INSTRUCTION_LINE_RE =
  /^(?:第一节(?:\s|$|[（(：:])|阅读下列短文[，,]|项涂黑[。.]?$|在答题卡上将该项涂黑|并在答题卡上将该|答题卡指定区域作答|（共\s*\d+\s*小题|共\s*\d+\s*分[）)]?$)/;

export function findAnswerStartIndex(lines: CleanedLine[]): number {
  for (let i = 0; i < lines.length; i += 1) {
    const txt = lines[i]!.text.trim();
    if (ANSWER_SECTION_START_RE.test(txt)) {
      return i;
    }
  }
  return -1;
}

export function extractReadingSection1Lines(lines: CleanedLine[], answerStartIdx: number): CleanedLine[] {
  const examEndIdx = answerStartIdx >= 0 ? answerStartIdx : lines.length;
  let startIdx = -1;
  for (let i = 0; i < examEndIdx; i += 1) {
    if (READING_SECTION_HEADING_RE.test(lines[i]!.text.trim())) {
      startIdx = i + 1;
      break;
    }
  }
  if (startIdx < 0) return [];

  const result: CleanedLine[] = [];
  for (let i = startIdx; i < examEndIdx; i += 1) {
    const txt = lines[i]!.text.trim();
    if (SECTION2_HEADING_RE.test(txt) || AFTER_READING_SECTION_RE.test(txt)) {
      break;
    }
    if (INSTRUCTION_LINE_RE.test(txt)) continue;
    // Handle multi-line instruction continuation like "中，选出最佳选项，并在答题卡上将该项涂黑。" or "（共 14 小题..."
    if (/^[（(]共\s*\d+\s*小题/.test(txt)) continue;
    if (/^(?:A、B、C、D|A、B、C\s*和\s*D)/.test(txt) && txt.length < 40) continue;
    if (/^(?:中[，,])?(?:四个选项中|选出最佳选项|并在答题卡上|答题卡)/.test(txt)) continue;
    if (result.length === 0 && !/[A-Za-z]/.test(txt)) continue;
    result.push(lines[i]!);
  }
  return result;
}

const KNOWN_ABBREV_END_RE =
  /(?:e\.g|i\.e|etc|vs|U\.S|U\.K|Mr|Mrs|Ms|Dr|Prof|St|Jr|Sr|No|Fig|Vol|Jan|Feb|Mar|Apr|Aug|Sept|Oct|Nov|Dec|a\.m|p\.m|A\.M|P\.M|et al)\.?$/i;

/** Fix missing spaces after sentence-ending punctuation caused by PDF font switches (e.g. `found.Study`, `opposite.My`). */
export function cleanEnglishProse(text: string): string {
  let out = text.replace(/\s+/g, " ").trim();
  // Insert space when lowercase word ends with .!? followed immediately by TitleCase word or "I " (not URL/domain/abbrev)
  out = out.replace(/([a-z]{2,})([.!?])([A-Z][a-z]+|I(?=\s|$))/g, (full, before, punct, after) => {
    if (KNOWN_ABBREV_END_RE.test(before)) return full;
    if (/^(?:com|org|edu|gov|net|uk|cn|html|pdf)$/i.test(after)) return full;
    return `${before}${punct} ${after}`;
  });
  // Clean excessive underscores in question blanks to standard `______`
  out = out.replace(/_{4,}/g, "______");
  return out.trim();
}

export function joinLinesIntoParagraphs(lines: CleanedLine[]): string[] {
  if (lines.length === 0) return [];
  const lefts = lines.map((l) => l.left).sort((a, b) => a - b);
  const bodyLeft = lefts[Math.floor(lefts.length * 0.25)] ?? 54;

  // Estimate normal line step on the same page
  const gaps: number[] = [];
  for (let i = 1; i < lines.length; i += 1) {
    if (lines[i]!.pageNo === lines[i - 1]!.pageNo) {
      const g = lines[i]!.top - lines[i - 1]!.top;
      if (g > 8 && g < 45) gaps.push(g);
    }
  }
  gaps.sort((a, b) => a - b);
  const medianStep = gaps.length > 0 ? gaps[Math.floor(gaps.length * 0.5)]! : 23;
  const maxRight = Math.max(...lines.map((l) => l.right));

  const paragraphs: string[] = [];
  let current = "";

  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i]!;
    const txt = line.text.trim();
    if (!txt) continue;

    if (!current) {
      current = txt;
      continue;
    }

    const prev = lines[i - 1]!;
    const samePage = prev.pageNo === line.pageNo;
    const step = samePage ? line.top - prev.top : 0;

    const isIndented = line.left >= bodyLeft + 10;
    const isBullet = /^(?:•|·|▪|➢|►|-\s+[A-Z0-9])/.test(txt);
    const hasLargeGap = samePage && step > medianStep * 1.48;
    const prevWasShortHeading =
      prev.text.length < 68 &&
      !/[,;:]$/.test(prev.text) &&
      !/[.!?]$/.test(prev.text) &&
      prev.right < maxRight - 85 &&
      /^[A-Z0-9"“•·]/.test(txt);
    const prevEndedSentenceShort =
      /[.!?]["”’)]?$/.test(prev.text) &&
      prev.right < maxRight - 80 &&
      /^[A-Z"“‘]/.test(txt);

    const startsNewPara = isIndented || isBullet || hasLargeGap || prevWasShortHeading || prevEndedSentenceShort;

    if (startsNewPara) {
      paragraphs.push(cleanEnglishProse(current));
      current = txt;
    } else if (/[A-Za-z]-$/.test(current) && /^[A-Za-z]/.test(txt)) {
      // Real compound word broken across line at hyphen (e.g. "well-" + "being" -> "well-being")
      current = current + txt;
    } else {
      current = current + " " + txt;
    }
  }

  if (current) {
    paragraphs.push(cleanEnglishProse(current));
  }

  return paragraphs.filter((p) => p.length > 0);
}

/** Split a line containing multiple options like `A. foo B. bar` in strict A -> B -> C -> D order. */
function extractInlineOptions(
  text: string,
  expectedStart: "A" | "B" | "C" | "D",
  nextLineText?: string,
): { prefix: string; options: Array<{ letter: "A" | "B" | "C" | "D"; text: string }> } {
  const letters: Array<"A" | "B" | "C" | "D"> = ["A", "B", "C", "D"];
  const startIdx = letters.indexOf(expectedStart);
  const found: Array<{ letter: "A" | "B" | "C" | "D"; idx: number; contentStart: number }> = [];

  let searchFrom = 0;
  for (let li = startIdx; li < letters.length; li += 1) {
    const letter = letters[li]!;
    // Allow no-space before A. when stem ended with ?/./_/): e.g. "passage?A. Foo"
    // Also allow missing dot after B/C/D when already inside options, or after A if B. follows on this or next line
    const allowNoSpaceBefore = li === startIdx;
    const prefixBoundary = allowNoSpaceBefore ? "(?:^|\\s|[.?！”\"’)_])" : "(?:^|\\s)";
    let re = new RegExp(`${prefixBoundary}(${letter})\\s*[.．、](?!\\d|[A-Z]\\.)\\s*`, "g");
    re.lastIndex = searchFrom;
    let m = re.exec(text);
    if (!m && letter !== "A" && li === startIdx) {
      // Missing dot after B/C/D at start of line or after space when expecting that exact option letter
      re = new RegExp(`(?:^|\\s)(${letter})\\s+(?=[A-Za-z"“])`, "g");
      re.lastIndex = searchFrom;
      m = re.exec(text);
    }
    if (!m && letter === "A" && searchFrom === 0 && /^\s*A\s+[A-Z]/.test(text)) {
      const restOfLineHasB = /\sB\s*[.．、]/.test(text);
      const nextLineStartsWithB = Boolean(nextLineText && /^\s*B\s*[.．、]/.test(nextLineText));
      if (restOfLineHasB || nextLineStartsWithB) {
        re = /^\s*(A)\s+/g;
        m = re.exec(text);
      }
    }
    if (!m) break;
    const markerOffset = m[0].indexOf(letter);
    const markerIdx = m.index + markerOffset;
    found.push({
      letter,
      idx: markerIdx,
      contentStart: m.index + m[0].length,
    });
    searchFrom = m.index + m[0].length;
  }

  if (found.length === 0) {
    return { prefix: text, options: [] };
  }

  const prefix = text.slice(0, found[0]!.idx).trim();
  const options: Array<{ letter: "A" | "B" | "C" | "D"; text: string }> = [];
  for (let i = 0; i < found.length; i += 1) {
    const cur = found[i]!;
    const nextIdx = i + 1 < found.length ? found[i + 1]!.idx : text.length;
    options.push({
      letter: cur.letter,
      text: cleanEnglishProse(text.slice(cur.contentStart, nextIdx)),
    });
  }
  return { prefix, options };
}

function isQuestionStartCandidate(lines: CleanedLine[], idx: number, expectedNextQ: number | null): { qNo: number; rest: string } | null {
  const txt = lines[idx]!.text.trim();
  const m = txt.match(/^(\d{1,2})\s*[.．、](?!\d)\s*(.*)$/);
  if (!m) return null;
  const qNo = Number(m[1]);
  if (qNo < 1 || qNo > 65) return null;
  if (expectedNextQ !== null && qNo !== expectedNextQ) {
    return null;
  }
  if (expectedNextQ === null && ![1, 21, 31, 36, 41].includes(qNo)) {
    return null;
  }
  // Confirm options A..D appear within the next 18 lines BEFORE another numbered list item
  let sawA = false;
  let sawB = false;
  for (let j = idx; j < Math.min(lines.length, idx + 18); j += 1) {
    const t = lines[j]!.text.trim();
    if (j > idx && /^\d{1,2}\s*[.．、](?!\d)/.test(t) && !sawA) {
      // Another numbered line appeared before option A -> this is a numbered list inside the passage!
      return null;
    }
    if (/(?:^|\s|[.?！”"’)_])A\s*[.．、]/.test(t) || (j > idx && /^A\s+[A-Z]/.test(t) && (/\sB\s*[.．、]/.test(t) || (j + 1 < lines.length && /^B\s*[.．、]/.test(lines[j + 1]!.text.trim()))))) {
      sawA = true;
    }
    if (/(?:^|\s)B\s*[.．、]/.test(t) || (sawA && /^B\s+[A-Z]/.test(t))) {
      sawB = true;
    }
    if (sawA && sawB) return { qNo, rest: m[2]!.trim() };
  }
  return null;
}

function isStandalonePassageLabel(line: CleanedLine): "A" | "B" | "C" | "D" | null {
  const txt = line.text.trim();
  const m = txt.match(/^([A-D])(?:\s*篇)?$/);
  if (!m) return null;
  if (line.left >= 180 || txt.length <= 3) {
    return m[1] as "A" | "B" | "C" | "D";
  }
  return null;
}

function looksLikeSection2Start(lines: CleanedLine[], idx: number, expectedNextQ: number | null): boolean {
  // Detect implicit 七选五 (no 第二节 header, like 188656/188658): options E/F appear before any valid multiple-choice question
  let sawE = false;
  let sawF = false;
  for (let j = idx; j < Math.min(lines.length, idx + 35); j += 1) {
    if (isQuestionStartCandidate(lines, j, expectedNextQ)) {
      return false;
    }
    const t = lines[j]!.text.trim();
    if (/^E\s*[.．、]/.test(t)) sawE = true;
    if (/^F\s*[.．、]/.test(t)) sawF = true;
    if (sawE && sawF) return true;
  }
  return false;
}

export function parseReadingSectionPassages(sectionLines: CleanedLine[]): ParsedReadingPassage[] {
  if (sectionLines.length === 0) return [];

  // Split any lines where a subsequent question number (e.g. "25. How did...") was glued onto the end of option D
  const expandedLines: CleanedLine[] = [];
  for (const line of sectionLines) {
    const inlineQMatch = line.text.match(/^(.+?[.?！”"’])\s+(\d{1,2}\s*[.．、]\s*(?:[A-Z][a-z]+|“|").*)$/);
    if (inlineQMatch && /(?:^|\s)[A-D]\s*[.．、]/.test(inlineQMatch[1]!)) {
      expandedLines.push({ ...line, text: inlineQMatch[1]!.trim() });
      expandedLines.push({ ...line, text: inlineQMatch[2]!.trim() });
    } else {
      expandedLines.push(line);
    }
  }

  const lefts = expandedLines.map((l) => l.left).sort((a, b) => a - b);
  const bodyLeft = lefts[Math.floor(lefts.length * 0.25)] ?? 54;

  const passages: ParsedReadingPassage[] = [];
  let passageLines: CleanedLine[] = [];
  let explicitLabel: "A" | "B" | "C" | "D" | null = null;
  let currentQuestions: ParsedReadingQuestion[] = [];
  let expectedNextQ: number | null = null;

  let i = 0;

  const finalizeCurrentPassage = (): void => {
    if (passageLines.length === 0 && currentQuestions.length === 0) return;
    const label = explicitLabel ?? PASSAGE_LABELS[passages.length] ?? "D";
    const paragraphs = joinLinesIntoParagraphs(passageLines);
    let passageTitle: string | null = null;
    if (paragraphs.length >= 2 && paragraphs[0]!.length <= 95 && !/[.!?]$/.test(paragraphs[0]!)) {
      passageTitle = paragraphs[0]!;
    }
    if (paragraphs.length > 0 && currentQuestions.length > 0) {
      passages.push({
        passageLabel: label,
        passageTitle,
        paragraphs,
        passageText: paragraphs.join("\n\n"),
        questions: currentQuestions,
      });
    }
    passageLines = [];
    explicitLabel = null;
    currentQuestions = [];
  };

  while (i < expandedLines.length) {
    const line = expandedLines[i]!;

    const labelHit = isStandalonePassageLabel(line);
    if (labelHit) {
      if (currentQuestions.length > 0) {
        finalizeCurrentPassage();
      }
      explicitLabel = labelHit;
      i += 1;
      continue;
    }

    const qHit = isQuestionStartCandidate(expandedLines, i, expectedNextQ);
    if (!qHit) {
      if (passages.length >= 3 && currentQuestions.length === 0 && looksLikeSection2Start(expandedLines, i, expectedNextQ)) {
        break;
      }
      passageLines.push(line);
      i += 1;
      continue;
    }

    while (i < expandedLines.length) {
      const qStart = isQuestionStartCandidate(expandedLines, i, expectedNextQ);
      if (!qStart) break;

      expectedNextQ = qStart.qNo + 1;
      const stemParts: string[] = [];
      const optMap: Partial<Record<"A" | "B" | "C" | "D", string>> = {};
      let currentOpt: "A" | "B" | "C" | "D" | null = null;

      const processLineForQuestion = (rawLine: string, nextLineText?: string): boolean => {
        const letters: Array<"A" | "B" | "C" | "D"> = ["A", "B", "C", "D"];
        const nextExpected: "A" | "B" | "C" | "D" = currentOpt
          ? (letters[letters.indexOf(currentOpt) + 1] ?? "D")
          : "A";

        if (!optMap.D) {
          const { prefix, options } = extractInlineOptions(rawLine, currentOpt ? nextExpected : "A", nextLineText);
          if (options.length > 0) {
            if (prefix) {
              if (currentOpt) {
                optMap[currentOpt] = cleanEnglishProse(`${optMap[currentOpt] ?? ""} ${prefix}`);
              } else {
                stemParts.push(prefix);
              }
            }
            for (const opt of options) {
              optMap[opt.letter] = opt.text;
              currentOpt = opt.letter;
            }
            return true;
          }
        }

        if (currentOpt) {
          optMap[currentOpt] = cleanEnglishProse(`${optMap[currentOpt] ?? ""} ${rawLine}`);
        } else {
          stemParts.push(rawLine);
        }
        return false;
      };

      if (qStart.rest) {
        processLineForQuestion(qStart.rest, expandedLines[i + 1]?.text.trim());
      }
      i += 1;

      while (i < expandedLines.length) {
        const nextLine = expandedLines[i]!;
        const nextTxt = nextLine.text.trim();

        if (isQuestionStartCandidate(expandedLines, i, expectedNextQ)) {
          break;
        }
        if (optMap.D && isStandalonePassageLabel(nextLine)) {
          break;
        }
        if (/^E\s*[.．、]/.test(nextTxt)) {
          break;
        }

        if (!optMap.D) {
          processLineForQuestion(nextTxt, expandedLines[i + 1]?.text.trim());
          i += 1;
          continue;
        }

        const dText = optMap.D.trim();
        const aEndsPunct = /[.!?]$/.test(optMap.A ?? "");
        const dEndsPunct = /[.!?]["”’]?$/.test(dText);
        const nextIndented = nextLine.left >= bodyLeft + 10;
        const looksLikePassageStart =
          nextIndented ||
          (dEndsPunct && /^[A-Z"“‘]/.test(nextTxt) && nextTxt.length > 45) ||
          (!aEndsPunct && dText.length > 0 && /^[A-Z"“‘]/.test(nextTxt) && !/^[a-z]/.test(nextTxt) &&
            !isQuestionStartCandidate(expandedLines, i + 1, expectedNextQ));

        if (looksLikePassageStart) {
          break;
        }

        let proseLinesAhead = 0;
        for (let k = i; k < Math.min(expandedLines.length, i + 8); k += 1) {
          if (isQuestionStartCandidate(expandedLines, k, expectedNextQ)) break;
          if (isStandalonePassageLabel(expandedLines[k]!)) break;
          proseLinesAhead += 1;
        }
        if (dEndsPunct && proseLinesAhead >= 3) {
          break;
        }
        if (!aEndsPunct && proseLinesAhead >= 4 && /^[A-Z]/.test(nextTxt)) {
          break;
        }

        optMap.D = cleanEnglishProse(`${dText} ${nextTxt}`);
        i += 1;
      }

      if (optMap.A && optMap.B && optMap.C && optMap.D) {
        const cleanedStem = cleanEnglishProse(stemParts.join(" "))
          .replace(/\s*[（(]\s*[）)]\s*$/, "")
          .replace(/\s+([.?!])$/, " ______$1")
          .trim();
        currentQuestions.push({
          questionNo: qStart.qNo,
          stem: cleanedStem,
          options: {
            A: optMap.A,
            B: optMap.B,
            C: optMap.C,
            D: optMap.D,
          },
        });
      }
    }

    finalizeCurrentPassage();
    if (passages.length >= 4) break;
  }

  finalizeCurrentPassage();
  return passages;
}

const EXCLUDE_STEM_PATTERNS: RegExp[] = [
  /\bparagraph\s*(?:\d+|one|two|three|four|five|six|seven|last|first|second|third)\b/i,
  /\b(?:first|second|third|fourth|fifth|last)\s+paragraph\b/i,
  /\bunderlined\s+(?:word|phrase|sentence|part)\b/i,
  /\b(?:refer\s+to|stands?\s+for)\b/i,
  /\bwhat\s+does\s+["“].+?["”]\s+(?:probably\s+)?mean\b/i,
  /\bwhy\s+does\s+the\s+author\s+(?:mention|cite|quote|list|use|give|describe|include|begin|start|tell\s+the\s+story\s+of)\b/i,
  /\bthe\s+author\s+(?:mentions|cites|quotes|uses|gives)\s+.+?\s+to\b/i,
  // Exclude local rhetorical purpose like "by mentioning X" / "of quoting Y" / "by challenging a hypothesis"
  /\b(?:by|of|in)\s+(?!writing\s+(?:this|the)\s+(?:passage|text|article|story)\b)[a-z]+ing\b/i,
  /\b(?:attitude|tone)\s+(?:of|towards|to)\b/i,
  /\btone\s+of\s+the\s+(?:passage|text|article|author)\b/i,
  /\bwhere\s+(?:is|can)\s+(?:this|the)\s+(?:passage|text|article)\s+(?:probably|most\s+likely)?\s*(?:taken|found|come)\s+from\b/i,
  /\bwhich\s+(?:column|section|magazine|website|book)\s+(?:is|does)\b/i,
  /\bwho\s+(?:is|are)\s+(?:this|the)\s+(?:passage|text|article)\s+(?:mainly\s+)?(?:intended|written)\s+for\b/i,
  /\bwhat\s+(?:kind|type)\s+of\s+writing\b/i,
  /\bwhat\s+(?:will|is)\s+(?:most\s+likely\s+)?(?:to\s+)?be\s+(?:discussed|talked\s+about)\s+in\s+the\s+(?:following|next)\s+paragraph\b/i,
  /\bwhat\s+can\s+we\s+(?:mainly\s+)?learn\s+about\s+/i, // detail question about a specific topic X
];

export interface ClassifyQuestionContext {
  passageLabel?: "A" | "B" | "C" | "D";
  isLastQuestion?: boolean;
}

const PAST_NARRATIVE_OPTION_RE = /\b(?:asked|adjusted|played|wanted|had\s+to|went|told|said|gave|showed|decided|visited|bought|found|made|joined)\b/i;

export function classifyTargetQuestion(
  stem: string,
  options?: ReadingOptions,
  context?: ClassifyQuestionContext,
): TargetQuestionCategory | null {
  const s = stem.replace(/\s+/g, " ").trim();
  if (!s) return null;

  for (const re of EXCLUDE_STEM_PATTERNS) {
    if (re.test(s)) return null;
  }

  // 1. Best Title (最佳标题)
  if (
    /\b(?:best|most\s+suitable|most\s+appropriate|proper|suitable)\s+title\b/i.test(s) ||
    /\btitle\s+(?:for|of)\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s) ||
    /\bwhich\s+(?:of\s+the\s+following\s+)?(?:can|could|would|might)\s+be\s+the\s+title\b/i.test(s)
  ) {
    return "best_title";
  }

  // 2. Author's Purpose (写作目的)
  if (
    /\b(?:purpose|aim|intention)\s+of\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s) ||
    /\bauthor(?:'s|’s)?\s+(?:main\s+)?(?:purpose|intention|aim)\b/i.test(s) ||
    /\b(?:passage|text|article|story)\s+(?:is|was)\s+(?:mainly\s+)?(?:written|intended|designed|meant)\s+to\b/i.test(s) ||
    /\bthe\s+(?:author|writer)\s+(?:writes|wrote)\s+(?:this|the)\s+(?:passage|text|article|story)\s+(?:mainly\s+)?to\b/i.test(s) ||
    /\bwhy\s+(?:did|does)\s+the\s+(?:author|writer)\s+write\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s) ||
    /\bwhat\s+does\s+the\s+(?:author|writer)\s+(?:mainly\s+)?(?:want|intend|hope|aim)\s+to\s+(?:tell|show|convey|express|emphasize|stress|prove|illustrate|do)\b/i.test(s) ||
    /\bwhat\s+does\s+the\s+(?:author|writer)\s+(?:mainly|chiefly|primarily)\s+do\s+in\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s)
  ) {
    return "author_purpose";
  }

  if (/\bthe\s+(?:author|writer)\s+(?:mainly\s+)?(?:intends|aims)\s+to\b/i.test(s)) {
    if (!options || /^(?:to\s+)?[A-Z]?[a-z]+/i.test(options.A)) {
      return "author_purpose";
    }
  }

  // 3. Main Idea / Core Message (主旨大意/核心启示)
  if (
    /\bmain\s+(?:idea|theme|topic|focus|message|point)\s+of\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s) ||
    /\bwhat\s+(?:is|was)\s+(?:this|the)\s+(?:passage|text|article|story)\s+(?:mainly|chiefly|primarily|mostly)\s+about\b/i.test(s) ||
    /\bwhat\s+(?:does|is)\s+(?:this|the)\s+(?:passage|text|article|story)\s+(?:mainly|chiefly|primarily)\s+(?:talk\s+about|discuss|focus\s+on|deal\s+with|center\s+on|tell\s+us|convey|illustrate|explore|reveal|show|explain)\b/i.test(s) ||
    /\b(?:this|the)\s+(?:passage|text|article|story)\s+(?:mainly|chiefly|primarily)\s+(?:tells|shows|talks|discusses|focuses|deals|centers|explores|conveys|reveals|highlights|demonstrates|introduces|describes|explains)\b/i.test(s) ||
    /\bwhat\s+does\s+the\s+(?:author|writer)\s+(?:mainly\s+)?convey\s+in\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s) ||
    /\bwhat\s+(?:message|lesson|moral)\s+(?:does|can)\s+(?:this|the|the\s+author)\s*(?:passage|text|article|story)?\s*(?:mainly\s+)?(?:want\s+to\s+)?(?:deliver|convey|carry|teach|tell|bring)\b/i.test(s) ||
    /\bwhat\s+(?:is|can\s+be)\s+the\s+(?:main\s+|take-?away\s+)?(?:message|theme|takeaway|lesson|moral)\s+(?:of|from)\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s) ||
    /\bwhich\s+(?:of\s+the\s+following\s+)?(?:best\s+)?(?:summarizes|concludes)\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s)
  ) {
    return "main_idea";
  }

  // Passage-level moral/takeaway: "What can we learn from this/the story?" or Passage B's closing proverb/moral question
  if (/\bwhat\s+(?:can|could|may)\s+(?:we|people|readers)\s+(?:mainly\s+)?learn\s+from\s+(?:this|the)\s+(?:passage|text|article|story)\b/i.test(s)) {
    if (/\bstory\b/i.test(s)) return "main_idea";
    const isPassageBFinal = context?.passageLabel === "B" && context?.isLastQuestion !== false;
    if (isPassageBFinal) {
      if (options) {
        const allOpts = [options.A, options.B, options.C, options.D];
        const looksLikeStoryDetail = allOpts.filter((o) => PAST_NARRATIVE_OPTION_RE.test(o)).length >= 2;
        if (!looksLikeStoryDetail) return "main_idea";
      } else {
        return "main_idea";
      }
    }
  }

  return null;
}

function parseTableGridAnswers(lines: CleanedLine[], answers: Map<number, "A" | "B" | "C" | "D">): void {
  for (let i = 0; i + 1 < lines.length; i += 1) {
    const t1 = lines[i]!.text.trim();
    const t2 = lines[i + 1]!.text.trim();
    if (/^题号/.test(t1) && /^答案/.test(t2)) {
      const nums = t1.replace(/^题号\s*/, "").split(/\s+/).map(Number);
      const ansTokens = t2.replace(/^答案\s*/, "").split(/\s+/);
      if (nums.length === ansTokens.length) {
        for (let k = 0; k < nums.length; k += 1) {
          const n = nums[k]!;
          const a = ansTokens[k]!;
          if (Number.isInteger(n) && /^[A-D]$/.test(a)) {
            answers.set(n, a as "A" | "B" | "C" | "D");
          }
        }
      }
    }
  }
}

function parseCompactAndInlineAnswers(
  lines: CleanedLine[],
  readingQRange: [number, number] | null,
  orderedQuestionNos: number[],
  answers: Map<number, "A" | "B" | "C" | "D">,
): void {
  // Determine whether we can isolate the reading section inside the answer pages
  const joined = lines.map((l) => l.text);
  let startIdx = 0;
  let endIdx = lines.length;

  // Prefer explicit Reading answer heading when present (crucial when reading Qs are 1..15!)
  const readHeadIdx = joined.findIndex((t) =>
    /^(?:第二部分\s*[：:_—\s]*阅读|第三部分\s*[：:_—\s]*阅读|三、\s*阅读理解|阅读理解\s*$|阅读[：:]\s*A\s*篇|二、\s*阅读)/.test(t.trim()),
  );
  if (readHeadIdx >= 0) {
    startIdx = readHeadIdx;
    for (let i = readHeadIdx + 1; i < joined.length; i += 1) {
      const t = joined[i]!.trim();
      if (/^(?:第二节|七选五|第三部分|第四部分|四、|书面表达|单项选择|语法填空|完[形型]填空|（二）英语试卷完整解析)/.test(t)) {
        endIdx = i;
        break;
      }
    }
  }

  const scanSlice = (from: number, to: number, allowUnnumberedClusters: boolean): void => {
    const sliceLines = lines.slice(from, to);
    parseTableGridAnswers(sliceLines, answers);

    // Join slice lines so wrapped items like `33.\nD 34. A` also match
    const combinedText = sliceLines.map((l) => l.text.trim()).join(" ");

    // Pattern 1: Range compact like `21-23 BAC` or `21—25 ACBCA` or `21-25. CBADB`
    const rangeRe = /(\d{1,2})\s*[-—~～至]\s*(\d{1,2})\s*[:：.\s]\s*([A-D]{2,10})\b/g;
    let rm: RegExpExecArray | null;
    while ((rm = rangeRe.exec(combinedText)) !== null) {
      const sNo = Number(rm[1]);
      const eNo = Number(rm[2]);
      const letters = rm[3]!;
      if (letters.length === eNo - sNo + 1) {
        for (let k = 0; k < letters.length; k += 1) {
          answers.set(sNo + k, letters[k] as "A" | "B" | "C" | "D");
        }
      }
    }

    // Pattern 2: Numbered single answers like `21. B 22. C` or `21. C（2 分）` or `21. 【答案】C`
    const singleRe = /(?:^|\s|】)(\d{1,2})\s*[.．、]\s*(?:【答案】\s*|答案\s*[:：]\s*)?([A-D])(?=\s|$|[.．,，;；(（\u4e00-\u9fff])/g;
    let sm: RegExpExecArray | null;
    while ((sm = singleRe.exec(combinedText)) !== null) {
      const qNo = Number(sm[1]);
      if (readingQRange && (qNo < readingQRange[0] || qNo > readingQRange[1])) continue;
      if (!answers.has(qNo)) {
        answers.set(qNo, sm[2] as "A" | "B" | "C" | "D");
      }
    }

    // Pattern 3: Unnumbered passage groups like `CDA; DCAA; BBA; BDAB; CGBEA`
    if (allowUnnumberedClusters && answers.size === 0 && orderedQuestionNos.length >= 10) {
      for (const l of sliceLines) {
        const txt = l.text.trim();
        const clusterMatch = txt.match(/^([A-D]{2,5}(?:\s*[;；]\s*[A-D]{2,5}){3,}(?:\s*[;；]\s*[A-G]{5})?)$/);
        if (clusterMatch) {
          const letters = clusterMatch[1]!.replace(/[^A-G]/g, "");
          if (letters.length >= orderedQuestionNos.length) {
            for (let k = 0; k < orderedQuestionNos.length; k += 1) {
              const ch = letters[k]!;
              if (/^[A-D]$/.test(ch)) {
                answers.set(orderedQuestionNos[k]!, ch as "A" | "B" | "C" | "D");
              }
            }
            break;
          }
        }
      }
    }
  };

  scanSlice(startIdx, endIdx, readHeadIdx >= 0);

  // If readingQRange >= 21 and we missed any answers, also scan the rest of the answer lines
  if (!readingQRange || readingQRange[0] >= 21) {
    scanSlice(0, lines.length, false);
  } else if (answers.size === 0 && readHeadIdx < 0) {
    scanSlice(0, lines.length, false);
  }
}

export function extractPaperAnswers(
  lines: CleanedLine[],
  answerStartIdx: number,
  readingQRange: [number, number] | null,
  orderedQuestionNos: number[] = [],
): PaperAnswerData {
  const answers = new Map<number, "A" | "B" | "C" | "D">();
  const explanations = new Map<number, string>();
  const overviews: Array<{ minQ: number; maxQ: number; text: string }> = [];

  if (answerStartIdx < 0) {
    return { answers, explanations, overviews };
  }

  const ansLines = lines.slice(answerStartIdx);
  parseCompactAndInlineAnswers(ansLines, readingQRange, orderedQuestionNos, answers);

  // Also parse `27. 问题：...` -> `答案：B` -> `解析：...` (2026全国I卷 style) and `【21 题详解】` / `【导语】` / `【详解】`
  const [minRQ, maxRQ] = readingQRange ?? [1, 60];
  let inDetailedReading = false;
  let currentOverview: string | null = null;
  let currentExpQ: number | null = null;
  let currentExpBuf: string[] = [];
  let pendingGroupQs: number[] = [];

  const flushExp = (): void => {
    if (currentExpQ !== null && currentExpBuf.length > 0) {
      const joined = currentExpBuf.join("").replace(/\s+/g, " ").trim();
      if (joined && currentExpQ >= minRQ && currentExpQ <= maxRQ) {
        const prev = explanations.get(currentExpQ);
        if (!prev || joined.length > prev.length) {
          explanations.set(currentExpQ, joined);
        }
      }
    }
    currentExpQ = null;
    currentExpBuf = [];
  };

  const flushOverview = (): void => {
    if (currentOverview && pendingGroupQs.length > 0) {
      overviews.push({
        minQ: Math.min(...pendingGroupQs),
        maxQ: Math.max(...pendingGroupQs),
        text: currentOverview.trim(),
      });
    }
    currentOverview = null;
  };

  for (let i = 0; i < ansLines.length; i += 1) {
    const txt = ansLines[i]!.text.trim();
    if (!txt) continue;

    // Detect reading section in detailed analysis
    if (/^(?:第二部分\s*[：:_—\s]*阅读|第三部分\s*[：:_—\s]*阅读|阅读理解)/.test(txt)) {
      inDetailedReading = true;
    }
    if (
      inDetailedReading &&
      /^(?:第二节\s*(?:七选五|[（(])|七选五|第三部分\s*[：:_—\s]*(?:语言|知识|书面)|第四部分|书面表达)/.test(txt)
    ) {
      flushExp();
      flushOverview();
      inDetailedReading = false;
    }

    // Group answer line like `【答案】21. C 22. C 23. D` or `35．G 36．E 37．D 38．C 39．F` (七选五)
    const allGroupHits = [...txt.matchAll(/(\d{1,2})\s*[.．、]\s*([A-G])(?=\s|$|[.．,，;；\u4e00-\u9fff])/g)]
      .map((m) => ({ q: Number(m[1]), a: m[2]! }));

    if (allGroupHits.length >= 2 && txt.length < 110 && !/【详解】|【解析】|^解析[:：]/.test(txt)) {
      flushExp();
      flushOverview();
      const readingHits = allGroupHits.filter(
        (x): x is { q: number; a: "A" | "B" | "C" | "D" } =>
          x.q >= minRQ && x.q <= maxRQ && /^[A-D]$/.test(x.a),
      );
      if (readingHits.length > 0) {
        pendingGroupQs = readingHits.map((g) => g.q);
        for (const g of readingHits) {
          if (!answers.has(g.q)) answers.set(g.q, g.a);
        }
      }
      continue;
    }

    // Overview block: `【导语】...` or `【文章大意】...`
    if (/^【(?:导语|文章大意)】/.test(txt)) {
      flushExp();
      const body = txt.replace(/^【(?:导语|文章大意)】\s*/, "");
      currentOverview = body;
      // Accumulate wrapped lines of 【导语】
      while (i + 1 < ansLines.length) {
        const nt = ansLines[i + 1]!.text.trim();
        if (/^【|^\d{1,2}\s*[.．、]/.test(nt)) break;
        currentOverview += nt;
        i += 1;
      }
      flushOverview();
      continue;
    }

    // Pattern A: `【21 题详解】...`
    const bracketQ = txt.match(/^【\s*(\d{1,2})\s*题详解】\s*(.*)$/);
    if (bracketQ) {
      flushExp();
      const qNo = Number(bracketQ[1]);
      if (qNo >= minRQ && qNo <= maxRQ) {
        currentExpQ = qNo;
        if (bracketQ[2]) currentExpBuf.push(bracketQ[2]);
      }
      continue;
    }

    // Pattern B: `27. 问题：...` followed later by `答案：B` and `解析：...` (2026全国I卷)
    const probMatch = txt.match(/^(\d{1,2})\s*[.．、]\s*问题[:：]/);
    if (probMatch) {
      flushExp();
      const qNo = Number(probMatch[1]);
      if (qNo >= minRQ && qNo <= maxRQ) {
        currentExpQ = qNo;
        // Skip option translations until `答案：` or `解析：`
        while (i + 1 < ansLines.length) {
          const nt = ansLines[i + 1]!.text.trim();
          const ansM = nt.match(/^答案[:：]\s*([A-D])\b/);
          if (ansM) {
            if (!answers.has(qNo)) answers.set(qNo, ansM[1] as "A" | "B" | "C" | "D");
            i += 1;
            continue;
          }
          const expM = nt.match(/^解析[:：]\s*(.*)$/);
          if (expM) {
            if (expM[1]) currentExpBuf.push(expM[1]);
            i += 1;
            break;
          }
          if (/^\d{1,2}\s*[.．、]\s*问题[:：]|^[A-D]\s*篇$|^(?:第二节|第三部分)/.test(nt)) break;
          i += 1;
        }
      }
      continue;
    }

    // Pattern C: `【详解】21．...` or `21．...` inside/after 【详解】 or `34. D 标题概括题 【解析】...`
    const expStartMatch = txt.match(/^(?:【详解】\s*)?(\d{1,2})\s*[.．、]\s*(.*)$/);
    if (expStartMatch) {
      const qNo = Number(expStartMatch[1]);
      const body = expStartMatch[2] ?? "";
      const isPointScoreOnly = /^[A-D]\s*[（(]\s*\d+\s*分\s*[）)]$/.test(body);
      // Make sure this is actually an explanation (contains Chinese chars or 【解析】, not just `B（2 分）`)
      if (qNo >= minRQ && qNo <= maxRQ && !isPointScoreOnly && (/[\u4e00-\u9fff]/.test(body) || /^【解析】/.test(body))) {
        flushExp();
        currentExpQ = qNo;
        const ansInBody = body.match(/^([A-D])\s+(?:细节|推理|主旨|标题|词义|写作|作者)/);
        if (ansInBody && !answers.has(qNo)) {
          answers.set(qNo, ansInBody[1] as "A" | "B" | "C" | "D");
        }
        currentExpBuf.push(body.replace(/^【解析】\s*/, ""));
        continue;
      }
    }

    // Stop accumulating current explanation if a new major section/passage/bracket block starts
    if (currentExpQ !== null) {
      if (/^(?:【(?:导语|文章大意|语篇结构|亮点句|长[难渡]句|词汇|常见|点睛|答案)】|[A-D]\s*篇$|^[A-D]$|第[二三四]部分|第二节)/.test(txt)) {
        flushExp();
      } else {
        currentExpBuf.push(txt);
      }
    }
  }

  flushExp();
  flushOverview();
  return { answers, explanations, overviews };
}

export async function extractPaperReadingPassages(item: EnglishPaperManifestItem): Promise<{
  passages: ParsedReadingPassage[];
  answers: PaperAnswerData;
  skippedReason: string | null;
}> {
  const buf = await fs.readFile(item.pdfPath);
  const { pages, lines } = await extractCleanedPages(buf);

  const answerStartIdx = findAnswerStartIndex(lines);
  const section1Lines = extractReadingSection1Lines(lines, answerStartIdx);
  if (section1Lines.length === 0) {
    const reliableCount = pages.filter((p) => p.reliable).length;
    return {
      passages: [],
      answers: { answers: new Map(), explanations: new Map(), overviews: [] },
      skippedReason: reliableCount < 4 ? "insufficient reliable text layer" : "no reading section 1 found before answer section",
    };
  }

  const passages = parseReadingSectionPassages(section1Lines);
  const allQs = passages.flatMap((p) => p.questions.map((q) => q.questionNo));
  const qRange: [number, number] | null = allQs.length > 0 ? [Math.min(...allQs), Math.max(...allQs)] : null;
  const answers = extractPaperAnswers(lines, answerStartIdx, qRange, allQs);

  return { passages, answers, skippedReason: null };
}

/** Normalized fingerprint of a passage for cross-paper deduplication. */
export function passageFingerprint(passageText: string): string {
  return passageText
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "")
    .slice(0, 260);
}

export async function buildTitleMainIdeaDataset(options: {
  manifestPath?: string;
  outputPath?: string;
} = {}): Promise<TitleMainIdeaDataset> {
  const manifestPath = options.manifestPath ?? path.join(config.dataDir, "english-papers-manifest.json");
  const outputPath = options.outputPath ?? path.join(config.dataDir, "english-title-main-idea.json");

  const manifest: EnglishPaperManifestItem[] = JSON.parse(await fs.readFile(manifestPath, "utf8"));
  const skippedPapers: Array<{ id: string; title: string; reason: string }> = [];
  const rawItems: ExtractedReadingPassageItem[] = [];

  let usableTextLayerPapers = 0;
  let parsedPapers = 0;
  const papersWithTargets = new Set<string>();

  for (const paper of manifest) {
    if (paper.textLayerPages < 4 || !(await pathExists(paper.pdfPath))) {
      skippedPapers.push({
        id: paper.id,
        title: paper.title,
        reason: `low text layer (${paper.textLayerPages}/${paper.pageCount})`,
      });
      continue;
    }
    usableTextLayerPapers += 1;

    try {
      const { passages, answers, skippedReason } = await extractPaperReadingPassages(paper);
      if (skippedReason || passages.length === 0) {
        skippedPapers.push({
          id: paper.id,
          title: paper.title,
          reason: skippedReason ?? "no passages parsed",
        });
        continue;
      }
      parsedPapers += 1;

      for (const passage of passages) {
        const matchedQuestions: TargetReadingQuestion[] = [];
        for (let qi = 0; qi < passage.questions.length; qi += 1) {
          const q = passage.questions[qi]!;
          const category = classifyTargetQuestion(q.stem, q.options, {
            passageLabel: passage.passageLabel,
            isLastQuestion: qi === passage.questions.length - 1,
          });
          if (!category) continue;
          matchedQuestions.push({
            questionNo: q.questionNo,
            stem: q.stem,
            options: q.options,
            category,
            categoryLabel: CATEGORY_LABELS[category],
            answer: answers.answers.get(q.questionNo) ?? null,
            explanation: answers.explanations.get(q.questionNo) ?? null,
          });
        }

        if (matchedQuestions.length === 0) continue;
        papersWithTargets.add(paper.id);

        const qMin = Math.min(...passage.questions.map((q) => q.questionNo));
        const qMax = Math.max(...passage.questions.map((q) => q.questionNo));
        const overviewMatch = answers.overviews.find((ov) => ov.minQ <= qMax && ov.maxQ >= qMin);

        rawItems.push({
          id: `${paper.id}-${passage.passageLabel}`,
          paperId: paper.id,
          paperTitle: paper.title,
          tier: paper.tier,
          year: paper.year,
          passageLabel: passage.passageLabel,
          passageTitle: passage.passageTitle,
          paragraphs: passage.paragraphs,
          passageText: passage.passageText,
          passageOverview: overviewMatch?.text ?? null,
          questions: matchedQuestions,
        });
      }
    } catch (error) {
      skippedPapers.push({
        id: paper.id,
        title: paper.title,
        reason: error instanceof Error ? error.message : String(error),
      });
    }
  }

  // Sort by tier priority (gaokao -> mock2 -> mock1 -> term -> school), year desc, title, passageLabel
  rawItems.sort((a, b) => {
    const tDiff = TIER_ORDER[a.tier] - TIER_ORDER[b.tier];
    if (tDiff !== 0) return tDiff;
    const yDiff = (b.year ?? 0) - (a.year ?? 0);
    if (yDiff !== 0) return yDiff;
    const titleDiff = a.paperTitle.localeCompare(b.paperTitle, "zh-Hans-CN");
    if (titleDiff !== 0) return titleDiff;
    return a.passageLabel.localeCompare(b.passageLabel);
  });

  // Deduplicate passages (keeping higher-priority tier / earlier item; prefer item with answer+explanation if tied)
  const seenFingerprints = new Map<string, number>();
  const dedupedItems: ExtractedReadingPassageItem[] = [];
  let duplicatesRemoved = 0;

  for (const item of rawItems) {
    const fp = passageFingerprint(item.passageText);
    const existingIdx = seenFingerprints.get(fp);
    if (existingIdx !== undefined) {
      duplicatesRemoved += 1;
      const existing = dedupedItems[existingIdx]!;
      const existingScore =
        (existing.questions.some((q) => q.answer !== null) ? 2 : 0) +
        (existing.questions.some((q) => q.explanation !== null) ? 1 : 0);
      const newScore =
        (item.questions.some((q) => q.answer !== null) ? 2 : 0) +
        (item.questions.some((q) => q.explanation !== null) ? 1 : 0);
      // Only replace within same tier if the duplicate has better answer/explanation coverage
      if (existing.tier === item.tier && newScore > existingScore) {
        dedupedItems[existingIdx] = item;
      }
      continue;
    }
    seenFingerprints.set(fp, dedupedItems.length);
    dedupedItems.push(item);
  }

  const byCategory: Record<TargetQuestionCategory, number> = {
    best_title: 0,
    main_idea: 0,
    author_purpose: 0,
  };
  const byTier: Record<PaperTier, number> = {
    gaokao: 0,
    mock2: 0,
    mock1: 0,
    term: 0,
    school: 0,
  };

  let totalQuestions = 0;
  let answeredQuestions = 0;
  let withExplanationQuestions = 0;

  for (const item of dedupedItems) {
    byTier[item.tier] += 1;
    for (const q of item.questions) {
      totalQuestions += 1;
      byCategory[q.category] += 1;
      if (q.answer !== null) answeredQuestions += 1;
      if (q.explanation !== null) withExplanationQuestions += 1;
    }
  }

  const dataset: TitleMainIdeaDataset = {
    generatedAt: new Date().toISOString(),
    stats: {
      totalManifestPapers: manifest.length,
      usableTextLayerPapers,
      parsedPapers,
      papersWithTargetQuestions: papersWithTargets.size,
      totalPassages: dedupedItems.length,
      totalQuestions,
      duplicatesRemoved,
      byCategory,
      byTier,
      answeredQuestions,
      answerCoverageRate: totalQuestions > 0 ? Number((answeredQuestions / totalQuestions).toFixed(4)) : 0,
      withExplanationQuestions,
    },
    skippedPapers,
    items: dedupedItems,
  };

  await ensureDir(path.dirname(outputPath));
  await atomicWrite(outputPath, Buffer.from(JSON.stringify(dataset, null, 2), "utf8"));
  return dataset;
}
