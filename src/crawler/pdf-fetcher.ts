import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import type { SearchOptions } from "../jingshibang/client.js";
import { emptyNetworkStats } from "../jingshibang/http.js";
import { openJingshibang, type JingshibangSession } from "../jingshibang/session.js";
import { ensureDir } from "../utils/files.js";
import { logger } from "../utils/logger.js";
import { StopCrawlError } from "./scheduler.js";

export interface FetchPdfOptions extends SearchOptions { paper?: string }

export function safeFileName(name: string): string {
  return name.replace(/[\\/:*?"<>|\u0000-\u001f]/g, "_").replace(/\s+/g, " ").trim().slice(0, 120);
}

/**
 * Save the original preview PDF of each paper with two direct HTTPS requests (detail + filepreview),
 * the same preview request the paperDetail page makes. No browser, no AI, no download quota.
 */
export async function fetchOriginalPdfs(options: FetchPdfOptions): Promise<void> {
  const stats = emptyNetworkStats();
  const result = { saved: 0, failed: 0 };
  let session: JingshibangSession | null = null;
  try {
    session = await openJingshibang({ stats });
    const { client, guard } = session;
    let papers: Array<{ id: string; store_name: string }>;
    if (options.paper) { guard.registerPaperId(options.paper); papers = [{ id: options.paper, store_name: "" }]; }
    else papers = await client.discover(options);
    for (const paper of papers) {
      try {
        const { detail, pdf } = await client.fetchPdf(paper.id, paper.store_name, Boolean(options.paper));
        const outputPath = path.join(config.outputDir, paper.id, `${safeFileName(detail.store_name) || paper.id}.pdf`);
        await ensureDir(path.dirname(outputPath));
        await fs.copyFile(pdf.localPath, outputPath);
        result.saved += 1;
        console.log(`${paper.id}\t${pdf.pageCount} 页\t文字层 ${pdf.textLayerPages}/${pdf.pageCount} 页\t${outputPath}`);
      } catch (error) {
        if (error instanceof StopCrawlError || options.paper) throw error;
        result.failed += 1;
        logger.warn("PDF", { paper: paper.id, saved: false, message: error instanceof Error ? error.message : String(error) });
      }
    }
  } finally {
    if (session) await session.close();
    console.log("========== PDF Summary ==========");
    console.log(`网络请求：${stats.requests}  保存 PDF：${result.saved}  失败：${result.failed}`);
    console.log("AI 请求：0"); console.log("资料下载额度消耗：0");
  }
}
