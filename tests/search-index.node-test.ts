import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { after, describe, it } from "node:test";
import { HttpCache } from "../src/crawler/cache.js";
import { CheckpointStore } from "../src/crawler/checkpoint.js";
import { DownloadQuotaGuard } from "../src/crawler/quota.js";
import { AppDatabase } from "../src/database/database.js";
import { Repository } from "../src/database/repository.js";
import { saveCuratedQuestion, searchCuratedQuestions } from "../src/index/curated.js";
import { parsePaperMetadata } from "../src/index/metadata.js";
import { searchIndexedPages } from "../src/index/search.js";
import {
  analyzePageQuality,
  analyzePaperPages,
  normalizeForSearch,
} from "../src/index/text-extract.js";

const tempDirs: string[] = [];

function makeTempDb(): { database: AppDatabase; dbPath: string } {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "jsb-index-test-"));
  tempDirs.push(dir);
  const dbPath = path.join(dir, "test.db");
  const database = new AppDatabase(dbPath);
  database.migrate();
  return { database, dbPath };
}

after(() => {
  for (const dir of tempDirs) {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

describe("node:sqlite AppDatabase compatibility", () => {
  it("supports Repository, nested SAVEPOINT transactions, CheckpointStore, QuotaGuard, and HttpCache Buffer round-trip", () => {
    const { database } = makeTempDb();
    try {
      const repo = new Repository(database.db);
      const paper = repo.upsertPaper({
        remoteId: "100001",
        title: "2026北京海淀高三（上）期中化学",
        year: 2026,
        region: "海淀",
        grade: "高三",
        subject: "化学",
        semester: "上",
        examType: "期中",
        sourceUrl: "https://www.jingshibang.com/home/#/paperDetail?id=100001",
        contentHash: "hash-1",
      });
      assert.equal(paper.created, true);

      // Nested transaction: inner savepoint rollback leaves outer work intact.
      const runNested = database.db.transaction(() => {
        repo.saveQuestion(
          paper.id,
          {
            number: "1",
            type: "single_choice",
            stem_markdown: "测试题干一",
            options: [
              { label: "a", markdown: "选项A" },
              { label: "b", markdown: "选项B" },
            ],
            images: [],
            confidence: 0.98,
            uncertain_regions: [],
            continues_from_previous_page: false,
            continues_on_next_page: false,
          },
          [1],
          null,
          0.98,
          [],
          "pdf_text",
        );

        assert.throws(() => {
          database.db.transaction(() => {
            repo.saveQuestion(
              paper.id,
              {
                number: "2",
                type: "short_answer",
                stem_markdown: "应该回滚的题干二",
                options: [],
                images: [],
                confidence: 0.9,
                uncertain_regions: [],
                continues_from_previous_page: false,
                continues_on_next_page: false,
              },
              [2],
              null,
              0.9,
              [],
              "pdf_text",
            );
            throw new Error("rollback inner");
          })();
        }, /rollback inner/);
      });
      runNested();

      assert.equal(repo.paperQuestionCount(paper.id), 1);
      const questions = repo.listPaperQuestions("100001");
      assert.equal(questions.length, 1);

      const checkpoints = new CheckpointStore(database.db);
      checkpoints.save("crawl", { keyword: "质子守恒", page: 2, paperId: "100001", previewPage: 3 });
      assert.equal(checkpoints.load("crawl")?.previewPage, 3);
      checkpoints.clear("crawl");
      assert.equal(checkpoints.load("crawl"), null);

      const quota = new DownloadQuotaGuard(database.db, 1);
      quota.assertAllowed("res-1", "2026-12-20");
      quota.record("res-1", "success", "2026-12-20");
      assert.equal(quota.usage("2026-12-20"), 1);
      assert.throws(() => quota.assertAllowed("res-2", "2026-12-20"), /quota/);

      const httpCache = new HttpCache(database.db);
      const payload = Buffer.from("hello-binary-pdf-bytes");
      httpCache.put("https://www.jingshibang.com/api/products?page=1&token=secret", { page: "1" }, payload, {
        etag: "etag-1",
      });
      const cached = httpCache.get("https://www.jingshibang.com/api/products?page=1&token=other", { page: "1" });
      assert.ok(cached);
      assert.equal(Buffer.isBuffer(cached.body), true);
      assert.equal(cached.body.toString("utf8"), "hello-binary-pdf-bytes");
      assert.equal(cached.etag, "etag-1");
    } finally {
      database.close();
    }
  });
});

describe("parsePaperMetadata", () => {
  it("parses Beijing districts, compilations, grades, semesters, and year ranges", () => {
    const m1 = parsePaperMetadata("2026北京大兴高二（下）期末语文");
    assert.deepEqual(m1, {
      year: 2026,
      minYear: 2026,
      maxYear: 2026,
      region: "大兴",
      grade: "高二",
      subject: "语文",
      semester: "下",
      examType: "期末",
      isCompilation: false,
    });

    const m2 = parsePaperMetadata("2024-2026北京高三二模化学汇编：盐类的水解");
    assert.deepEqual(m2, {
      year: 2026,
      minYear: 2024,
      maxYear: 2026,
      region: "北京",
      grade: "高三",
      subject: "化学",
      semester: null,
      examType: "汇编",
      isCompilation: true,
    });

    const m3 = parsePaperMetadata("2026全国高考真题化学汇编：水溶液中的离子反应与平衡章节综合（选择题）");
    assert.equal(m3.year, 2026);
    assert.equal(m3.region, "全国");
    assert.equal(m3.grade, "高三");
    assert.equal(m3.subject, "化学");
    assert.equal(m3.examType, "汇编");
    assert.equal(m3.isCompilation, true);

    const m4 = parsePaperMetadata("2025北京高考真题数学");
    assert.equal(m4.grade, "高三");
    assert.equal(m4.examType, "高考真题");
    assert.equal(m4.region, "北京");
    assert.equal(m4.subject, "数学");
  });
});

describe("text extraction & page analysis", () => {
  it("normalizes PUA, fullwidth ASCII, and Unicode dashes", () => {
    const normalized = normalizeForSearch("ｃ（Ｈ＋）－ｃ（ＯＨ－）\uE012　　２０２６•北京");
    assert.equal(normalized, "c(H+)-c(OH-) 2026·北京");
  });

  it("classifies good, partial_formula (PUA-heavy readable chemistry), and image_only pages", () => {
    const good = analyzePageQuality("这是一段正常的中文高三化学试题内容，包含足够多的可读汉字与字母数字 12345。");
    assert.equal(good.textQuality, "good");

    const partial = analyzePageQuality(
      `${"这是一段含有大量公式私有区符号的化学水溶液离子平衡题目与详解文字。".repeat(2)}${"\uE001".repeat(20)}`,
    );
    assert.equal(partial.textQuality, "partial_formula");
    assert.ok(partial.garbledRatio >= 0.05);

    const imageOnly = analyzePageQuality("  \uE001\uE002\n   12  ");
    assert.equal(imageOnly.textQuality, "image_only");
  });

  it("detects answer boundary, source tags, continuations, and pairs question/answer pages", () => {
    const rawPages = [
      [
        "1. （2026 贵州高考真题）滴定曲线如下，下列说法正确的是",
        "A. 缓冲体系",
        "B. Tc(HA)+(T-1)c(A-)+c(H+)=c(OH-)",
      ].join("\n"),
      [
        "（续上页）C. 突变范围",
        "D. pH接近7",
        "2. （2022·北京东城·统考一模）混合溶液中 0.06mol/L NaHCO3 与 0.04mol/L Na2CO3",
        "第2页/共4页",
      ].join("\n"),
      [
        "参考答案",
        "1. C",
        "【详解】电荷守恒与物料守恒联立得质子守恒关系式。",
      ].join("\n"),
      [
        "（续上页）综上选 C。",
        "2. C",
        "【详解】根据物料守恒与电荷守恒判断 2c(CO32-)+c(HCO3-)<c(Na+)。",
      ].join("\n"),
    ];

    const analyzed = analyzePaperPages(rawPages);
    assert.equal(analyzed.answerStartPage, 3);
    assert.equal(analyzed.pages[0]?.isAnswerPage, false);
    assert.equal(analyzed.pages[1]?.isAnswerPage, false);
    assert.equal(analyzed.pages[2]?.isAnswerPage, true);
    assert.equal(analyzed.pages[3]?.isAnswerPage, true);

    assert.deepEqual(analyzed.pages[0]?.sourceTags, ["2026 贵州高考真题"]);
    assert.deepEqual(analyzed.pages[1]?.sourceTags, ["2022·北京东城·统考一模"]);

    const q1 = analyzed.questionMap.find((q) => q.questionNo === "1");
    assert.ok(q1);
    assert.deepEqual(q1.questionPages, [1, 2]);
    assert.deepEqual(q1.answerPages, [3, 4]);
    assert.equal(q1.sourceLabel, "2026 贵州高考真题");

    const q2 = analyzed.questionMap.find((q) => q.questionNo === "2");
    assert.ok(q2);
    assert.deepEqual(q2.questionPages, [2]);
    assert.deepEqual(q2.answerPages, [4]);
    assert.equal(q2.sourceLabel, "2022·北京东城·统考一模");
  });
});

describe("hybrid searchIndexedPages and curated storage", () => {
  function seedSamplePaper(database: AppDatabase) {
    const db = database.db;
    const now = new Date().toISOString();
    const p1 = Number(
      db
        .prepare(
          `INSERT INTO papers(remote_id, title, year, region, grade, subject, semester, exam_type, source_url, first_seen_at, last_seen_at, content_hash)
           VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .run(
          "199720",
          "2026全国高考真题化学汇编：水溶液中的离子反应与平衡",
          2026,
          "全国",
          "高三",
          "化学",
          null,
          "汇编",
          "https://www.jingshibang.com/home/#/paperDetail?id=199720",
          now,
          now,
          "sha-199720",
        ).lastInsertRowid,
    );

    const p2 = Number(
      db
        .prepare(
          `INSERT INTO papers(remote_id, title, year, region, grade, subject, semester, exam_type, source_url, first_seen_at, last_seen_at, content_hash)
           VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
        )
        .run(
          "199999",
          "2025北京大兴高三化学扫描卷",
          2025,
          "大兴",
          "高三",
          "化学",
          null,
          "一模",
          "https://www.jingshibang.com/home/#/paperDetail?id=199999",
          now,
          now,
          "sha-199999",
        ).lastInsertRowid,
    );

    const pages = [
      {
        paperId: p1,
        title: "2026全国高考真题化学汇编：水溶液中的离子反应与平衡",
        pageNo: 1,
        text: "19. (2026 贵州高考真题) 用 NaOH 滴定 HA，存在缓冲体系 Tc(HA)+(T-1)c(A-)+c(H+)=c(OH-)",
        quality: "good",
        isAnswer: 0,
        qNums: ["19"],
        tags: ["2026 贵州高考真题"],
      },
      {
        paperId: p1,
        title: "2026全国高考真题化学汇编：水溶液中的离子反应与平衡",
        pageNo: 2,
        text: "19. C 电荷守恒与物料守恒联立得 2c(H+)=c(A-)-c(HA)+2c(OH-)，也可写作质子守恒。",
        quality: "good",
        isAnswer: 1,
        qNums: ["19"],
        tags: [],
      },
      {
        paperId: p1,
        title: "2026全国高考真题化学汇编：水溶液中的离子反应与平衡",
        pageNo: 3,
        text: "20. (2022·北京东城·统考一模) 混合溶液含 NaHCO3 和 Na2CO3，2c(CO32-)+c(HCO3-)<c(Na+)",
        quality: "good",
        isAnswer: 0,
        qNums: ["20"],
        tags: ["2022·北京东城·统考一模"],
      },
      {
        paperId: p2,
        title: "2025北京大兴高三化学扫描卷",
        pageNo: 1,
        text: "",
        quality: "image_only",
        isAnswer: 0,
        qNums: [],
        tags: [],
      },
    ];

    const insPage = db.prepare(
      `INSERT INTO paper_page_texts(
         paper_id, page_no, pdf_sha256, raw_text, search_text, char_count, cjk_count,
         garbled_ratio, text_quality, is_answer_page, question_numbers_json, source_tags_json, indexed_at
       ) VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
    );
    const insFts = db.prepare(
      "INSERT INTO paper_page_fts(rowid, title, search_text, source_tags) VALUES(?, ?, ?, ?)",
    );

    for (const p of pages) {
      const normalized = normalizeForSearch(p.text);
      const r = insPage.run(
        p.paperId,
        p.pageNo,
        "sha",
        p.text,
        normalized,
        normalized.length,
        0,
        0,
        p.quality,
        p.isAnswer,
        JSON.stringify(p.qNums),
        JSON.stringify(p.tags),
        now,
      );
      insFts.run(Number(r.lastInsertRowid), p.title, normalized, p.tags.join(" "));
    }

    db.prepare(
      `INSERT INTO paper_question_map(paper_id, question_no, question_pages_json, answer_pages_json, source_label)
       VALUES(?, '19', '[1]', '[2]', '2026 贵州高考真题')`,
    ).run(p1);
  }

  it("handles trigram FTS (>=3 chars), short LIKE (<3 chars), OR+AND, regex, embedded region, pairing, and unreadable warning", () => {
    const { database } = makeTempDb();
    try {
      seedSamplePaper(database);

      // FTS5 trigram + AND clause + regex + automatic pairing
      const r1 = searchIndexedPages(database.db, {
        subject: "化学",
        query: "质子守恒|电荷守恒+物料守恒",
        regex: "2c\\(",
      });
      assert.equal(r1.hits.length, 1);
      assert.equal(r1.hits[0]?.pageNo, 2);
      assert.deepEqual(r1.hits[0]?.pairedPages, [1]);
      assert.equal(r1.unreadableWarning.papersWithImageOnlyPages, 1);

      // Short (<3 char) query fallback
      const r2 = searchIndexedPages(database.db, {
        subject: "化学",
        query: "缓冲",
        scope: "question",
      });
      assert.equal(r2.hits.length, 1);
      assert.equal(r2.hits[0]?.pageNo, 1);
      assert.deepEqual(r2.hits[0]?.pairedPages, [2]);

      // Region matching embedded source_tags inside a national compilation
      const r3 = searchIndexedPages(database.db, {
        subject: "化学",
        region: "北京",
        regex: "2c\\(",
      });
      assert.equal(r3.hits.length, 1);
      assert.equal(r3.hits[0]?.pageNo, 3);
      assert.ok(r3.hits[0]?.sourceTags.includes("2022·北京东城·统考一模"));
    } finally {
      database.close();
    }
  });

  it("upserts and queries curated_questions", () => {
    const { database } = makeTempDb();
    try {
      saveCuratedQuestion(database.db, {
        paperRemoteId: "199720",
        questionNo: "19",
        sourceLabel: "2026 贵州高考真题",
        subject: "化学",
        grade: "高三",
        year: 2026,
        region: "贵州",
        questionPages: [9],
        answerPages: [30],
        tags: ["PBE", "滴定缓冲"],
        summary: "任意比例 HA/NaA 滴定分数 T 的加权 PBE",
        stemMarkdown: "$T c(\\mathrm{HA})+(T-1)c(\\mathrm{A}^-)+c(\\mathrm{H}^+)=c(\\mathrm{OH}^-)$",
      });

      // Upsert updates summary rather than duplicating.
      saveCuratedQuestion(database.db, {
        paperRemoteId: "199720",
        questionNo: "19",
        sourceLabel: "2026 贵州高考真题",
        subject: "化学",
        grade: "高三",
        year: 2026,
        region: "贵州",
        questionPages: [9],
        answerPages: [30],
        tags: ["PBE", "多组分缓冲"],
        summary: "更新：任意比例 HA/NaA 加权 PBE",
        stemMarkdown: "$T c(\\mathrm{HA})+(T-1)c(\\mathrm{A}^-)+c(\\mathrm{H}^+)=c(\\mathrm{OH}^-)$",
      });

      const found = searchCuratedQuestions(database.db, { subject: "化学", tag: "PBE", query: "贵州" });
      assert.equal(found.length, 1);
      assert.equal(found[0]?.summary, "更新：任意比例 HA/NaA 加权 PBE");
      assert.deepEqual(found[0]?.questionPages, [9]);
      assert.deepEqual(found[0]?.answerPages, [30]);
    } finally {
      database.close();
    }
  });
});
