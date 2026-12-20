import zlib from "node:zlib";

/** Strip characters illegal in XML 1.0 and escape XML entities. */
export function escapeXml(raw: string): string {
  // Remove XML 1.0 forbidden control chars and lone surrogates
  let cleaned = "";
  for (const ch of raw) {
    const code = ch.codePointAt(0)!;
    const valid =
      code === 0x09 ||
      code === 0x0a ||
      code === 0x0d ||
      (code >= 0x20 && code <= 0xd7ff) ||
      (code >= 0xe000 && code <= 0xfffd) ||
      (code >= 0x10000 && code <= 0x10ffff);
    if (valid) cleaned += ch;
  }
  return cleaned
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&apos;");
}

export interface DocxTextRun {
  text: string;
  bold?: boolean;
  italic?: boolean;
  underline?: boolean;
  color?: string; // 6-hex RGB e.g. "1B365D"
  highlight?: "yellow" | "cyan" | "green" | "lightGray";
  sizeHalfPt?: number; // e.g. 22 = 11pt
  fontAscii?: string;
  fontEastAsia?: string;
}

export interface DocxParagraph {
  kind?: "paragraph";
  style?: string;
  runs: DocxTextRun[];
  align?: "left" | "center" | "right" | "both";
  pageBreakBefore?: boolean;
  keepNext?: boolean;
  keepLines?: boolean;
  widowControl?: boolean;
  firstLineIndentDxa?: number;
  hangingIndentDxa?: number;
  leftIndentDxa?: number;
  rightIndentDxa?: number;
  spaceBeforeDxa?: number;
  spaceAfterDxa?: number;
  lineSpacing?: number; // 240 = 1.0x, 324 = 1.35x
  shadingFill?: string; // 6-hex RGB background fill
  topBorderColor?: string;
  leftBorderColor?: string;
  bottomBorderColor?: string;
  rightBorderColor?: string;
  leftBorderSize?: number; // eighth-points, default 24 (3pt)
  borderSpacePt?: number; // default 8
}

export interface DocxTableCell {
  runs?: DocxTextRun[];
  paragraphs?: DocxParagraph[];
  align?: "left" | "center" | "right";
  vAlign?: "top" | "center" | "bottom";
  shadingFill?: string;
  widthDxa?: number;
  colSpan?: number;
  marginsDxa?: { top?: number; bottom?: number; left?: number; right?: number };
  borders?: { top?: string; left?: string; bottom?: string; right?: string };
}

export type DocxTableBorderStyle =
  | "default"
  | "none"
  | "minimal"
  | {
      outerColor?: string;
      innerColor?: string;
      outerSz?: number;
      innerSz?: number;
    };

export interface DocxTable {
  kind: "table";
  columnWidthsDxa: number[];
  borders?: DocxTableBorderStyle;
  cellMarginsDxa?: { top?: number; left?: number; bottom?: number; right?: number };
  rows: Array<{
    isHeader?: boolean;
    allowSplit?: boolean;
    cells: DocxTableCell[];
  }>;
}

export type DocxBlock = DocxParagraph | DocxTable;

export interface DocxDocumentInput {
  title: string;
  subject?: string;
  creator?: string;
  headerText?: string;
  differentFirstPage?: boolean;
  pageMarginsDxa?: { top?: number; right?: number; bottom?: number; left?: number };
  blocks: DocxBlock[];
}

function renderRun(run: DocxTextRun): string {
  if (!run.text) return "";
  const rPr: string[] = [];
  if (run.fontAscii || run.fontEastAsia) {
    const ascii = escapeXml(run.fontAscii ?? "Times New Roman");
    const eastAsia = escapeXml(run.fontEastAsia ?? "SimSun");
    rPr.push(`<w:rFonts w:ascii="${ascii}" w:hAnsi="${ascii}" w:eastAsia="${eastAsia}" w:cs="${ascii}"/>`);
  }
  if (run.bold) rPr.push("<w:b/><w:bCs/>");
  if (run.italic) rPr.push("<w:i/><w:iCs/>");
  if (run.underline) rPr.push('<w:u w:val="single"/>');
  if (run.color) rPr.push(`<w:color w:val="${escapeXml(run.color)}"/>`);
  if (run.highlight) rPr.push(`<w:highlight w:val="${run.highlight}"/>`);
  if (run.sizeHalfPt) {
    rPr.push(`<w:sz w:val="${run.sizeHalfPt}"/><w:szCs w:val="${run.sizeHalfPt}"/>`);
  }
  const rPrXml = rPr.length > 0 ? `<w:rPr>${rPr.join("")}</w:rPr>` : "";

  const parts = run.text.split("\n");
  const inner = parts
    .map((segment, idx) => {
      const tabParts = segment.split("\t");
      const segXml = tabParts
        .map((sub, tabIdx) => {
          const preserve = /^\s|\s$|\s{2,}/.test(sub) ? ' xml:space="preserve"' : "";
          const tXml = sub.length > 0 ? `<w:t${preserve}>${escapeXml(sub)}</w:t>` : "";
          return tabIdx === 0 ? tXml : `<w:tab/>${tXml}`;
        })
        .join("");
      return idx === 0 ? segXml : `<w:br/>${segXml}`;
    })
    .join("");

  return `<w:r>${rPrXml}${inner}</w:r>`;
}

function renderParagraph(p: DocxParagraph): string {
  const pPr: string[] = [];
  if (p.style) pPr.push(`<w:pStyle w:val="${escapeXml(p.style)}"/>`);
  if (p.keepNext) pPr.push("<w:keepNext/>");
  if (p.keepLines) pPr.push("<w:keepLines/>");
  if (p.pageBreakBefore) pPr.push("<w:pageBreakBefore/>");
  if (p.widowControl !== undefined) {
    pPr.push(p.widowControl ? "<w:widowControl/>" : '<w:widowControl w:val="0"/>');
  }

  if (p.topBorderColor || p.leftBorderColor || p.bottomBorderColor || p.rightBorderColor) {
    const borders: string[] = [];
    const space = p.borderSpacePt ?? 8;
    if (p.topBorderColor) {
      borders.push(
        `<w:top w:val="single" w:sz="6" w:space="${space}" w:color="${escapeXml(p.topBorderColor)}"/>`,
      );
    }
    if (p.leftBorderColor) {
      const leftSz = p.leftBorderSize ?? 24;
      borders.push(
        `<w:left w:val="single" w:sz="${leftSz}" w:space="${space}" w:color="${escapeXml(p.leftBorderColor)}"/>`,
      );
    }
    if (p.bottomBorderColor) {
      borders.push(
        `<w:bottom w:val="single" w:sz="12" w:space="${Math.min(space, 6)}" w:color="${escapeXml(p.bottomBorderColor)}"/>`,
      );
    }
    if (p.rightBorderColor) {
      borders.push(
        `<w:right w:val="single" w:sz="6" w:space="${space}" w:color="${escapeXml(p.rightBorderColor)}"/>`,
      );
    }
    pPr.push(`<w:pBdr>${borders.join("")}</w:pBdr>`);
  }

  if (p.shadingFill) {
    pPr.push(`<w:shd w:val="clear" w:color="auto" w:fill="${escapeXml(p.shadingFill)}"/>`);
  }

  if (p.spaceBeforeDxa !== undefined || p.spaceAfterDxa !== undefined || p.lineSpacing !== undefined) {
    const attrs: string[] = [];
    if (p.spaceBeforeDxa !== undefined) attrs.push(`w:before="${p.spaceBeforeDxa}"`);
    if (p.spaceAfterDxa !== undefined) attrs.push(`w:after="${p.spaceAfterDxa}"`);
    if (p.lineSpacing !== undefined) attrs.push(`w:line="${p.lineSpacing}" w:lineRule="auto"`);
    pPr.push(`<w:spacing ${attrs.join(" ")}/>`);
  }

  if (
    p.firstLineIndentDxa !== undefined ||
    p.hangingIndentDxa !== undefined ||
    p.leftIndentDxa !== undefined ||
    p.rightIndentDxa !== undefined
  ) {
    const attrs: string[] = [];
    if (p.leftIndentDxa !== undefined) attrs.push(`w:left="${p.leftIndentDxa}"`);
    if (p.rightIndentDxa !== undefined) attrs.push(`w:right="${p.rightIndentDxa}"`);
    if (p.hangingIndentDxa !== undefined) {
      attrs.push(`w:hanging="${p.hangingIndentDxa}"`);
    } else if (p.firstLineIndentDxa !== undefined) {
      attrs.push(`w:firstLine="${p.firstLineIndentDxa}"`);
    }
    pPr.push(`<w:ind ${attrs.join(" ")}/>`);
  }

  if (p.align) {
    pPr.push(`<w:jc w:val="${p.align}"/>`);
  }

  const pPrXml = pPr.length > 0 ? `<w:pPr>${pPr.join("")}</w:pPr>` : "";
  const runsXml = p.runs.map(renderRun).join("");
  return `<w:p>${pPrXml}${runsXml}</w:p>`;
}

function buildTableBordersXml(borders: DocxTableBorderStyle | undefined): string {
  if (borders === "none") {
    return `<w:tblBorders>
        <w:top w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:left w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:bottom w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:right w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:insideH w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:insideV w:val="none" w:sz="0" w:space="0" w:color="auto"/>
      </w:tblBorders>`;
  }
  if (borders === "minimal") {
    return `<w:tblBorders>
        <w:top w:val="single" w:sz="8" w:space="0" w:color="2B6CB0"/>
        <w:left w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:bottom w:val="single" w:sz="8" w:space="0" w:color="2B6CB0"/>
        <w:right w:val="none" w:sz="0" w:space="0" w:color="auto"/>
        <w:insideH w:val="single" w:sz="4" w:space="0" w:color="E2E8F0"/>
        <w:insideV w:val="none" w:sz="0" w:space="0" w:color="auto"/>
      </w:tblBorders>`;
  }
  const outerColor = typeof borders === "object" ? (borders.outerColor ?? "CBD5E0") : "CBD5E0";
  const innerColor = typeof borders === "object" ? (borders.innerColor ?? "E2E8F0") : "E2E8F0";
  const outerSz = typeof borders === "object" ? (borders.outerSz ?? 8) : 8;
  const innerSz = typeof borders === "object" ? (borders.innerSz ?? 4) : 4;
  return `<w:tblBorders>
        <w:top w:val="single" w:sz="${outerSz}" w:space="0" w:color="${escapeXml(outerColor)}"/>
        <w:left w:val="single" w:sz="${Math.max(4, outerSz - 2)}" w:space="0" w:color="${escapeXml(outerColor)}"/>
        <w:bottom w:val="single" w:sz="${outerSz}" w:space="0" w:color="${escapeXml(outerColor)}"/>
        <w:right w:val="single" w:sz="${Math.max(4, outerSz - 2)}" w:space="0" w:color="${escapeXml(outerColor)}"/>
        <w:insideH w:val="single" w:sz="${innerSz}" w:space="0" w:color="${escapeXml(innerColor)}"/>
        <w:insideV w:val="single" w:sz="${innerSz}" w:space="0" w:color="${escapeXml(innerColor)}"/>
      </w:tblBorders>`;
}

function renderTable(table: DocxTable): string {
  const totalWidth = table.columnWidthsDxa.reduce((sum, w) => sum + w, 0);
  const gridCols = table.columnWidthsDxa.map((w) => `<w:gridCol w:w="${w}"/>`).join("");
  const cellMarTop = table.cellMarginsDxa?.top ?? 60;
  const cellMarLeft = table.cellMarginsDxa?.left ?? 100;
  const cellMarBottom = table.cellMarginsDxa?.bottom ?? 60;
  const cellMarRight = table.cellMarginsDxa?.right ?? 100;

  const rowsXml = table.rows
    .map((row) => {
      const trParts: string[] = [];
      if (row.isHeader) trParts.push("<w:tblHeader/>");
      if (!row.allowSplit) trParts.push("<w:cantSplit/>");
      const trPr = trParts.length > 0 ? `<w:trPr>${trParts.join("")}</w:trPr>` : "";

      let colIdx = 0;
      const cellsXml = row.cells
        .map((cell) => {
          const span = Math.max(1, cell.colSpan ?? 1);
          let computedWidth = 0;
          for (let i = 0; i < span; i += 1) {
            computedWidth += table.columnWidthsDxa[colIdx + i] ?? 1500;
          }
          colIdx += span;
          const w = cell.widthDxa ?? computedWidth;

          const tcPr: string[] = [`<w:tcW w:w="${w}" w:type="dxa"/>`];
          if (span > 1) {
            tcPr.push(`<w:gridSpan w:val="${span}"/>`);
          }
          if (cell.borders) {
            const cb: string[] = [];
            if (cell.borders.top) cb.push(`<w:top w:val="single" w:sz="6" w:space="0" w:color="${escapeXml(cell.borders.top)}"/>`);
            if (cell.borders.left) cb.push(`<w:left w:val="single" w:sz="18" w:space="0" w:color="${escapeXml(cell.borders.left)}"/>`);
            if (cell.borders.bottom) cb.push(`<w:bottom w:val="single" w:sz="6" w:space="0" w:color="${escapeXml(cell.borders.bottom)}"/>`);
            if (cell.borders.right) cb.push(`<w:right w:val="single" w:sz="6" w:space="0" w:color="${escapeXml(cell.borders.right)}"/>`);
            if (cb.length > 0) tcPr.push(`<w:tcBorders>${cb.join("")}</w:tcBorders>`);
          }
          if (cell.shadingFill) {
            tcPr.push(`<w:shd w:val="clear" w:color="auto" w:fill="${escapeXml(cell.shadingFill)}"/>`);
          }
          if (cell.marginsDxa) {
            const tm: string[] = [];
            if (cell.marginsDxa.top !== undefined) tm.push(`<w:top w:w="${cell.marginsDxa.top}" w:type="dxa"/>`);
            if (cell.marginsDxa.left !== undefined) tm.push(`<w:left w:w="${cell.marginsDxa.left}" w:type="dxa"/>`);
            if (cell.marginsDxa.bottom !== undefined) tm.push(`<w:bottom w:w="${cell.marginsDxa.bottom}" w:type="dxa"/>`);
            if (cell.marginsDxa.right !== undefined) tm.push(`<w:right w:w="${cell.marginsDxa.right}" w:type="dxa"/>`);
            if (tm.length > 0) tcPr.push(`<w:tcMar>${tm.join("")}</w:tcMar>`);
          }
          tcPr.push(`<w:vAlign w:val="${cell.vAlign ?? "center"}"/>`);

          const cellParagraphs =
            cell.paragraphs && cell.paragraphs.length > 0
              ? cell.paragraphs.map((p) => renderParagraph(p)).join("")
              : renderParagraph({
                  runs: cell.runs ?? [],
                  align: cell.align ?? "left",
                  spaceBeforeDxa: 40,
                  spaceAfterDxa: 40,
                  lineSpacing: 260,
                });

          return `<w:tc><w:tcPr>${tcPr.join("")}</w:tcPr>${cellParagraphs}</w:tc>`;
        })
        .join("");
      return `<w:tr>${trPr}${cellsXml}</w:tr>`;
    })
    .join("");

  return `<w:tbl>
    <w:tblPr>
      <w:tblW w:w="${totalWidth}" w:type="dxa"/>
      <w:jc w:val="center"/>
      ${buildTableBordersXml(table.borders)}
      <w:tblLayout w:type="fixed"/>
      <w:tblCellMar>
        <w:top w:w="${cellMarTop}" w:type="dxa"/>
        <w:left w:w="${cellMarLeft}" w:type="dxa"/>
        <w:bottom w:w="${cellMarBottom}" w:type="dxa"/>
        <w:right w:w="${cellMarRight}" w:type="dxa"/>
      </w:tblCellMar>
    </w:tblPr>
    <w:tblGrid>${gridCols}</w:tblGrid>
    ${rowsXml}
  </w:tbl>`;
}

function buildStylesXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:docDefaults>
    <w:rPrDefault>
      <w:rPr>
        <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun" w:cs="Times New Roman"/>
        <w:sz w:val="22"/>
        <w:szCs w:val="22"/>
        <w:lang w:val="en-US" w:eastAsia="zh-CN" w:bidi="ar-SA"/>
      </w:rPr>
    </w:rPrDefault>
    <w:pPrDefault>
      <w:pPr>
        <w:spacing w:after="80" w:line="300" w:lineRule="auto"/>
      </w:pPr>
    </w:pPrDefault>
  </w:docDefaults>
  <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
    <w:name w:val="Normal"/>
    <w:qFormat/>
  </w:style>
  <w:style w:type="paragraph" w:styleId="DocTitle">
    <w:name w:val="Document Title"/>
    <w:basedOn w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:spacing w:before="120" w:after="120" w:line="300" w:lineRule="auto"/>
      <w:jc w:val="center"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimHei"/>
      <w:b/>
      <w:color w:val="1A365D"/>
      <w:sz w:val="40"/>
      <w:szCs w:val="40"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading1">
    <w:name w:val="heading 1"/>
    <w:basedOn w:val="Normal"/>
    <w:next w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:keepNext/>
      <w:keepLines/>
      <w:pBdr>
        <w:bottom w:val="single" w:sz="12" w:space="6" w:color="2B6CB0"/>
      </w:pBdr>
      <w:spacing w:before="280" w:after="160" w:line="300" w:lineRule="auto"/>
      <w:outlineLvl w:val="0"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimHei"/>
      <w:b/>
      <w:color w:val="1A365D"/>
      <w:sz w:val="30"/>
      <w:szCs w:val="30"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading2">
    <w:name w:val="heading 2"/>
    <w:basedOn w:val="Normal"/>
    <w:next w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:keepNext/>
      <w:keepLines/>
      <w:pBdr>
        <w:left w:val="single" w:sz="24" w:space="8" w:color="2B6CB0"/>
      </w:pBdr>
      <w:shd w:val="clear" w:color="auto" w:fill="EBF4FF"/>
      <w:spacing w:before="260" w:after="100" w:line="280" w:lineRule="auto"/>
      <w:outlineLvl w:val="1"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimHei"/>
      <w:b/>
      <w:color w:val="1A365D"/>
      <w:sz w:val="23"/>
      <w:szCs w:val="23"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="PassageBody">
    <w:name w:val="Passage Body"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:spacing w:before="0" w:after="70" w:line="324" w:lineRule="auto"/>
      <w:ind w:firstLine="440"/>
      <w:jc w:val="both"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
      <w:sz w:val="22"/>
      <w:szCs w:val="22"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="QuestionStem">
    <w:name w:val="Question Stem"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:keepNext/>
      <w:spacing w:before="140" w:after="60" w:line="300" w:lineRule="auto"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimHei"/>
      <w:b/>
      <w:sz w:val="22"/>
      <w:szCs w:val="22"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="OptionLine">
    <w:name w:val="Option Line"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:spacing w:before="0" w:after="40" w:line="288" w:lineRule="auto"/>
      <w:ind w:left="560" w:hanging="320"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
      <w:sz w:val="21"/>
      <w:szCs w:val="21"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="Heading3">
    <w:name w:val="heading 3"/>
    <w:basedOn w:val="Normal"/>
    <w:next w:val="Normal"/>
    <w:qFormat/>
    <w:pPr>
      <w:keepNext/>
      <w:keepLines/>
      <w:spacing w:before="180" w:after="80" w:line="280" w:lineRule="auto"/>
      <w:outlineLvl w:val="2"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimHei"/>
      <w:b/>
      <w:color w:val="2B6CB0"/>
      <w:sz w:val="24"/>
      <w:szCs w:val="24"/>
    </w:rPr>
  </w:style>
  <w:style w:type="paragraph" w:styleId="ExplanationBody">
    <w:name w:val="Explanation Body"/>
    <w:basedOn w:val="Normal"/>
    <w:pPr>
      <w:spacing w:before="20" w:after="60" w:line="290" w:lineRule="auto"/>
      <w:ind w:left="200"/>
    </w:pPr>
    <w:rPr>
      <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
      <w:color w:val="2D3748"/>
      <w:sz w:val="20"/>
      <w:szCs w:val="20"/>
    </w:rPr>
  </w:style>
</w:styles>`;
}

function buildSettingsXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:settings xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:zoom w:percent="100"/>
  <w:characterSpacingControl w:val="compressPunctuation"/>
  <w:compat>
    <w:compatSetting w:name="compatibilityMode" w:uri="http://schemas.microsoft.com/office/word" w:val="15"/>
  </w:compat>
</w:settings>`;
}

function buildHeaderXml(headerText: string): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:hdr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:p>
    <w:pPr>
      <w:pBdr>
        <w:bottom w:val="single" w:sz="4" w:space="4" w:color="CBD5E0"/>
      </w:pBdr>
      <w:jc w:val="center"/>
    </w:pPr>
    <w:r>
      <w:rPr>
        <w:rFonts w:ascii="Times New Roman" w:hAnsi="Times New Roman" w:eastAsia="SimSun"/>
        <w:color w:val="718096"/>
        <w:sz w:val="18"/>
        <w:szCs w:val="18"/>
      </w:rPr>
      <w:t>${escapeXml(headerText)}</w:t>
    </w:r>
  </w:p>
</w:hdr>`;
}

function buildFooterXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:ftr xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:p>
    <w:pPr>
      <w:jc w:val="center"/>
    </w:pPr>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:t xml:space="preserve">第 </w:t>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:fldChar w:fldCharType="begin"/>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:instrText xml:space="preserve"> PAGE </w:instrText>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:fldChar w:fldCharType="separate"/>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:t>1</w:t>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:fldChar w:fldCharType="end"/>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:t xml:space="preserve"> 页 / 共 </w:t>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:fldChar w:fldCharType="begin"/>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:instrText xml:space="preserve"> NUMPAGES </w:instrText>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:fldChar w:fldCharType="separate"/>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:t>1</w:t>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:fldChar w:fldCharType="end"/>
    </w:r>
    <w:r>
      <w:rPr><w:color w:val="718096"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
      <w:t xml:space="preserve"> 页</w:t>
    </w:r>
  </w:p>
</w:ftr>`;
}

function buildDocumentXml(
  blocks: DocxBlock[],
  options?: {
    differentFirstPage?: boolean;
    pageMarginsDxa?: { top?: number; right?: number; bottom?: number; left?: number };
  },
): string {
  const bodyContent = blocks
    .map((block) => (block.kind === "table" ? renderTable(block) : renderParagraph(block)))
    .join("\n");

  const top = options?.pageMarginsDxa?.top ?? 1260;
  const right = options?.pageMarginsDxa?.right ?? 1260;
  const bottom = options?.pageMarginsDxa?.bottom ?? 1260;
  const left = options?.pageMarginsDxa?.left ?? 1260;
  const titlePg = options?.differentFirstPage ? "\n      <w:titlePg/>" : "";

  // A4 page: 11906 x 16838 dxa, default margins: 1260 dxa (~2.22cm), printable width = 9386 dxa
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <w:body>
    ${bodyContent}
    <w:sectPr>
      <w:headerReference w:type="default" r:id="rId3"/>
      <w:footerReference w:type="default" r:id="rId4"/>
      <w:pgSz w:w="11906" w:h="16838"/>
      <w:pgMar w:top="${top}" w:right="${right}" w:bottom="${bottom}" w:left="${left}" w:header="720" w:footer="720" w:gutter="0"/>${titlePg}
    </w:sectPr>
  </w:body>
</w:document>`;
}

function buildContentTypesXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
  <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
  <Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>
  <Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>
  <Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>
  <Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
  <Override PartName="/docProps/app.xml" ContentType="application/vnd.openxmlformats-officedocument.extended-properties+xml"/>
</Types>`;
}

function buildRootRelsXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties" Target="docProps/app.xml"/>
</Relationships>`;
}

function buildDocumentRelsXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/settings" Target="settings.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>
  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>
</Relationships>`;
}

function buildCorePropsXml(title: string, subject: string, creator: string): string {
  const now = new Date().toISOString();
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
                   xmlns:dc="http://purl.org/dc/elements/1.1/"
                   xmlns:dcterms="http://purl.org/dc/terms/"
                   xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <dc:title>${escapeXml(title)}</dc:title>
  <dc:subject>${escapeXml(subject)}</dc:subject>
  <dc:creator>${escapeXml(creator)}</dc:creator>
  <dcterms:created xsi:type="dcterms:W3CDTF">${now}</dcterms:created>
  <dcterms:modified xsi:type="dcterms:W3CDTF">${now}</dcterms:modified>
</cp:coreProperties>`;
}

function buildAppPropsXml(): string {
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Properties xmlns="http://schemas.openxmlformats.org/officeDocument/2006/extended-properties">
  <Application>Jingshibang English Practice Exporter</Application>
</Properties>`;
}

interface ZipEntry {
  name: string;
  data: Buffer;
}

/** Build a standard PKZIP buffer using DEFLATE compression. */
export function buildZipBuffer(entries: ZipEntry[]): Buffer {
  const localChunks: Buffer[] = [];
  const centralChunks: Buffer[] = [];
  let offset = 0;

  for (const entry of entries) {
    const nameBuf = Buffer.from(entry.name, "utf8");
    const uncompressed = entry.data;
    const compressed = zlib.deflateRawSync(uncompressed, { level: 6 });
    const crc = zlib.crc32(uncompressed) >>> 0;

    // Local file header (30 bytes + filename)
    const localHeader = Buffer.alloc(30);
    localHeader.writeUInt32LE(0x04034b50, 0); // signature
    localHeader.writeUInt16LE(20, 4); // version needed (2.0)
    localHeader.writeUInt16LE(0x0800, 6); // flags: UTF-8
    localHeader.writeUInt16LE(8, 8); // compression: deflate
    localHeader.writeUInt16LE(0, 10); // mod time
    localHeader.writeUInt16LE(0x21, 12); // mod date
    localHeader.writeUInt32LE(crc, 14);
    localHeader.writeUInt32LE(compressed.length, 18);
    localHeader.writeUInt32LE(uncompressed.length, 22);
    localHeader.writeUInt16LE(nameBuf.length, 26);
    localHeader.writeUInt16LE(0, 28); // extra length

    localChunks.push(localHeader, nameBuf, compressed);

    // Central directory header (46 bytes + filename)
    const centralHeader = Buffer.alloc(46);
    centralHeader.writeUInt32LE(0x02014b50, 0); // signature
    centralHeader.writeUInt16LE(20, 4); // version made by
    centralHeader.writeUInt16LE(20, 6); // version needed
    centralHeader.writeUInt16LE(0x0800, 8); // flags: UTF-8
    centralHeader.writeUInt16LE(8, 10); // compression: deflate
    centralHeader.writeUInt16LE(0, 12); // mod time
    centralHeader.writeUInt16LE(0x21, 14); // mod date
    centralHeader.writeUInt32LE(crc, 16);
    centralHeader.writeUInt32LE(compressed.length, 20);
    centralHeader.writeUInt32LE(uncompressed.length, 24);
    centralHeader.writeUInt16LE(nameBuf.length, 28);
    centralHeader.writeUInt16LE(0, 30); // extra len
    centralHeader.writeUInt16LE(0, 32); // comment len
    centralHeader.writeUInt16LE(0, 34); // disk start
    centralHeader.writeUInt16LE(0, 36); // internal attrs
    centralHeader.writeUInt32LE(0, 38); // external attrs
    centralHeader.writeUInt32LE(offset, 42); // relative offset

    centralChunks.push(centralHeader, nameBuf);
    offset += localHeader.length + nameBuf.length + compressed.length;
  }

  const centralDirBuffer = Buffer.concat(centralChunks);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0); // EOCD signature
  eocd.writeUInt16LE(0, 4); // disk number
  eocd.writeUInt16LE(0, 6); // central dir start disk
  eocd.writeUInt16LE(entries.length, 8);
  eocd.writeUInt16LE(entries.length, 10);
  eocd.writeUInt32LE(centralDirBuffer.length, 12);
  eocd.writeUInt32LE(offset, 16);
  eocd.writeUInt16LE(0, 20); // comment length

  return Buffer.concat([...localChunks, centralDirBuffer, eocd]);
}

export function generateDocxBuffer(input: DocxDocumentInput): Buffer {
  const headerText = input.headerText ?? input.title;
  const subject = input.subject ?? "英语阅读理解 · 标题与主旨选择专项练习";
  const creator = input.creator ?? "Jingshibang Crawler";

  const documentXml = buildDocumentXml(input.blocks, {
    ...(input.differentFirstPage !== undefined ? { differentFirstPage: input.differentFirstPage } : {}),
    ...(input.pageMarginsDxa !== undefined ? { pageMarginsDxa: input.pageMarginsDxa } : {}),
  });

  const entries: ZipEntry[] = [
    { name: "[Content_Types].xml", data: Buffer.from(buildContentTypesXml(), "utf8") },
    { name: "_rels/.rels", data: Buffer.from(buildRootRelsXml(), "utf8") },
    { name: "word/_rels/document.xml.rels", data: Buffer.from(buildDocumentRelsXml(), "utf8") },
    { name: "word/document.xml", data: Buffer.from(documentXml, "utf8") },
    { name: "word/styles.xml", data: Buffer.from(buildStylesXml(), "utf8") },
    { name: "word/settings.xml", data: Buffer.from(buildSettingsXml(), "utf8") },
    { name: "word/header1.xml", data: Buffer.from(buildHeaderXml(headerText), "utf8") },
    { name: "word/footer1.xml", data: Buffer.from(buildFooterXml(), "utf8") },
    { name: "docProps/core.xml", data: Buffer.from(buildCorePropsXml(input.title, subject, creator), "utf8") },
    { name: "docProps/app.xml", data: Buffer.from(buildAppPropsXml(), "utf8") },
  ];

  return buildZipBuffer(entries);
}
