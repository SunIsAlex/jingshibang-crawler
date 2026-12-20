import { describe, expect, it } from "vitest";
import {
  computeWorkbookStats,
  parseExtractedDataset,
  renderTitleMainIdeaDocxBuffer,
} from "../src/english/docx-builder.js";

describe("english title/main-idea docx builder", () => {
  it("parses dataset, sorts by tier, separates Part 1 from answers, and builds valid ZIP buffer", () => {
    const sample = {
      items: [
        {
          id: "2001-C",
          paperId: "2001",
          paperTitle: "2025北京海淀高三一模英语",
          tier: "mock1",
          year: 2025,
          passageLabel: "C",
          passageTitle: null,
          paragraphs: ["Paragraph one about urban trees.", "Paragraph two explains cooling effects."],
          passageOverview: "【导语】本文是一篇说明文，介绍城市绿化的降温作用。",
          questions: [
            {
              questionNo: 28,
              stem: "Which of the following is the best title for the passage?",
              options: {
                A: "Urban Heat Islands",
                B: "How Trees Cool Cities",
                C: "Planting More Flowers",
                D: "Climate Change Policy",
              },
              category: "best_title",
              answer: "B",
              explanation: "【详解】主旨大意题。全文围绕树木如何降低城市温度展开，故选B。",
            },
          ],
        },
        {
          id: "1001-D",
          paperId: "1001",
          paperTitle: "2026北京高考真题英语",
          tier: "gaokao",
          year: 2026,
          passageLabel: "D",
          passageTitle: null,
          paragraphs: ["Scientists have found a new way to recycle plastics.", "The method saves energy."],
          passageOverview: null,
          questions: [
            {
              questionNo: 34,
              stem: "What is the author's main purpose in writing this passage?",
              options: {
                A: "To warn against plastic waste.",
                B: "To introduce a novel recycling method.",
                C: "To criticize factory emissions.",
                D: "To compare energy sources.",
              },
              category: "author_purpose",
              answer: null,
              explanation: null,
            },
          ],
        },
      ],
    };

    const passages = parseExtractedDataset(sample);
    expect(passages).toHaveLength(2);
    expect(passages[0]?.tier).toBe("gaokao");
    expect(passages[1]?.tier).toBe("mock1");

    const stats = computeWorkbookStats(passages);
    expect(stats.paperCount).toBe(2);
    expect(stats.passageCount).toBe(2);
    expect(stats.questionCount).toBe(2);
    expect(stats.answeredCount).toBe(1);
    expect(stats.byCategory.best_title).toBe(1);
    expect(stats.byCategory.author_purpose).toBe(1);

    const { buffer } = renderTitleMainIdeaDocxBuffer(passages);
    // PKZIP local file header signature
    expect(buffer.subarray(0, 4).toString("hex")).toBe("504b0304");
    expect(buffer.length).toBeGreaterThan(2000);
  });
});
