import fs from "node:fs/promises";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { config } from "../config.js";
import {
  generateDocxBuffer,
  type DocxBlock,
  type DocxParagraph,
  type DocxTable,
  type DocxTextRun,
} from "../exporters/docx.js";
import { atomicWrite, ensureDir } from "../utils/files.js";
import { classifyPaperTier, extractYearFromTitle, type PaperTier } from "./batch-crawler.js";

export type TargetQuestionType = "best_title" | "main_idea" | "author_purpose";

export interface WorkbookOption {
  label: "A" | "B" | "C" | "D";
  text: string;
}

export interface WorkbookQuestion {
  questionNo: number;
  stem: string;
  options: WorkbookOption[];
  category: TargetQuestionType;
  answer: string | null;
  explanation: string | null;
}

export interface WorkbookPassage {
  id: string;
  paperId: string;
  paperTitle: string;
  tier: PaperTier;
  year: number | null;
  passageLabel: string; // e.g. "A", "B", "C", "D"
  passageTitle: string | null;
  paragraphs: string[];
  passageOverview: string | null; // 【导语】 if available
  questions: WorkbookQuestion[];
}

export interface WorkbookStats {
  paperCount: number;
  passageCount: number;
  questionCount: number;
  answeredCount: number;
  byCategory: Record<TargetQuestionType, number>;
  byTierGroup: Record<TierGroupKey, { passages: number; questions: number }>;
}

export type TierGroupKey = "gaokao" | "mock2" | "mock1" | "term_school";

interface TierGroupMeta {
  key: TierGroupKey;
  title: string;
  subtitle: string;
  accentColor: string;
  fillColor: string;
}

const TIER_GROUPS: TierGroupMeta[] = [
  {
    key: "gaokao",
    title: "一、高考真题精选",
    subtitle: "北京卷及全国卷历年高考真题，命题规范、设问精准，建议优先精练",
    accentColor: "1A365D",
    fillColor: "EBF4FF",
  },
  {
    key: "mock2",
    title: "二、北京各区高三二模",
    subtitle: "考前压轴冲刺模拟题，高度贴合北京高考最新命题趋势",
    accentColor: "2B6CB0",
    fillColor: "EDF2F7",
  },
  {
    key: "mock1",
    title: "三、北京各区高三一模",
    subtitle: "一轮收官全区统测精选，涵盖科技说明、人物故事与社会热点",
    accentColor: "2C7A7B",
    fillColor: "E6FFFA",
  },
  {
    key: "term_school",
    title: "四、高三期末 / 期中 / 名校联考",
    subtitle: "2026 北京各区高三期末、期中及重点中学统考真题补充强化",
    accentColor: "553C9A",
    fillColor: "FAF5FF",
  },
];

const CATEGORY_LABELS: Record<TargetQuestionType, string> = {
  best_title: "最佳标题",
  main_idea: "主旨大意",
  author_purpose: "写作目的",
};

const CATEGORY_COLORS: Record<TargetQuestionType, string> = {
  best_title: "1E4E8C",
  main_idea: "276749",
  author_purpose: "744210",
};

const PRINTABLE_WIDTH_DXA = 9386;

function toTierGroup(tier: PaperTier): TierGroupKey {
  if (tier === "gaokao") return "gaokao";
  if (tier === "mock2") return "mock2";
  if (tier === "mock1") return "mock1";
  return "term_school";
}

function normalizeCategory(raw: unknown): TargetQuestionType {
  const value = String(raw ?? "").toLowerCase().trim();
  if (value === "best_title" || value === "title" || value.includes("标题")) {
    return "best_title";
  }
  if (value === "author_purpose" || value === "purpose" || value.includes("目的") || value.includes("意图")) {
    return "author_purpose";
  }
  return "main_idea";
}

function sanitizeText(raw: string): string {
  return raw
    .replace(/\f/g, "")
    .replace(/\u00a0/g, " ")
    .replace(/[ \t]+\n/g, "\n")
    .trim();
}

function splitParagraphs(raw: unknown): string[] {
  if (Array.isArray(raw)) {
    return raw
      .map((p) => sanitizeText(String(p ?? "")).replace(/\s*\n\s*/g, " "))
      .filter((p) => p.length > 0);
  }
  const text = sanitizeText(String(raw ?? ""));
  if (!text) return [];
  const doubleSplit = text
    .split(/\n{2,}/)
    .map((p) => p.replace(/\s*\n\s*/g, " ").trim())
    .filter((p) => p.length > 0);
  if (doubleSplit.length > 1) return doubleSplit;
  return text
    .split(/\n/)
    .map((p) => p.trim())
    .filter((p) => p.length > 0);
}

function normalizeOptions(raw: unknown): WorkbookOption[] {
  const labels: Array<"A" | "B" | "C" | "D"> = ["A", "B", "C", "D"];
  if (!raw) return [];

  if (Array.isArray(raw)) {
    const out: WorkbookOption[] = [];
    for (let i = 0; i < raw.length && i < 4; i += 1) {
      const item = raw[i];
      if (typeof item === "string") {
        const cleaned = sanitizeText(item).replace(/^[A-D]\s*[.．、:：)\]]\s*/i, "");
        const match = sanitizeText(item).match(/^([A-D])\s*[.．、:：)\]]/i);
        const label = (match?.[1]?.toUpperCase() as "A" | "B" | "C" | "D" | undefined) ?? labels[i]!;
        out.push({ label, text: cleaned });
      } else if (item && typeof item === "object") {
        const rec = item as Record<string, unknown>;
        const labelRaw = String(rec.label ?? rec.key ?? rec.option ?? labels[i]!).toUpperCase();
        const label = labels.includes(labelRaw as "A" | "B" | "C" | "D")
          ? (labelRaw as "A" | "B" | "C" | "D")
          : labels[i]!;
        const text = sanitizeText(String(rec.text ?? rec.content ?? rec.value ?? ""));
        out.push({ label, text });
      }
    }
    return out;
  }

  if (typeof raw === "object") {
    const rec = raw as Record<string, unknown>;
    const out: WorkbookOption[] = [];
    for (const label of labels) {
      const val = rec[label] ?? rec[label.toLowerCase()];
      if (val !== undefined && val !== null) {
        out.push({ label, text: sanitizeText(String(val)) });
      }
    }
    return out;
  }

  return [];
}

function normalizeQuestion(raw: Record<string, unknown>, fallbackNo: number): WorkbookQuestion | null {
  const questionNoRaw = raw.questionNo ?? raw.questionNumber ?? raw.number ?? raw.no ?? raw.qNo ?? fallbackNo;
  const questionNo = Number(questionNoRaw) || fallbackNo;
  const stem = sanitizeText(String(raw.stem ?? raw.question ?? raw.prompt ?? raw.title ?? ""));
  const options = normalizeOptions(raw.options ?? raw.choices);
  if (!stem || options.length < 4) return null;

  const category = normalizeCategory(raw.category ?? raw.type ?? raw.questionType);
  const answerRaw = raw.answer ?? raw.correctAnswer ?? raw.key;
  const answerStr = answerRaw !== undefined && answerRaw !== null ? sanitizeText(String(answerRaw)).toUpperCase() : "";
  const answer = /^[A-D]$/.test(answerStr) ? answerStr : null;

  const expRaw = raw.explanation ?? raw.analysis ?? raw.detail ?? raw.commentary;
  const explanation = expRaw !== undefined && expRaw !== null && sanitizeText(String(expRaw)).length > 0
    ? sanitizeText(String(expRaw))
    : null;

  return {
    questionNo,
    stem,
    options,
    category,
    answer,
    explanation,
  };
}

function normalizeTier(raw: unknown, paperTitle: string): PaperTier {
  const s = String(raw ?? "").toLowerCase().trim();
  if (s === "gaokao" || s === "mock2" || s === "mock1" || s === "term" || s === "school") {
    return s;
  }
  return classifyPaperTier(paperTitle);
}

/**
 * Parse `data/english-title-main-idea.json` into normalized WorkbookPassage records.
 * Supports both `{ passages: [...] }` wrapper objects and top-level arrays, as well as
 * per-passage nested `questions` or flat single-question passage items.
 */
export function parseExtractedDataset(rawJson: unknown): WorkbookPassage[] {
  let rawItems: unknown[] = [];
  if (Array.isArray(rawJson)) {
    rawItems = rawJson;
  } else if (rawJson && typeof rawJson === "object") {
    const obj = rawJson as Record<string, unknown>;
    const candidate = obj.passages ?? obj.items ?? obj.records ?? obj.data;
    if (Array.isArray(candidate)) {
      rawItems = candidate;
    }
  }

  const passages: WorkbookPassage[] = [];

  for (let idx = 0; idx < rawItems.length; idx += 1) {
    const item = rawItems[idx];
    if (!item || typeof item !== "object") continue;
    const rec = item as Record<string, unknown>;

    const paperTitle = sanitizeText(String(rec.paperTitle ?? rec.sourceTitle ?? rec.examTitle ?? rec.title ?? "未知试卷"));
    const paperId = sanitizeText(String(rec.paperId ?? rec.examId ?? rec.sourceId ?? `paper-${idx + 1}`));
    const tier = normalizeTier(rec.tier ?? rec.paperTier, paperTitle);
    const yearVal = rec.year !== undefined && rec.year !== null ? Number(rec.year) : extractYearFromTitle(paperTitle);
    const year = Number.isFinite(yearVal) && (yearVal ?? 0) > 2000 ? yearVal : extractYearFromTitle(paperTitle);
    const passageLabel = sanitizeText(String(rec.passageLabel ?? rec.passage ?? rec.sectionLabel ?? rec.label ?? "A"))
      .replace(/^Passage\s+/i, "")
      .replace(/篇$/, "")
      .trim() || "A";

    const passageTitleRaw = rec.passageTitle !== undefined && rec.passageTitle !== null ? sanitizeText(String(rec.passageTitle)) : "";
    const passageTitle = passageTitleRaw.length > 0 ? passageTitleRaw : null;

    const passageOverviewRaw = rec.passageOverview !== undefined && rec.passageOverview !== null ? sanitizeText(String(rec.passageOverview)) : "";
    const passageOverview = passageOverviewRaw.length > 0 ? passageOverviewRaw : null;

    const paragraphs = splitParagraphs(rec.paragraphs ?? rec.passageParagraphs ?? rec.passageText ?? rec.text ?? rec.content);
    if (paragraphs.length === 0) continue;

    const rawQuestions = Array.isArray(rec.questions)
      ? rec.questions
      : Array.isArray(rec.targetQuestions)
        ? rec.targetQuestions
        : rec.question || rec.stem
          ? [rec.question ?? rec]
          : [];

    const questions: WorkbookQuestion[] = [];
    for (let qIdx = 0; qIdx < rawQuestions.length; qIdx += 1) {
      const qObj = rawQuestions[qIdx];
      if (!qObj || typeof qObj !== "object") continue;
      const normalized = normalizeQuestion(qObj as Record<string, unknown>, 21 + qIdx);
      if (normalized) questions.push(normalized);
    }

    if (questions.length === 0) continue;

    questions.sort((a, b) => a.questionNo - b.questionNo);

    passages.push({
      id: sanitizeText(String(rec.id ?? `${paperId}-${passageLabel}`)),
      paperId,
      paperTitle,
      tier,
      year,
      passageLabel,
      passageTitle,
      paragraphs,
      passageOverview,
      questions,
    });
  }

  return sortWorkbookPassages(passages);
}

const TIER_GROUP_ORDER: Record<TierGroupKey, number> = {
  gaokao: 1,
  mock2: 2,
  mock1: 3,
  term_school: 4,
};

const TIER_SUB_ORDER: Record<PaperTier, number> = {
  gaokao: 1,
  mock2: 2,
  mock1: 3,
  term: 4,
  school: 5,
};

export function sortWorkbookPassages(passages: WorkbookPassage[]): WorkbookPassage[] {
  return [...passages].sort((a, b) => {
    const groupDiff = TIER_GROUP_ORDER[toTierGroup(a.tier)] - TIER_GROUP_ORDER[toTierGroup(b.tier)];
    if (groupDiff !== 0) return groupDiff;
    const subDiff = TIER_SUB_ORDER[a.tier] - TIER_SUB_ORDER[b.tier];
    if (subDiff !== 0) return subDiff;
    const yearDiff = (b.year ?? 0) - (a.year ?? 0);
    if (yearDiff !== 0) return yearDiff;
    const titleDiff = a.paperTitle.localeCompare(b.paperTitle, "zh-Hans-CN");
    if (titleDiff !== 0) return titleDiff;
    return a.passageLabel.localeCompare(b.passageLabel, "en");
  });
}

export function computeWorkbookStats(passages: WorkbookPassage[]): WorkbookStats {
  const papers = new Set<string>();
  let questionCount = 0;
  let answeredCount = 0;
  const byCategory: Record<TargetQuestionType, number> = {
    best_title: 0,
    main_idea: 0,
    author_purpose: 0,
  };
  const byTierGroup: Record<TierGroupKey, { passages: number; questions: number }> = {
    gaokao: { passages: 0, questions: 0 },
    mock2: { passages: 0, questions: 0 },
    mock1: { passages: 0, questions: 0 },
    term_school: { passages: 0, questions: 0 },
  };

  for (const passage of passages) {
    papers.add(passage.paperId || passage.paperTitle);
    const group = toTierGroup(passage.tier);
    byTierGroup[group].passages += 1;
    byTierGroup[group].questions += passage.questions.length;

    for (const q of passage.questions) {
      questionCount += 1;
      byCategory[q.category] += 1;
      if (q.answer) answeredCount += 1;
    }
  }

  return {
    paperCount: papers.size,
    passageCount: passages.length,
    questionCount,
    answeredCount,
    byCategory,
    byTierGroup,
  };
}

function formatSeq(index: number): string {
  return String(index + 1).padStart(3, "0");
}

function shortenPaperTitle(title: string, maxLen = 18): string {
  const compact = title
    .replace(/高三[（(]上[）)]/g, "")
    .replace(/高三/g, "")
    .replace(/高考真题英语/g, "高考")
    .replace(/英语$/g, "")
    .replace(/北京/g, "京")
    .trim();
  return compact.length <= maxLen ? compact : `${compact.slice(0, maxLen - 1)}…`;
}

function buildCoverBlocks(stats: WorkbookStats): DocxBlock[] {
  const blocks: DocxBlock[] = [];
  const coveragePct =
    stats.questionCount > 0 ? `${((stats.answeredCount / stats.questionCount) * 100).toFixed(1)}%` : "0.0%";

  blocks.push({
    align: "center",
    spaceBeforeDxa: 240,
    spaceAfterDxa: 80,
    runs: [
      {
        text: "高考英语阅读理解题型突破 · 2023–2026 真题与北京名校模考精选",
        color: "2B6CB0",
        bold: true,
        sizeHalfPt: 21,
        fontEastAsia: "SimHei",
      },
    ],
  });

  blocks.push({
    style: "DocTitle",
    spaceBeforeDxa: 100,
    spaceAfterDxa: 100,
    runs: [
      {
        text: "英语阅读理解：标题与主旨选择专项训练",
        color: "1A365D",
        bold: true,
        sizeHalfPt: 44,
        fontEastAsia: "SimHei",
      },
    ],
  });

  blocks.push({
    align: "center",
    spaceBeforeDxa: 0,
    spaceAfterDxa: 260,
    bottomBorderColor: "2B6CB0",
    runs: [
      {
        text: "最佳标题（Best Title）  ·  主旨大意（Main Idea）  ·  写作目的（Author's Purpose）",
        color: "4A5568",
        sizeHalfPt: 22,
        fontEastAsia: "SimSun",
      },
    ],
  });

  // 4-column overview card grid (total = 9386 dxa)
  const statCardTable: DocxTable = {
    kind: "table",
    columnWidthsDxa: [2346, 2347, 2347, 2346],
    borders: { outerColor: "BEE3F8", innerColor: "BEE3F8", outerSz: 8, innerSz: 6 },
    cellMarginsDxa: { top: 90, bottom: 90, left: 100, right: 100 },
    rows: [
      {
        cells: [
          statCell("覆盖试卷", `${stats.paperCount} 份`, "1A365D", "EBF4FF"),
          statCell("精选篇目", `${stats.passageCount} 篇`, "1A365D", "EBF4FF"),
          statCell("专项设问", `${stats.questionCount} 题`, "1A365D", "EBF4FF"),
          statCell("参考答案覆盖", `${stats.answeredCount}/${stats.questionCount} (${coveragePct})`, "276749", "F0FFF4"),
        ],
      },
      {
        cells: [
          statCell("最佳标题 Best Title", `${stats.byCategory.best_title} 题`, "1E4E8C", "F7FAFC"),
          statCell("主旨大意 Main Idea", `${stats.byCategory.main_idea} 题`, "276749", "F7FAFC"),
          statCell("写作目的 Purpose", `${stats.byCategory.author_purpose} 题`, "744210", "F7FAFC"),
          statCell("真题 / 二模 / 一模 / 期末", `${stats.byTierGroup.gaokao.passages} / ${stats.byTierGroup.mock2.passages} / ${stats.byTierGroup.mock1.passages} / ${stats.byTierGroup.term_school.passages} 篇`, "2D3748", "F7FAFC"),
        ],
      },
    ],
  };
  blocks.push(statCardTable);

  // Strategy tips callout box
  blocks.push({
    spaceBeforeDxa: 240,
    spaceAfterDxa: 80,
    keepNext: true,
    runs: [
      {
        text: "▍标题与主旨选择高分答题策略（考前速览）",
        bold: true,
        color: "1A365D",
        sizeHalfPt: 24,
        fontEastAsia: "SimHei",
      },
    ],
  });

  const tipsTable: DocxTable = {
    kind: "table",
    columnWidthsDxa: [PRINTABLE_WIDTH_DXA],
    borders: { outerColor: "90CDF4", innerColor: "E2E8F0", outerSz: 8, innerSz: 4 },
    cellMarginsDxa: { top: 100, bottom: 100, left: 160, right: 160 },
    rows: [
      {
        cells: [
          {
            shadingFill: "F7FAFC",
            borders: { left: "2B6CB0" },
            paragraphs: [
              strategyLine(
                "1. 最佳标题（Best Title）：",
                "紧扣全篇高频核心名词与首尾段主题句。排除“以偏概全”（仅对应某一段细节）和“范围过大”（脱离文章具体限定对象）的干扰项；好标题应兼顾 概括性 + 精准性 + 适度醒目。",
              ),
              strategyLine(
                "2. 主旨大意（Main Idea / Message）：",
                "速抓语篇结构：说明/议论文重点关注转折词（but, however, in fact）与研究结论（research shows / find that）；记叙文重在结尾升华句或人物态度转变处。",
              ),
              strategyLine(
                "3. 写作目的（Author's Purpose）：",
                "先判文体再定首动词——科普说明文常用 introduce / explain / explore；观点倡议常用 advocate / call on / warn；人物故事常用 share / honor / inspire；资讯报道常用 inform / report。",
              ),
              strategyLine(
                "4. 使用说明：",
                "第一部分「专项刷题区」不附带任何答案，建议每篇限时 6–7 分钟独立完成并填写【我的答案】；完成后翻至第二部分「参考答案与解析区」对照速查表批改并复盘错因。",
              ),
            ],
          },
        ],
      },
    ],
  };
  blocks.push(tipsTable);

  return blocks;
}

function statCell(label: string, value: string, valueColor: string, fill: string): {
  shadingFill: string;
  align: "center";
  paragraphs: DocxParagraph[];
} {
  return {
    shadingFill: fill,
    align: "center",
    paragraphs: [
      {
        align: "center",
        spaceBeforeDxa: 20,
        spaceAfterDxa: 20,
        lineSpacing: 240,
        runs: [{ text: label, color: "4A5568", sizeHalfPt: 18, fontEastAsia: "SimSun" }],
      },
      {
        align: "center",
        spaceBeforeDxa: 0,
        spaceAfterDxa: 20,
        lineSpacing: 260,
        runs: [{ text: value, bold: true, color: valueColor, sizeHalfPt: 22, fontEastAsia: "SimHei" }],
      },
    ],
  };
}

function strategyLine(prefix: string, body: string): DocxParagraph {
  return {
    spaceBeforeDxa: 40,
    spaceAfterDxa: 50,
    lineSpacing: 288,
    runs: [
      { text: prefix, bold: true, color: "1A365D", sizeHalfPt: 20, fontEastAsia: "SimHei" },
      { text: body, color: "2D3748", sizeHalfPt: 20, fontEastAsia: "SimSun" },
    ],
  };
}

function buildDirectoryBlocks(passages: WorkbookPassage[]): DocxBlock[] {
  const blocks: DocxBlock[] = [];

  blocks.push({
    style: "Heading1",
    pageBreakBefore: true,
    keepNext: true,
    runs: [{ text: "目录索引 · 篇目总览" }],
  });

  blocks.push({
    spaceBeforeDxa: 0,
    spaceAfterDxa: 120,
    keepNext: true,
    runs: [
      {
        text: `共收录 ${passages.length} 篇阅读理解，按「高考真题 → 北京二模 → 北京一模 → 期末/期中/名校」排序。`,
        color: "4A5568",
        sizeHalfPt: 20,
      },
    ],
  });

  // Total width = 9386 dxa: 640 + 4046 + 900 + 2300 + 1500 = 9386
  const rows: DocxTable["rows"] = [
    {
      isHeader: true,
      cells: [
        { runs: [{ text: "序号", bold: true, color: "FFFFFF", sizeHalfPt: 19, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
        { runs: [{ text: "来源试卷", bold: true, color: "FFFFFF", sizeHalfPt: 19, fontEastAsia: "SimHei" }], align: "left", shadingFill: "1A365D" },
        { runs: [{ text: "篇目", bold: true, color: "FFFFFF", sizeHalfPt: 19, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
        { runs: [{ text: "题型分类", bold: true, color: "FFFFFF", sizeHalfPt: 19, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
        { runs: [{ text: "题号", bold: true, color: "FFFFFF", sizeHalfPt: 19, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
      ],
    },
  ];

  passages.forEach((p, idx) => {
    const zebra = idx % 2 === 1 ? "F7FAFC" : "FFFFFF";
    const uniqueCats = Array.from(new Set(p.questions.map((q) => CATEGORY_LABELS[q.category]))).join(" / ");
    const qNos = p.questions.map((q) => `Q${q.questionNo}`).join(", ");
    rows.push({
      cells: [
        { runs: [{ text: formatSeq(idx), bold: true, color: "2B6CB0", sizeHalfPt: 18 }], align: "center", shadingFill: zebra },
        { runs: [{ text: p.paperTitle, color: "1A202C", sizeHalfPt: 18 }], align: "left", shadingFill: zebra },
        { runs: [{ text: `Passage ${p.passageLabel}`, color: "2D3748", sizeHalfPt: 18 }], align: "center", shadingFill: zebra },
        { runs: [{ text: uniqueCats, color: "2D3748", sizeHalfPt: 18 }], align: "center", shadingFill: zebra },
        { runs: [{ text: qNos, color: "4A5568", sizeHalfPt: 18 }], align: "center", shadingFill: zebra },
      ],
    });
  });

  blocks.push({
    kind: "table",
    columnWidthsDxa: [640, 4046, 900, 2300, 1500],
    borders: "minimal",
    cellMarginsDxa: { top: 45, bottom: 45, left: 80, right: 80 },
    rows,
  });

  return blocks;
}

function buildPracticeBlocks(passages: WorkbookPassage[]): DocxBlock[] {
  const blocks: DocxBlock[] = [];

  blocks.push({
    style: "Heading1",
    pageBreakBefore: true,
    keepNext: true,
    runs: [{ text: "第一部分 · 专项刷题区（不含答案）" }],
  });

  blocks.push({
    spaceBeforeDxa: 0,
    spaceAfterDxa: 140,
    runs: [
      {
        text: "提示：本部分仅保留原文与设问，请先独立完成作答并在每篇末尾填写【我的答案】，全部完成后再统一翻至第二部分核对解析。",
        color: "4A5568",
        sizeHalfPt: 20,
      },
    ],
  });

  // Assign global sequential indices matching Directory and Part 2
  const indexed = passages.map((p, idx) => ({ passage: p, seq: formatSeq(idx) }));

  for (const group of TIER_GROUPS) {
    const groupItems = indexed.filter((item) => toTierGroup(item.passage.tier) === group.key);
    if (groupItems.length === 0) continue;

    const groupQuestionCount = groupItems.reduce((sum, item) => sum + item.passage.questions.length, 0);

    blocks.push({
      spaceBeforeDxa: 200,
      spaceAfterDxa: 100,
      keepNext: true,
      keepLines: true,
      leftBorderColor: group.accentColor,
      leftBorderSize: 32,
      shadingFill: group.fillColor,
      runs: [
        {
          text: `${group.title}  `,
          bold: true,
          color: group.accentColor,
          sizeHalfPt: 26,
          fontEastAsia: "SimHei",
        },
        {
          text: `（${groupItems.length} 篇 / ${groupQuestionCount} 题）`,
          bold: true,
          color: "4A5568",
          sizeHalfPt: 20,
          fontEastAsia: "SimSun",
        },
        {
          text: `\n${group.subtitle}`,
          color: "4A5568",
          sizeHalfPt: 18,
          fontEastAsia: "SimSun",
        },
      ],
    });

    for (const { passage, seq } of groupItems) {
      const catTags = Array.from(new Set(passage.questions.map((q) => CATEGORY_LABELS[q.category]))).join(" · ");

      // Entry Header Badge
      blocks.push({
        style: "Heading2",
        keepNext: true,
        keepLines: true,
        leftBorderColor: group.accentColor,
        shadingFill: "EDF2F7",
        spaceBeforeDxa: 220,
        spaceAfterDxa: 90,
        runs: [
          {
            text: `[${seq}] `,
            bold: true,
            color: group.accentColor,
            sizeHalfPt: 22,
            fontAscii: "Times New Roman",
          },
          {
            text: `${passage.paperTitle} · Passage ${passage.passageLabel} `,
            bold: true,
            color: "1A365D",
            sizeHalfPt: 22,
            fontEastAsia: "SimHei",
          },
          {
            text: `[${catTags}]`,
            bold: true,
            color: "2B6CB0",
            sizeHalfPt: 20,
            fontEastAsia: "SimHei",
          },
        ],
      });

      // Render passage title only if it won't spoil a best_title question
      if (passage.passageTitle && !passage.questions.some((q) => q.category === "best_title")) {
        blocks.push({
          align: "center",
          keepNext: true,
          spaceBeforeDxa: 40,
          spaceAfterDxa: 80,
          runs: [
            {
              text: passage.passageTitle,
              bold: true,
              color: "1A202C",
              sizeHalfPt: 23,
              fontAscii: "Times New Roman",
              fontEastAsia: "SimSun",
            },
          ],
        });
      }

      // Reading Passage Paragraphs
      for (const para of passage.paragraphs) {
        blocks.push({
          style: "PassageBody",
          runs: [
            {
              text: para,
              sizeHalfPt: 22,
              fontAscii: "Times New Roman",
              fontEastAsia: "SimSun",
            },
          ],
        });
      }

      // Targeted Questions (NO answers shown!)
      for (const q of passage.questions) {
        const typeLabel = CATEGORY_LABELS[q.category];
        const typeColor = CATEGORY_COLORS[q.category];

        blocks.push({
          style: "QuestionStem",
          keepNext: true,
          keepLines: true,
          runs: [
            {
              text: `${q.questionNo}. `,
              bold: true,
              color: "1A365D",
              sizeHalfPt: 22,
            },
            {
              text: `${q.stem} `,
              bold: true,
              color: "1A202C",
              sizeHalfPt: 22,
            },
            {
              text: `[${typeLabel}]`,
              bold: true,
              color: typeColor,
              sizeHalfPt: 18,
              fontEastAsia: "SimHei",
            },
          ],
        });

        q.options.forEach((opt, optIdx) => {
          blocks.push({
            style: "OptionLine",
            keepNext: optIdx < q.options.length - 1,
            keepLines: true,
            runs: [
              {
                text: `${opt.label}. `,
                bold: true,
                color: "2D3748",
                sizeHalfPt: 21,
              },
              {
                text: opt.text,
                color: "1A202C",
                sizeHalfPt: 21,
              },
            ],
          });
        });
      }

      // Self-check box
      const qPrompts = passage.questions.map((q) => `Q${q.questionNo}: ____`).join("   ");
      blocks.push({
        keepLines: true,
        spaceBeforeDxa: 80,
        spaceAfterDxa: 160,
        shadingFill: "F7FAFC",
        leftBorderColor: "CBD5E0",
        leftBorderSize: 12,
        runs: [
          {
            text: `【我的答案：${qPrompts}】    【用时：____ 分 ____ 秒】    【自评：□ 把握较大  □ 犹豫待复盘】`,
            color: "4A5568",
            sizeHalfPt: 18,
            fontEastAsia: "SimSun",
          },
        ],
      });
    }
  }

  return blocks;
}

function buildAnswerGridTable(passages: WorkbookPassage[]): DocxTable {
  // Flatten questions in sequential order
  const items: Array<{ label: string; answer: string }> = [];
  passages.forEach((p, idx) => {
    const seq = formatSeq(idx);
    const shortTitle = shortenPaperTitle(p.paperTitle, 12);
    for (const q of p.questions) {
      items.push({
        label: `[${seq}] ${shortTitle}·${p.passageLabel}·Q${q.questionNo}`,
        answer: q.answer ?? "—",
      });
    }
  });

  // 3 pairs per row = 6 columns: [2329, 800] * 3 = 9387 -> adjust last col to 799 -> 9386
  const colWidths = [2329, 800, 2329, 800, 2329, 799];
  const rows: DocxTable["rows"] = [
    {
      isHeader: true,
      cells: [
        { runs: [{ text: "序号 · 试卷 · 题号", bold: true, color: "FFFFFF", sizeHalfPt: 18, fontEastAsia: "SimHei" }], align: "left", shadingFill: "1A365D" },
        { runs: [{ text: "答案", bold: true, color: "FFFFFF", sizeHalfPt: 18, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
        { runs: [{ text: "序号 · 试卷 · 题号", bold: true, color: "FFFFFF", sizeHalfPt: 18, fontEastAsia: "SimHei" }], align: "left", shadingFill: "1A365D" },
        { runs: [{ text: "答案", bold: true, color: "FFFFFF", sizeHalfPt: 18, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
        { runs: [{ text: "序号 · 试卷 · 题号", bold: true, color: "FFFFFF", sizeHalfPt: 18, fontEastAsia: "SimHei" }], align: "left", shadingFill: "1A365D" },
        { runs: [{ text: "答案", bold: true, color: "FFFFFF", sizeHalfPt: 18, fontEastAsia: "SimHei" }], align: "center", shadingFill: "1A365D" },
      ],
    },
  ];

  for (let i = 0; i < items.length; i += 3) {
    const rowIdx = Math.floor(i / 3);
    const zebra = rowIdx % 2 === 1 ? "F7FAFC" : "FFFFFF";
    const cells: DocxTable["rows"][number]["cells"] = [];

    for (let j = 0; j < 3; j += 1) {
      const entry = items[i + j];
      if (entry) {
        const hasAns = entry.answer !== "—";
        cells.push({
          runs: [{ text: entry.label, color: "2D3748", sizeHalfPt: 17 }],
          align: "left",
          shadingFill: zebra,
        });
        cells.push({
          runs: [
            {
              text: entry.answer,
              bold: true,
              color: hasAns ? "276749" : "A0AEC0",
              sizeHalfPt: 19,
            },
          ],
          align: "center",
          shadingFill: hasAns ? "F0FFF4" : zebra,
        });
      } else {
        cells.push({ runs: [{ text: "" }], shadingFill: zebra });
        cells.push({ runs: [{ text: "" }], shadingFill: zebra });
      }
    }
    rows.push({ cells });
  }

  return {
    kind: "table",
    columnWidthsDxa: colWidths,
    borders: "default",
    cellMarginsDxa: { top: 40, bottom: 40, left: 65, right: 65 },
    rows,
  };
}

function buildExplanationRuns(explanation: string): DocxTextRun[] {
  const runs: DocxTextRun[] = [];
  const lines = explanation.split(/\n+/).map((l) => l.trim()).filter((l) => l.length > 0);
  lines.forEach((line, idx) => {
    if (idx > 0) runs.push({ text: "\n" });
    const tagMatch = line.match(/^(【(?:导语|详解|分析|答案|解析|点睛)】)\s*(.*)$/);
    if (tagMatch) {
      runs.push({
        text: `${tagMatch[1]} `,
        bold: true,
        color: "1A365D",
        sizeHalfPt: 20,
        fontEastAsia: "SimHei",
      });
      runs.push({
        text: tagMatch[2] ?? "",
        color: "2D3748",
        sizeHalfPt: 20,
        fontEastAsia: "SimSun",
      });
    } else {
      runs.push({
        text: line,
        color: "2D3748",
        sizeHalfPt: 20,
        fontEastAsia: "SimSun",
      });
    }
  });
  return runs;
}

function buildAnswerBlocks(passages: WorkbookPassage[]): DocxBlock[] {
  const blocks: DocxBlock[] = [];

  blocks.push({
    style: "Heading1",
    pageBreakBefore: true,
    keepNext: true,
    runs: [{ text: "第二部分 · 参考答案与解析区" }],
  });

  blocks.push({
    style: "Heading3",
    keepNext: true,
    runs: [{ text: "2.1 答案速查总表（Quick Answer Key）" }],
  });

  blocks.push(buildAnswerGridTable(passages));

  blocks.push({
    style: "Heading3",
    spaceBeforeDxa: 260,
    spaceAfterDxa: 100,
    keepNext: true,
    runs: [{ text: "2.2 逐篇参考答案与原卷解析" }],
  });

  passages.forEach((p, idx) => {
    const seq = formatSeq(idx);

    blocks.push({
      keepNext: true,
      keepLines: true,
      leftBorderColor: "276749",
      leftBorderSize: 24,
      shadingFill: "F0FFF4",
      spaceBeforeDxa: 180,
      spaceAfterDxa: 70,
      runs: [
        {
          text: `[${seq}] `,
          bold: true,
          color: "276749",
          sizeHalfPt: 21,
        },
        {
          text: `${p.paperTitle} · Passage ${p.passageLabel}`,
          bold: true,
          color: "1A365D",
          sizeHalfPt: 21,
          fontEastAsia: "SimHei",
        },
      ],
    });

    if (p.passageOverview) {
      const overviewText = /^【导语】/.test(p.passageOverview)
        ? p.passageOverview
        : `【导语】${p.passageOverview}`;
      blocks.push({
        style: "ExplanationBody",
        keepNext: true,
        spaceBeforeDxa: 20,
        spaceAfterDxa: 50,
        runs: buildExplanationRuns(overviewText),
      });
    }

    for (const q of p.questions) {
      const catLabel = CATEGORY_LABELS[q.category];
      const hasExp = Boolean(q.explanation);
      const ansText = q.answer ?? "暂无（原卷未附答案）";

      blocks.push({
        keepNext: hasExp,
        keepLines: true,
        spaceBeforeDxa: 40,
        spaceAfterDxa: 40,
        leftIndentDxa: 160,
        runs: [
          {
            text: `第 ${q.questionNo} 题 `,
            bold: true,
            color: "1A202C",
            sizeHalfPt: 21,
            fontEastAsia: "SimHei",
          },
          {
            text: `[${catLabel}]  `,
            bold: true,
            color: CATEGORY_COLORS[q.category],
            sizeHalfPt: 19,
            fontEastAsia: "SimHei",
          },
          {
            text: "参考答案：",
            color: "4A5568",
            sizeHalfPt: 20,
            fontEastAsia: "SimSun",
          },
          {
            text: ` ${ansText} `,
            bold: true,
            color: q.answer ? "276749" : "A0AEC0",
            ...(q.answer ? { highlight: "green" as const } : {}),
            sizeHalfPt: 22,
          },
        ],
      });

      if (q.explanation) {
        blocks.push({
          style: "ExplanationBody",
          spaceBeforeDxa: 20,
          spaceAfterDxa: 80,
          runs: buildExplanationRuns(q.explanation),
        });
      } else {
        blocks.push({
          style: "ExplanationBody",
          spaceBeforeDxa: 0,
          spaceAfterDxa: 70,
          runs: [
            {
              text: "说明：原卷参考答案仅提供标准选项字母，未附详细文字解析。",
              italic: true,
              color: "718096",
              sizeHalfPt: 18,
              fontEastAsia: "SimSun",
            },
          ],
        });
      }
    }
  });

  return blocks;
}

export interface BuildWorkbookOptions {
  inputJsonPath?: string;
  outputDocxPath?: string;
}

export interface BuildWorkbookResult {
  outputDocxPath: string;
  bytes: number;
  stats: WorkbookStats;
}

export function renderTitleMainIdeaDocxBuffer(passages: WorkbookPassage[]): {
  buffer: Buffer;
  stats: WorkbookStats;
} {
  const sorted = sortWorkbookPassages(passages);
  const stats = computeWorkbookStats(sorted);

  const blocks: DocxBlock[] = [
    ...buildCoverBlocks(stats),
    ...buildDirectoryBlocks(sorted),
    ...buildPracticeBlocks(sorted),
    ...buildAnswerBlocks(sorted),
  ];

  const buffer = generateDocxBuffer({
    title: "英语阅读理解：标题与主旨选择专项训练",
    subject: "高中英语阅读理解（最佳标题 / 主旨大意 / 写作目的）专项训练",
    creator: "Jingshibang English Practice Builder",
    headerText: "高考英语阅读理解专项训练 · 标题与主旨选择（真题 & 北京模考精选）",
    differentFirstPage: true,
    blocks,
  });

  return { buffer, stats };
}

export async function buildEnglishTitleMainIdeaDocx(
  options: BuildWorkbookOptions = {},
): Promise<BuildWorkbookResult> {
  const inputJsonPath =
    options.inputJsonPath ?? path.join(config.dataDir, "english-title-main-idea.json");
  const outputDocxPath =
    options.outputDocxPath ??
    path.join(config.outputDir, "英语阅读理解_标题与主旨选择专项训练.docx");

  const rawText = await fs.readFile(inputJsonPath, "utf8");
  const parsedJson = JSON.parse(rawText) as unknown;
  const passages = parseExtractedDataset(parsedJson);

  if (passages.length === 0) {
    throw new Error(`No valid passages found in ${inputJsonPath}`);
  }

  const { buffer, stats } = renderTitleMainIdeaDocxBuffer(passages);

  await ensureDir(path.dirname(outputDocxPath));
  await atomicWrite(outputDocxPath, buffer);

  return {
    outputDocxPath,
    bytes: buffer.length,
    stats,
  };
}

async function main(): Promise<void> {
  const inputArg = process.argv[2];
  const outputArg = process.argv[3];
  const result = await buildEnglishTitleMainIdeaDocx({
    ...(inputArg ? { inputJsonPath: path.resolve(inputArg) } : {}),
    ...(outputArg ? { outputDocxPath: path.resolve(outputArg) } : {}),
  });
  console.log(JSON.stringify(result, null, 2));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch((err) => {
    console.error(err);
    process.exitCode = 1;
  });
}
