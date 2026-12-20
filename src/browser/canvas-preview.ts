import fs from "node:fs/promises";
import path from "node:path";
import type { Locator, Page } from "playwright";
import sharp from "sharp";
import { config } from "../config.js";
import { RequestScheduler, StopCrawlError } from "../crawler/scheduler.js";
import type { CanvasPreviewSource, CapturedPage } from "../jingshibang/client.js";
import type { NetworkStats } from "../jingshibang/http.js";
import { routes } from "../jingshibang/routes.js";
import type { RequestSafetyGuard } from "../jingshibang/security.js";
import { ensureDir, pathExists } from "../utils/files.js";
import { sha256 } from "../utils/hash.js";
import { logger } from "../utils/logger.js";
import { createBrowserSession, type BrowserSession } from "./session.js";
import { NetworkObserver } from "./network-observer.js";

/**
 * OPTIONAL legacy fallback: screenshot the PDF.js canvases of the normal preview page. Only used when
 * PREVIEW_SOURCE=canvas or when the direct preview fetch did not yield a usable PDF. The browser is
 * launched lazily on first use and reused for the rest of the run.
 */
export class BrowserCanvasPreview implements CanvasPreviewSource {
  private readonly scheduler = new RequestScheduler();

  private constructor(
    private readonly session: BrowserSession,
    private readonly guard: RequestSafetyGuard,
    private readonly observer: NetworkObserver,
  ) {}

  static async open(guard: RequestSafetyGuard, stats: NetworkStats): Promise<BrowserCanvasPreview> {
    logger.info("BROWSER", { launch: true, reason: "canvas-fallback" });
    const session = await createBrowserSession();
    const observer = new NetworkObserver(stats);
    observer.attach(session.page);
    return new BrowserCanvasPreview(session, guard, observer);
  }

  async capture(paperId: string, title: string): Promise<CapturedPage[]> {
    const page = this.session.page;
    const url = routes.paperDetail(paperId, title); this.guard.assertAllowedRequest(url, "page");
    await this.scheduler.run(async () => {
      const detailResponse = page.waitForResponse((response) => {
        const responseUrl = new URL(response.url());
        return responseUrl.origin === "https://www.jingshibang.com" && responseUrl.pathname === `/api/product/detail/${paperId}`;
      }, { timeout: config.BROWSER_TIMEOUT_MS });
      const [response] = await Promise.all([detailResponse, page.goto(url, { waitUntil: "domcontentloaded" })]);
      const status = response.status();
      if (status === 401 || status === 403 || status === 429) throw new StopCrawlError(`HTTP ${status} received in browser preview; crawl stopped`, status);
      if (!response.ok()) throw new Error(`Observed endpoint returned HTTP ${status}`);
    });
    await page.locator(".pdf-page canvas").first().waitFor({ state: "visible", timeout: config.BROWSER_TIMEOUT_MS });
    await page.waitForTimeout(1_000);
    return this.captureRenderedPages(page, paperId);
  }

  async close(): Promise<void> {
    this.observer.detach();
    await this.session.close();
  }

  private async captureRenderedPages(page: Page, paperId: string): Promise<CapturedPage[]> {
    const canvases = page.locator(".pdf-page canvas");
    const count = await canvases.count();
    if (!count) throw new Error("Normal preview rendered no PDF canvases");
    const directory = path.join(config.rawPagesDir, paperId); await ensureDir(directory);
    const result: CapturedPage[] = [];
    for (let index = 0; index < count; index += 1) {
      const localPath = path.join(directory, `page-${String(index + 1).padStart(3, "0")}.png`);
      const buffer = await this.readStableCanvas(page, canvases.nth(index));
      const pageHash = sha256(buffer);
      const cacheHit = await pathExists(localPath) && sha256(await fs.readFile(localPath)) === pageHash;
      if (!cacheHit) await fs.writeFile(localPath, buffer);
      const metadata = await sharp(buffer).metadata();
      result.push({ pageNo: index + 1, localPath, sha256: pageHash, width: metadata.width ?? 0, height: metadata.height ?? 0, cached: cacheHit });
      logger.info("PAGE", { page: index + 1, source: "canvas", cached: cacheHit });
    }
    return result;
  }

  private async readStableCanvas(page: Page, canvas: Locator): Promise<Buffer> {
    let previous = "";
    let current = "";
    for (let attempt = 0; attempt < 5; attempt += 1) {
      current = await canvas.evaluate((element) => (element as HTMLCanvasElement).toDataURL("image/png"));
      if (current === previous && current.length > 100) break;
      previous = current;
      await page.waitForTimeout(250);
    }
    const separator = current.indexOf(",");
    if (separator < 0) throw new Error("Rendered canvas did not produce a PNG data URL");
    return Buffer.from(current.slice(separator + 1), "base64");
  }
}
