import fs from "node:fs/promises";
import path from "node:path";
import {
  cleanEnglishProse,
  extractCleanedPages,
  findAnswerStartIndex,
  joinLinesIntoParagraphs,
} from "../dist/src/english/reading-extractor.js";

const MANIFEST_PATH = path.resolve("./data/english-papers-manifest.json");
const OUTPUT_PATH = path.resolve("./data/english-grammar-cloze.json");

const GRAMMAR_START_RE =
  /(?:^(?:二、\s*语法填空|第二节\s*语法填空|语法填空$)|阅读下[列面](?:短文|材料)[，,]\s*(?:根据短文内容填空|在空白处填入))/;

const GRAMMAR_STOP_RE =
  /^(?:第[二三四五]部分|[三四五]、)\s*[：:_—\s]*(?:阅读|写作|书面|完形|七选五|语言|应用文|短文改错)|^阅读下面?短文[，,]从每题所给|^阅读下列短文[，,]从每题所给|^第二节\s*[（(]\s*(?:满分|20\s*分|25\s*分)|^第一节\s*短文改错/;

function stripInlineInstruction(txt) {
  return txt
    .replace(/^(?:二、\s*语法填空|第二节(?:\s*语法填空)?)\s*[（(][^）)]*[）)]?\s*/g, "")
    .replace(/阅读下[列面](?:短文|材料)[，,]\s*(?:根据短文内容填空|在空白处填入)[^。]*[。.]?/g, "")
    .replace(/在未给提示词的空白处仅填写\s*1\s*个恰当的单词[，,]?\s*/g, "")
    .replace(/在给出提示词的空白处用括号内所给词的正确形式填空[。.]?\s*/g, "")
    .replace(/请在答题[卡纸]指定区域作答[。.]?\s*/g, "")
    .trim();
}

function isSectionInstructionLine(txt) {
  if (/^(?:二、\s*语法填空|第二节(?:\s|$|[（(：:])|语法填空$|阅读下[列面](?:短文|材料)[，,]|在未给提示词的空白处|处用括号内所给词的正确形式|请在答题[卡纸]|（?\s*共\s*\d+\s*[小]?题|共\s*\d+\s*分[）)]?$|在空白处填入|括号内单词的正确形式|正确形式填空[。.]?$|一个单词|单词的正确形式填空)/.test(txt)) {
    // Only treat as pure instruction if it does NOT also contain prose blanks
    if (!/_{2,}|[（(]\s*[a-zA-Z]{2,}\s*[）)]/.test(txt)) {
      return true;
    }
  }
  return false;
}

function splitGrammarSection(lines, answerStartIdx) {
  const examEndIdx = answerStartIdx >= 0 ? answerStartIdx : lines.length;
  let startIdx = -1;
  for (let i = 0; i < examEndIdx; i += 1) {
    const txt = lines[i].text.trim();
    if (GRAMMAR_START_RE.test(txt)) {
      startIdx = i;
      break;
    }
  }
  if (startIdx < 0) return [];

  const sectionLines = [];
  for (let i = startIdx; i < examEndIdx; i += 1) {
    const txt = lines[i].text.trim();
    if (i > startIdx && GRAMMAR_STOP_RE.test(txt)) {
      break;
    }
    sectionLines.push(lines[i]);
  }
  return sectionLines;
}

function splitIntoSubPassages(sectionLines) {
  const passages = [];
  let currentLabel = null;
  let currentLines = [];

  const flush = () => {
    const cleaned = [];
    for (const l of currentLines) {
      const txt = l.text.trim();
      if (isSectionInstructionLine(txt)) continue;
      const stripped = stripInlineInstruction(txt);
      if (stripped) {
        cleaned.push({ ...l, text: stripped });
      }
    }
    if (cleaned.length > 0) {
      passages.push({
        label: currentLabel,
        lines: cleaned,
      });
    }
    currentLines = [];
  };

  for (let i = 0; i < sectionLines.length; i += 1) {
    const line = sectionLines[i];
    const txt = line.text.trim();

    if (/^[A-C]$/.test(txt)) {
      flush();
      currentLabel = txt;
      continue;
    }

    if (
      /阅读下[列面](?:短文|材料)[，,]\s*(?:根据短文内容填空|在空白处填入)/.test(txt) &&
      currentLines.some((l) => !isSectionInstructionLine(l.text.trim()))
    ) {
      flush();
      currentLabel = currentLabel || ["A", "B", "C"][passages.length] || null;
      const remainder = stripInlineInstruction(txt);
      if (remainder) currentLines.push({ ...line, text: remainder });
      continue;
    }

    currentLines.push(line);
  }
  flush();
  return passages;
}

function detectBlankRange(rawText) {
  // Check explicit underscored blanks or `N (word)` or `(N)` patterns without `\b` before `_`
  const candidates = [11, 56, 36, 41, 61, 1];
  for (const start of candidates) {
    const reExplicit = new RegExp(
      `(?:_{2,}\\s*${start}(?!\\d)|(?<!\\d)${start}\\s*_{2,}|(?<!\\d)${start}\\s*[（(][a-zA-Z]{2,}|[（(]\\s*${start}\\s*[）)]\\s*(?:_{2,}|[（(][a-zA-Z]))`,
    );
    if (reExplicit.test(rawText)) {
      return { range: [start, start + 9], parenNumbered: false };
    }
  }
  // Check `(1) ... (2) ...` numbered style (2022全国甲卷 style)
  if (/[（(]\s*1\s*[）)]/.test(rawText) && /[（(]\s*2\s*[）)]/.test(rawText) && /[（(]\s*10\s*[）)]/.test(rawText)) {
    return { range: [1, 10], parenNumbered: true };
  }
  // Fallback: sequential standalone numbers
  for (const start of [11, 56, 36, 41, 61]) {
    let pos = -1;
    let hits = 0;
    for (let q = start; q <= start + 4; q += 1) {
      const re = new RegExp(`(?<![\\d./:-])${q}(?![\\d.%:/-])`, "g");
      re.lastIndex = pos + 1;
      const m = re.exec(rawText);
      if (m) {
        hits += 1;
        pos = m.index;
      }
    }
    if (hits >= 4) return { range: [start, start + 9], parenNumbered: false };
  }
  return { range: [11, 20], parenNumbered: false };
}

function findBlankMarkersInPassage(passageText, expectedQNos, parenNumbered) {
  const markers = [];
  let cursor = 0;

  for (let idx = 0; idx < expectedQNos.length; idx += 1) {
    const qNo = expectedQNos[idx];
    const slice = passageText.slice(cursor);

    let m = null;
    if (parenNumbered) {
      const parenRe = new RegExp(`[（(]\\s*${qNo}\\s*[）)](?:\\s*_{2,})?`);
      m = parenRe.exec(slice);
    }

    // 1. Underscore-wrapped pattern: `____36____`, `___56___`, `11.____`, `____11`, `11____`
    if (!m) {
      const underscoredRe = new RegExp(
        `(?:_{2,}\\s*${qNo}(?!\\d)(?:\\s*_{2,})?|(?<!\\d)${qNo}\\s*[.．、]?\\s*_{2,})`,
      );
      m = underscoredRe.exec(slice);
    }

    // 2. `qNo (promptWord)` (PDF dropped underline vector stroke)
    if (!m) {
      const withHintRe = new RegExp(
        `(?<![\\d./:-])${qNo}(?![\\d.%:/-])\\s*(?=[（(]\\s*[a-zA-Z][a-zA-Z\\s/'-]{0,25}\\s*[）)])`,
      );
      m = withHintRe.exec(slice);
    }

    // 3. Standalone `qNo` in monotonic order
    if (!m) {
      const nextQ = expectedQNos[idx + 1];
      const nextHintMatch = nextQ
        ? new RegExp(`(?:_{2,}\\s*${nextQ}(?!\\d)|(?<!\\d)${nextQ}\\s*_{2,}|(?<!\\d)${nextQ}\\s*[（(][a-zA-Z])`).exec(slice)
        : null;
      const limitIdx = nextHintMatch ? nextHintMatch.index : slice.length;
      const boundedSlice = slice.slice(0, limitIdx);

      const standaloneRe = new RegExp(
        `(?<![\\d./:-])${qNo}(?![\\d.%:/-]|\\s*(?:a\\.m|p\\.m|am|pm|th|st|nd|rd|years?|days?|months?|hours?|minutes?|seconds?|percent|miles?|km|meters?|cm|kg|dollars?|yuan|century|centuries))`,
        "gi",
      );
      let cand;
      while ((cand = standaloneRe.exec(boundedSlice)) !== null) {
        const before = boundedSlice.slice(Math.max(0, cand.index - 22), cand.index);
        if (/(?:in|since|from|until|by|before|after|circa|around|year|age|aged|at|on|about|over|nearly|almost|only|just|than|Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec|January|February|March|April|June|July|August|September|October|November|December|top|room|page|chapter|grade|class|no\.|#)\s*$/i.test(before)) {
          continue;
        }
        m = cand;
        break;
      }
    }

    if (!m) continue;

    const absStart = cursor + m.index;
    const absEnd = absStart + m[0].length;

    const afterText = passageText.slice(absEnd);
    const hintMatch = afterText.match(/^\s*[（(]\s*([a-zA-Z][a-zA-Z\s/'’,-]{0,28}?)\s*[）)]/);
    let hintWord = null;
    let totalEnd = absEnd;
    if (hintMatch) {
      hintWord = hintMatch[1].replace(/\s+/g, " ").trim();
      totalEnd = absEnd + hintMatch[0].length;
    }

    markers.push({
      qNo,
      start: absStart,
      end: absEnd,
      totalEnd,
      hintWord,
      rawMarker: m[0],
    });
    cursor = totalEnd;
  }

  return markers;
}

function normalizeAnswerVariants(rawAns) {
  let s = rawAns
    .replace(/【.*?】/g, "")
    .replace(/[（(]\s*\d+\s*分\s*[）)]/g, "")
    .replace(/\s*[,，;；。.]\s*$/, "")
    .trim();

  const parts = s
    .split(/\s*(?:##|\/|／|\bor\b|或)\s*/i)
    .map((p) => p.replace(/\s+/g, " ").trim())
    .filter(Boolean);

  const variants = [];
  for (const p of parts) {
    if (/\([a-zA-Z]+\)/.test(p)) {
      const withOpt = p.replace(/[()]/g, "").replace(/\s+/g, " ").trim();
      const withoutOpt = p.replace(/\([^)]*\)/g, "").replace(/\s+/g, " ").trim();
      if (withOpt) variants.push(withOpt);
      if (withoutOpt) variants.push(withoutOpt);
    } else {
      variants.push(p);
    }
  }

  const seen = new Set();
  const clean = [];
  for (const v of variants) {
    if (!/^[a-zA-Z][a-zA-Z\s'’-]{0,40}$/.test(v)) continue;
    const key = v.toLowerCase();
    if (!seen.has(key)) {
      seen.add(key);
      clean.push(v);
    }
  }
  return clean;
}

function extractGrammarAnswers(lines, answerStartIdx, qMin, qMax) {
  const answers = new Map();
  const explanations = new Map();
  const overviews = [];

  if (answerStartIdx < 0) return { answers, explanations, overviews };
  const ansLines = lines.slice(answerStartIdx);

  const grammarAnsLines = [];
  let inGrammarAns = false;
  for (let i = 0; i < ansLines.length; i += 1) {
    const t = ansLines[i].text.trim();
    if (/^(?:二、\s*语法填空|第二节(?:\s*语法填空|\s*[（(]共\s*10\s*[小]?题)|\s*语法填空)/.test(t)) {
      inGrammarAns = true;
      continue;
    }
    if (inGrammarAns && /^(?:第[二三四]部分|[三四]、|第一节\s*(?:阅读|短文改错)|第三部分|第四部分|写作|阅读理解|七选五|应用文|短文改错)/.test(t)) {
      inGrammarAns = false;
      continue;
    }
    if (inGrammarAns) {
      grammarAnsLines.push(t);
    }
  }

  const scanOrder = grammarAnsLines.length > 0 ? [grammarAnsLines, ansLines.map((l) => l.text.trim())] : [ansLines.map((l) => l.text.trim())];

  for (const textList of scanOrder) {
    const joined = textList.join("\n");

    // Pattern 1: `56. 答案：to be held` or `11. 【答案】had forgotten` or `(1) to journey`
    const explicitAnsRe = /(?:^|\n)\s*(?:【\s*)?(?:\(?(\d{1,2})\)?)(?:\s*题\s*】|\s*[.．、）)])\s*(?:【答案】|答案\s*[:：])\s*([^\n]+)/g;
    let em;
    while ((em = explicitAnsRe.exec(joined)) !== null) {
      const qNo = Number(em[1]);
      if (qNo < qMin || qNo > qMax) continue;
      if (!answers.has(qNo)) {
        const ansBody = em[2].split(/\s*(?:【?(?:解析|详解|考点|考查)】?\s*[:：]?|[\u4e00-\u9fff]{2,})/)[0].trim();
        const variants = normalizeAnswerVariants(ansBody);
        if (variants.length > 0) answers.set(qNo, variants);
      }
    }

    // Pattern 2: Compact inline answers `11. had forgotten 12. embarrassment` or `(1) to journey (2) who`
    const itemSplitRe = new RegExp(
      `(?:^|\\s|【答案】|[（(])(\\d{1,2})(?:\\s*[.．、）)])\\s*([A-Za-z][A-Za-z\\s/'’()#-]{0,42}?)(?=\\s+[（(]?\\d{1,2}\\s*[.．、）)]|\\s*$|\\n|\\s*【|\\s*[\\u4e00-\\u9fff])`,
      "g",
    );
    for (const line of textList) {
      if (/^(?:【详解】|【解析】|解析[:：]|导语|【导语】|考查)/.test(line)) continue;
      if (/[\u4e00-\u9fff]{6,}/.test(line) && !/^【答案】/.test(line)) continue;
      let im;
      while ((im = itemSplitRe.exec(line)) !== null) {
        const qNo = Number(im[1]);
        if (qNo < qMin || qNo > qMax) continue;
        if (!answers.has(qNo)) {
          const variants = normalizeAnswerVariants(im[2]);
          if (variants.length > 0) answers.set(qNo, variants);
        }
      }
    }
  }

  const fullAnsTexts = (grammarAnsLines.length > 0 ? grammarAnsLines : ansLines.map((l) => l.text.trim()));
  let currentExpQ = null;
  let currentExpBuf = [];
  let overviewStartQ = null;
  let seenGrammarBlock = grammarAnsLines.length > 0;

  const flushExp = () => {
    if (currentExpQ !== null && currentExpBuf.length > 0) {
      const joined = currentExpBuf
        .join("")
        .replace(/\s+/g, " ")
        .replace(/\s*\d{1,2}\s*[.．、]\s*[A-Za-z][A-Za-z\s/'’()#-]*$/, "")
        .trim();
      if (joined && currentExpQ >= qMin && currentExpQ <= qMax && !explanations.has(currentExpQ)) {
        explanations.set(currentExpQ, joined);
      }
    }
    currentExpQ = null;
    currentExpBuf = [];
  };

  for (let i = 0; i < fullAnsTexts.length; i += 1) {
    const txt = fullAnsTexts[i];
    if (!txt) continue;

    if (/^【(?:导语|文章大意)】/.test(txt)) {
      flushExp();
      if (!seenGrammarBlock) continue;
      let body = txt.replace(/^【(?:导语|文章大意)】\s*/, "");
      while (i + 1 < fullAnsTexts.length && !/^(?:【|\d{1,2}\s*[.．、])/.test(fullAnsTexts[i + 1])) {
        body += fullAnsTexts[i + 1];
        i += 1;
      }
      overviews.push({ minQ: overviewStartQ ?? qMin, text: body.trim() });
      continue;
    }

    const bracketQ = txt.match(/^【\s*(\d{1,2})\s*题详解】\s*(.*)$/);
    if (bracketQ) {
      flushExp();
      const qNo = Number(bracketQ[1]);
      if (qNo >= qMin && qNo <= qMax) {
        seenGrammarBlock = true;
        currentExpQ = qNo;
        if (bracketQ[2]) currentExpBuf.push(bracketQ[2]);
      }
      continue;
    }

    const expM = txt.match(/^(?:【详解】\s*)?(?:\(?(\d{1,2})\)?)(?:\s*[.．、）)])\s*(.*)$/);
    if (expM) {
      const qNo = Number(expM[1]);
      const body = expM[2];
      if (qNo >= qMin && qNo <= qMax && /[\u4e00-\u9fff]/.test(body) && !/^答案[:：]/.test(body)) {
        flushExp();
        seenGrammarBlock = true;
        currentExpQ = qNo;
        currentExpBuf.push(body.replace(/^(?:【解析】|解析[:：])\s*/, ""));
        continue;
      }
    }

    const parseLineM = txt.match(/^(?:【解析】|解析[:：])\s*(.*)$/);
    if (parseLineM) {
      const prevTxt = fullAnsTexts[i - 1] || "";
      const prevQM = prevTxt.match(/^(\d{1,2})\s*[.．、]\s*答案[:：]/);
      if (prevQM) {
        flushExp();
        const qNo = Number(prevQM[1]);
        if (qNo >= qMin && qNo <= qMax) {
          seenGrammarBlock = true;
          currentExpQ = qNo;
          if (parseLineM[1]) currentExpBuf.push(parseLineM[1]);
          continue;
        }
      }
    }

    const ansGroupM = txt.match(/^(?:【答案】\s*)?(\d{1,2})\s*[.．、]\s*[A-Za-z]/);
    if (ansGroupM) {
      const qNo = Number(ansGroupM[1]);
      if (qNo >= qMin && qNo <= qMax) {
        flushExp();
        seenGrammarBlock = true;
        overviewStartQ = qNo;
        continue;
      }
    }

    if (currentExpQ !== null) {
      if (/^(?:【(?:导语|文章大意|答案|点评|点睛)】|第[二三四]部分|第二节|阅读理解|七选五|书面表达|应用文|文章翻译|答案解析|短文改错)/.test(txt)) {
        flushExp();
      } else {
        currentExpBuf.push(txt);
      }
    }
  }
  flushExp();

  return { answers, explanations, overviews };
}

function extractSentenceCnFromExplanation(exp) {
  if (!exp) return "";
  const m = exp.match(/句意(?:为)?[:：]\s*[“"']?([^”"'\n]+?)[”"']?(?:。|；|！|\?|$)/);
  if (m) return m[1].trim() + "。";
  return "";
}

function splitIntoSentences(text) {
  // Split prose cleanly into sentences without breaking `U.S.` or `e.g.` or quotes
  const parts = [];
  let buf = "";
  for (let i = 0; i < text.length; i += 1) {
    const ch = text[i];
    buf += ch;
    if (ch === "." || ch === "!" || ch === "?") {
      const next = text[i + 1] || "";
      const next2 = text[i + 2] || "";
      // Consume closing quote if attached
      if (next === '"' || next === "”" || next === "’" || next === ")") {
        buf += next;
        i += 1;
      }
      const after = text[i + 1] || "";
      if (!after || /\s/.test(after)) {
        // Avoid splitting common abbreviations
        if (!/(?:Mr|Mrs|Ms|Dr|Prof|St|e\.g|i\.e|U\.S|U\.K|No|Fig)\.$/.test(buf.trim())) {
          parts.push(buf.trim());
          buf = "";
        }
      }
    }
  }
  if (buf.trim()) parts.push(buf.trim());
  return parts;
}

function buildFocusedExcerpt(tokenizedText, targetQNo, answers) {
  // Replace blanks in tokenizedText, keeping only a focused window if text > 520 chars
  let source = tokenizedText;
  if (source.length > 520) {
    const sents = splitIntoSentences(source);
    const hitIdx = sents.findIndex((s) => s.includes(`<<BLANK_${targetQNo}>>`));
    if (hitIdx >= 0) {
      let start = hitIdx;
      let end = hitIdx;
      // Expand 1 sentence before and 1 sentence after if total <= 520 chars
      if (start > 0 && sents[start - 1].length + sents[hitIdx].length < 440) {
        start -= 1;
      }
      if (end + 1 < sents.length && sents.slice(start, end + 2).join(" ").length < 520) {
        end += 1;
      }
      source = sents.slice(start, end + 1).join(" ");
    }
  }

  let okAllOthers = true;
  let rendered = source.replace(/<<BLANK_(\d+)>>(\s*\([^)]+\))?/g, (full, qStr, hintPart) => {
    const qNum = Number(qStr);
    if (qNum === targetQNo) {
      return hintPart ? `___${hintPart}` : "___";
    }
    const otherAns = answers.get(qNum);
    if (!otherAns || otherAns.length === 0) {
      okAllOthers = false;
      return "___";
    }
    return otherAns[0];
  });

  if (!okAllOthers) {
    // Fallback to just the single sentence containing targetQNo
    const sents = splitIntoSentences(tokenizedText);
    const single = sents.find((s) => s.includes(`<<BLANK_${targetQNo}>>`));
    if (!single) return null;
    okAllOthers = true;
    rendered = single.replace(/<<BLANK_(\d+)>>(\s*\([^)]+\))?/g, (full, qStr, hintPart) => {
      const qNum = Number(qStr);
      if (qNum === targetQNo) return hintPart ? `___${hintPart}` : "___";
      const otherAns = answers.get(qNum);
      if (!otherAns || otherAns.length === 0) {
        okAllOthers = false;
        return "___";
      }
      return otherAns[0];
    });
    if (!okAllOthers) return null;
  }

  return cleanEnglishProse(rendered);
}

async function processPaper(paper) {
  const buf = await fs.readFile(paper.pdfPath);
  const { lines } = await extractCleanedPages(buf);
  const ansIdx = findAnswerStartIndex(lines);
  const sectionLines = splitGrammarSection(lines, ansIdx);
  if (sectionLines.length === 0) return { status: "no_section", items: [] };

  const rawJoined = sectionLines.map((l) => l.text).join(" ");
  const { range: [qMin, qMax], parenNumbered } = detectBlankRange(rawJoined);
  const { answers, explanations, overviews } = extractGrammarAnswers(lines, ansIdx, qMin, qMax);

  const subPassages = splitIntoSubPassages(sectionLines);
  const extractedItems = [];
  let nextExpectedStart = qMin;

  for (let pIdx = 0; pIdx < subPassages.length; pIdx += 1) {
    const sub = subPassages[pIdx];
    const paragraphs = joinLinesIntoParagraphs(sub.lines);
    if (paragraphs.length === 0) continue;

    const passageText = paragraphs.join("\n\n");
    const remainingQNos = [];
    for (let q = nextExpectedStart; q <= qMax; q += 1) remainingQNos.push(q);

    const markers = findBlankMarkersInPassage(passageText, remainingQNos, parenNumbered);
    if (markers.length === 0) continue;

    nextExpectedStart = markers[markers.length - 1].qNo + 1;

    let tokenized = "";
    let lastPos = 0;
    for (const mk of markers) {
      tokenized += passageText.slice(lastPos, mk.start);
      tokenized += `<<BLANK_${mk.qNo}>>`;
      if (mk.hintWord) {
        tokenized += ` (${mk.hintWord})`;
      }
      lastPos = mk.totalEnd;
    }
    tokenized += passageText.slice(lastPos);
    const tokenizedParas = tokenized.split(/\n\n+/);

    for (const mk of markers) {
      const variants = answers.get(mk.qNo);
      if (!variants || variants.length === 0) continue;

      let targetPara = tokenizedParas.find((p) => p.includes(`<<BLANK_${mk.qNo}>>`)) || tokenized;
      const wordCount = targetPara.split(/\s+/).length;
      if (wordCount < 25 && tokenizedParas.length > 1) {
        targetPara = tokenizedParas.join(" ");
      }

      const contextSentence = buildFocusedExcerpt(targetPara, mk.qNo, answers);
      if (!contextSentence || !contextSentence.includes("___") || contextSentence.length < 20 || contextSentence.length > 900) {
        continue;
      }

      const rawExp = explanations.get(mk.qNo) || "";
      const sentenceCn = extractSentenceCnFromExplanation(rawExp);
      const overviewObj = overviews.find((o) => mk.qNo >= o.minQ && mk.qNo <= o.minQ + 4);

      extractedItems.push({
        paperId: paper.id,
        paperTitle: paper.title,
        tier: paper.tier,
        year: paper.year,
        passageLabel: sub.label || (subPassages.length > 1 ? ["A", "B", "C"][pIdx] : null),
        questionNo: mk.qNo,
        hintWord: mk.hintWord,
        sentence: contextSentence,
        sentenceCn,
        answer: variants[0],
        acceptable: variants,
        explanation: rawExp || null,
        overview: overviewObj?.text || null,
      });
    }
  }

  return {
    status: extractedItems.length > 0 ? "ok" : "parsed_zero",
    expectedRange: [qMin, qMax],
    answersFound: answers.size,
    items: extractedItems,
  };
}

async function main() {
  const manifest = JSON.parse(await fs.readFile(MANIFEST_PATH, "utf8"));
  const usable = manifest.filter((p) => p.textLayerPages >= 4);

  const allItems = [];
  const summary = { totalUsable: usable.length, okPapers: 0, noSection: 0, parsedZero: 0, totalBlanks: 0 };
  const failures = [];

  for (const paper of usable) {
    try {
      const res = await processPaper(paper);
      if (res.status === "ok") {
        summary.okPapers += 1;
        summary.totalBlanks += res.items.length;
        allItems.push(...res.items);
      } else if (res.status === "no_section") {
        summary.noSection += 1;
        failures.push({ id: paper.id, title: paper.title, reason: "no_section" });
      } else {
        summary.parsedZero += 1;
        failures.push({
          id: paper.id,
          title: paper.title,
          reason: `parsed_zero (answersFound=${res.answersFound}, range=${res.expectedRange})`,
        });
      }
    } catch (err) {
      failures.push({ id: paper.id, title: paper.title, reason: err.message });
    }
  }

  const seen = new Set();
  const deduped = [];
  for (const item of allItems) {
    const key = `${item.sentence.toLowerCase()}::${item.answer.toLowerCase()}`;
    if (seen.has(key)) continue;
    seen.add(key);
    deduped.push(item);
  }

  const out = {
    generatedAt: new Date().toISOString(),
    summary: { ...summary, dedupedBlanks: deduped.length },
    failures,
    items: deduped,
  };

  await fs.writeFile(OUTPUT_PATH, JSON.stringify(out, null, 2), "utf8");
  console.log("Summary:", out.summary);
  console.log("Failures:", failures);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
