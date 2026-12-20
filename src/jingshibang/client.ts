import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import { StopCrawlError } from "../crawler/scheduler.js";
import { productDetailResponseSchema, productsResponseSchema, type PaperListItem, type StoreInfo } from "../parsing/schemas.js";
import type { CapturedPdf } from "../pdf/pdf-bytes.js";
import { PdfDocument } from "../pdf/pdf-document.js";
import type { PdfPageText } from "../pdf/text-layout.js";
import { atomicWrite, ensureDir, pathExists } from "../utils/files.js";
import { sha256 } from "../utils/hash.js";
import { logger } from "../utils/logger.js";
import type { JingshibangHttp } from "./http.js";
import { routes } from "./routes.js";
import type { RequestSafetyGuard } from "./security.js";

export interface SearchOptions {
  keyword?: string;
  year?: number;
  region?: string;
  grade?: string;
  /** Subject from the "学段学科" menu, e.g. 数学. */
  subject?: string;
  page?: number;
}

export interface CapturedPage {
  pageNo: number;
  localPath: string;
  sha256: string;
  width: number;
  height: number;
  cached: boolean;
  /** Embedded PDF text layer in this image's pixel coordinates; absent for canvas screenshots. */
  text?: PdfPageText;
}

export interface SavedPdf {
  localPath: string;
  sha256: string;
  byteSize: number;
  pageCount: number;
  textLayerPages: number;
  sourceUrl: string;
}

export interface OpenedPaper {
  detail: StoreInfo;
  pages: CapturedPage[];
  source: "pdf" | "canvas";
  pdf: SavedPdf | null;
}

/** Optional screenshot source for papers whose preview is not a raw PDF (Playwright, lazily loaded). */
export interface CanvasPreviewSource {
  capture(paperId: string, title: string): Promise<CapturedPage[]>;
  close(): Promise<void>;
}

export const PAGE_SIZE = 20;

/**
 * Build the /api/products URL with the same query shapes the site's own list and search pages send
 * (see docs/site-analysis.md §2–§5), so no DOM clicking is needed to apply filters.
 */
export function buildProductsUrl(options: SearchOptions): string {
  const page = String(Math.max(1, Math.trunc(options.page ?? 1)));
  const filtered = Boolean(options.subject || options.grade || options.year || options.region);
  const entries: Array<[string, string]> = options.keyword && !filtered
    ? [["page", page], ["limit", String(PAGE_SIZE)], ["keyword", options.keyword], ["tab_type", ""], ["selectOrder", ""]]
    : [
      ["page", page], ["limit", String(PAGE_SIZE)], ["keyword", options.keyword ?? ""],
      ["store_subject", options.subject ?? ""], ["store_grade", options.grade ?? ""], ["store_type", ""],
      ["store_year", options.year ? String(options.year) : ""], ["sort", ""], ["selectOrder", ""],
      ["district", options.region ?? ""], ["include_assembly", "1"],
    ];
  return `${routes.productsApi}?${new URLSearchParams(entries).toString()}`;
}

/** The preview the paperDetail page loads: the answer PDF (questions + answers) when present, else the paper PDF. */
export function buildPreviewUrl(paperId: string, detail: Pick<StoreInfo, "pdf_answer" | "pdf_paper">): string | null {
  const type = detail.pdf_answer ? "answer" : "paper";
  const filepath = detail.pdf_answer || detail.pdf_paper;
  if (!filepath) return null;
  const params = new URLSearchParams({ product_id: paperId, type, filepath });
  return `${routes.filePreviewApi}?${params.toString()}`;
}

/**
 * Browser-free Jingshibang client: plain HTTPS calls to the list, detail and preview endpoints.
 * Two requests per paper (detail + preview) instead of a full SPA page load.
 */
export class JingshibangClient {
  private canvasSource: CanvasPreviewSource | null = null;

  constructor(
    private readonly http: JingshibangHttp,
    private readonly guard: RequestSafetyGuard,
    private readonly canvasFactory?: () => Promise<CanvasPreviewSource>,
  ) {}

  async discover(options: SearchOptions): Promise<PaperListItem[]> {
    const parsed = productsResponseSchema.parse(await this.http.getJson(buildProductsUrl(options)));
    if (parsed.status !== 200) throw new Error(`/api/products returned status ${parsed.status}: ${parsed.msg}`);
    for (const item of parsed.data) this.guard.registerPaperId(item.id);
    logger.info("DISCOVER", { page: options.page ?? 1, papers: parsed.data.length });
    return parsed.data;
  }

  async getDetail(paperId: string, explicitlyRequested = false): Promise<StoreInfo> {
    this.guard.assertKnownPaperId(paperId, explicitlyRequested);
    const parsed = productDetailResponseSchema.parse(await this.http.getJson(routes.productDetailApi(paperId)));
    if (parsed.status !== 200) throw new Error(`/api/product/detail/${paperId} returned status ${parsed.status}: ${parsed.msg}`);
    const detail = parsed.data.storeInfo;
    if ((parsed.data as { uid?: unknown }).uid === 0 && !detail.pdf_paper && !detail.pdf_answer) {
      throw new StopCrawlError("Authentication expired or missing (uid=0); run npm run auth", 401);
    }
    return detail;
  }

  async openPaper(paperId: string, title: string, explicitlyRequested = false): Promise<OpenedPaper> {
    const detail = await this.getDetail(paperId, explicitlyRequested);
    if (config.PREVIEW_SOURCE !== "canvas") {
      try {
        const pdf = await this.downloadPreviewPdf(paperId, detail);
        const { saved, pages } = await this.processPdf(paperId, pdf, true);
        logger.info("PREVIEW", { paper: paperId, source: "pdf", pages: pages.length, textLayerPages: saved.textLayerPages });
        return { detail, pages, source: "pdf", pdf: saved };
      } catch (error) {
        if (error instanceof StopCrawlError || config.PREVIEW_SOURCE === "pdf") throw error;
        logger.warn("PDF", { paper: paperId, usable: false, message: error instanceof Error ? error.message : String(error), fallback: "canvas" });
      }
    }
    const pages = await this.captureCanvas(paperId, detail.store_name || title);
    logger.info("PREVIEW", { paper: paperId, source: "canvas", pages: pages.length });
    return { detail, pages, source: "canvas", pdf: null };
  }

  /** Save the original preview PDF without rendering pages or calling any AI. */
  async fetchPdf(paperId: string, _title: string, explicitlyRequested = false): Promise<{ detail: StoreInfo; pdf: SavedPdf }> {
    const detail = await this.getDetail(paperId, explicitlyRequested);
    const { saved } = await this.processPdf(paperId, await this.downloadPreviewPdf(paperId, detail), false);
    return { detail, pdf: saved };
  }

  async close(): Promise<void> {
    const source = this.canvasSource; this.canvasSource = null;
    if (source) await source.close();
  }

  private async downloadPreviewPdf(paperId: string, detail: StoreInfo): Promise<CapturedPdf> {
    const url = buildPreviewUrl(paperId, detail);
    if (!url) throw new Error(`Paper ${paperId} has no preview PDF (pdf_answer and pdf_paper are empty)`);
    const { buffer, sourceUrl } = await this.http.getPreviewPdf(url);
    logger.info("PDF", { paper: paperId, fetched: true, bytes: buffer.length });
    return { buffer, sha256: sha256(buffer), sourceUrl };
  }

  private async captureCanvas(paperId: string, title: string): Promise<CapturedPage[]> {
    if (!this.canvasFactory) {
      throw new Error(`Paper ${paperId}: canvas fallback is unavailable (no browser configured); use PREVIEW_SOURCE=pdf or install Playwright`);
    }
    this.canvasSource ??= await this.canvasFactory();
    return this.canvasSource.capture(paperId, title);
  }

  private async processPdf(paperId: string, pdf: CapturedPdf, render: boolean): Promise<{ saved: SavedPdf; pages: CapturedPage[] }> {
    const document = await PdfDocument.open(pdf.buffer);
    try {
      const localPath = path.join(config.pdfDir, `${paperId}.pdf`);
      const unchanged = await pathExists(localPath) && sha256(await fs.readFile(localPath)) === pdf.sha256;
      if (!unchanged) await atomicWrite(localPath, pdf.buffer);
      const scale = config.PDF_RENDER_SCALE;
      const directory = path.join(config.rawPagesDir, paperId); if (render) await ensureDir(directory);
      const pages: CapturedPage[] = [];
      let textLayerPages = 0;
      for (let pageNo = 1; pageNo <= document.pageCount; pageNo += 1) {
        const text = await document.extractText(pageNo, scale);
        if (text.reliable) textLayerPages += 1;
        if (!render) continue;
        const { png, width, height } = await document.renderPage(pageNo, scale);
        const localPagePath = path.join(directory, `page-${String(pageNo).padStart(3, "0")}.png`);
        const pageHash = sha256(png);
        const cacheHit = await pathExists(localPagePath) && sha256(await fs.readFile(localPagePath)) === pageHash;
        if (!cacheHit) await fs.writeFile(localPagePath, png);
        pages.push({ pageNo, localPath: localPagePath, sha256: pageHash, width, height, cached: cacheHit, text });
        logger.info("PAGE", { page: pageNo, source: "pdf", cached: cacheHit, textLayer: text.reliable });
      }
      const saved = { localPath, sha256: pdf.sha256, byteSize: pdf.buffer.length, pageCount: document.pageCount, textLayerPages, sourceUrl: pdf.sourceUrl };
      logger.info("PDF", { paper: paperId, saved: true, cached: unchanged, pages: saved.pageCount, textLayerPages, bytes: saved.byteSize });
      return { saved, pages };
    } finally { await document.close(); }
  }
}
