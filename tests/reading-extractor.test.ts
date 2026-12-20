import { describe, expect, it } from "vitest";
import {
  classifyTargetQuestion,
  cleanEnglishProse,
  extractPaperAnswers,
  extractReadingSection1Lines,
  joinLinesIntoParagraphs,
  parseReadingSectionPassages,
  passageFingerprint,
  type CleanedLine,
} from "../src/english/reading-extractor.js";

function makeLine(text: string, opts: { left?: number; top?: number; pageNo?: number; right?: number } = {}): CleanedLine {
  const left = opts.left ?? 54;
  const top = opts.top ?? 100;
  const right = opts.right ?? left + text.length * 6;
  return {
    text,
    left,
    top,
    right,
    bottom: top + 12,
    fontSize: 11,
    items: [],
    pageNo: opts.pageNo ?? 1,
    pageWidth: 596,
    pageHeight: 842,
  };
}

describe("classifyTargetQuestion", () => {
  it("classifies best_title, main_idea, and author_purpose accurately", () => {
    expect(classifyTargetQuestion("Which would be the best title for the passage?")).toBe("best_title");
    expect(classifyTargetQuestion("What can be a suitable title for the text?")).toBe("best_title");
    expect(classifyTargetQuestion("What is the passage mainly about?")).toBe("main_idea");
    expect(classifyTargetQuestion("What message does the passage deliver?")).toBe("main_idea");
    expect(classifyTargetQuestion("What is the main purpose of the passage?")).toBe("author_purpose");
    expect(classifyTargetQuestion("What does the author mainly do in this passage?")).toBe("author_purpose");
    expect(classifyTargetQuestion("The text is mainly written to ______.")).toBe("author_purpose");
  });

  it("excludes paragraph-level, local rhetorical purpose, and detail questions", () => {
    expect(classifyTargetQuestion("What is Paragraph 2 mainly about?")).toBeNull();
    expect(classifyTargetQuestion("What is the main idea of the last paragraph?")).toBeNull();
    expect(classifyTargetQuestion("What does the author intend to do by mentioning the brightness of Earth?")).toBeNull();
    expect(classifyTargetQuestion("What's the author's aim of quoting Gitanjali's words?")).toBeNull();
    expect(classifyTargetQuestion("What can we learn about AI from the passage?")).toBeNull();
    expect(classifyTargetQuestion("Who is the passage mainly intended for?")).toBeNull();
    expect(classifyTargetQuestion("Where is this text probably taken from?")).toBeNull();
  });

  it("distinguishes Passage B moral takeaways from Passage C/D detail learn-from questions", () => {
    const moralOpts = {
      A: "Practice makes perfect.",
      B: "Patience is a cure of anxiety.",
      C: "Failure is the mother of success.",
      D: "Stay true to yourself.",
    };
    const storyDetailOpts = {
      A: "The director asked the band to play louder.",
      B: "The band adjusted their song style to suit the elderly.",
      C: "They played two songs.",
      D: "The audience clapped.",
    };
    expect(
      classifyTargetQuestion("What can we learn from this passage?", moralOpts, {
        passageLabel: "B",
        isLastQuestion: true,
      }),
    ).toBe("main_idea");
    expect(
      classifyTargetQuestion("What can we learn from this passage?", storyDetailOpts, {
        passageLabel: "B",
        isLastQuestion: false,
      }),
    ).toBeNull();
    expect(
      classifyTargetQuestion("What can we learn from this passage?", moralOpts, {
        passageLabel: "C",
        isLastQuestion: true,
      }),
    ).toBeNull();
    expect(classifyTargetQuestion("What can we learn from this story?")).toBe("main_idea");
  });
});

describe("prose cleaning and paragraph reconstruction", () => {
  it("preserves real hyphenated compounds across line breaks and fixes missing spaces after periods", () => {
    expect(cleanEnglishProse("here’s what we’ve found.Study Buddy")).toBe("here’s what we’ve found. Study Buddy");
    expect(cleanEnglishProse("just the opposite.My heart sank.")).toBe("just the opposite. My heart sank.");
    expect(cleanEnglishProse("Visit example.com for details.")).toBe("Visit example.com for details.");

    const paras = joinLinesIntoParagraphs([
      makeLine("First paragraph starts with well-", { left: 75, top: 100, right: 540 }),
      makeLine("being and ends properly.", { left: 54, top: 123, right: 260 }),
      makeLine("Second paragraph is indented.", { left: 75, top: 146, right: 320 }),
    ]);
    expect(paras).toEqual([
      "First paragraph starts with well-being and ends properly.",
      "Second paragraph is indented.",
    ]);
  });

  it("stops reading section 1 at 第二节（...） and drops wrapped Chinese instruction fragments", () => {
    const lines = [
      makeLine("第二部分 阅读理解（共两节，38 分）"),
      makeLine("第一节（共 14 小题；每小题 2 分，共 28 分）"),
      makeLine("阅读下列短文，从每题所给的 A、B、C、D 四个选项"),
      makeLine("中，选出最佳选项，并在答题卡上将该项涂黑。"),
      makeLine("A"),
      makeLine("Volunteers Wanted for our summer camp."),
      makeLine("第二节（共 5 小题；每小题 2 分，共 10 分）"),
      makeLine("Gapped passage text that must not appear."),
    ];
    const s1 = extractReadingSection1Lines(lines, -1);
    expect(s1.map((l) => l.text)).toEqual(["A", "Volunteers Wanted for our summer camp."]);
  });
});

describe("parseReadingSectionPassages", () => {
  it("parses passages with or without A/B/C/D labels and ignores numbered lists inside passages", () => {
    const lines: CleanedLine[] = [
      makeLine("1. Bring your own pass.", { left: 70, top: 100 }),
      makeLine("2. Arrive before noon.", { left: 70, top: 123 }),
      makeLine("Enjoy the museum exhibition every weekend.", { left: 54, top: 146 }),
      makeLine("21. What is the purpose of the passage?", { left: 54, top: 169 }),
      makeLine("A. To explain rules. B. To invite visitors.", { left: 73, top: 192 }),
      makeLine("C. To share a story. D. To sell tickets.", { left: 73, top: 215 }),
      makeLine("When I was young, I loved reading books in the quiet library.", { left: 75, top: 238 }),
      makeLine("My grandfather always encouraged me to explore new worlds.", { left: 54, top: 261 }),
      makeLine("That passion stayed with me forever and shaped my career.", { left: 54, top: 284 }),
      makeLine("22. What can we learn from the passage?", { left: 54, top: 307 }),
      makeLine("A. Never give up.", { left: 73, top: 330 }),
      makeLine("B. Books broaden horizons.", { left: 73, top: 353 }),
      makeLine("C. Knowledge is power.", { left: 73, top: 376 }),
      makeLine("D. Time heals all.", { left: 73, top: 399 }),
    ];

    const passages = parseReadingSectionPassages(lines);
    expect(passages).toHaveLength(2);
    expect(passages[0]!.passageLabel).toBe("A");
    expect(passages[0]!.questions[0]!.questionNo).toBe(21);
    expect(passages[0]!.questions[0]!.options.B).toBe("To invite visitors.");
    expect(passages[1]!.passageLabel).toBe("B");
    expect(passages[1]!.questions[0]!.questionNo).toBe(22);
  });
});

describe("extractPaperAnswers and deduplication", () => {
  it("parses range grids, table grids, unnumbered clusters, and explanations", () => {
    const lines = [
      makeLine("参考答案"),
      makeLine("第二部分 阅读理解"),
      makeLine("21-23 BAC 24-25 DA"),
      makeLine("【导语】本文是一篇记叙文。"),
      makeLine("【24 题详解】考查主旨大意题。"),
      makeLine("35．G 36．E 37．D 38．C 39．F"),
    ];
    const ans = extractPaperAnswers(lines, 0, [21, 25], [21, 22, 23, 24, 25]);
    expect(ans.answers.get(21)).toBe("B");
    expect(ans.answers.get(23)).toBe("C");
    expect(ans.answers.get(24)).toBe("D");
    expect(ans.explanations.get(24)).toBe("考查主旨大意题。");

    const clusterLines = [
      makeLine("参考答案"),
      makeLine("三、阅读理解"),
      makeLine("CDA; DCAA; BBA; BDAB; CGBEA"),
    ];
    const qs = Array.from({ length: 14 }, (_, k) => 21 + k);
    const ans2 = extractPaperAnswers(clusterLines, 0, [21, 34], qs);
    expect(ans2.answers.get(21)).toBe("C");
    expect(ans2.answers.get(24)).toBe("D");
    expect(ans2.answers.get(34)).toBe("B");
  });

  it("computes identical fingerprints for identical passages", () => {
    const fp1 = passageFingerprint("The Language Exchange Programme allows students in pairs!");
    const fp2 = passageFingerprint("the language exchange programme allows students in pairs.");
    expect(fp1).toBe(fp2);
  });
});
