import { config } from "../config.js";
import { RequestScheduler, StopCrawlError } from "../crawler/scheduler.js";
import { isPdfBuffer, safeSourceUrl } from "../pdf/pdf-bytes.js";
import { logger, redactText } from "../utils/logger.js";
import type { RequestSafetyGuard } from "./security.js";

export interface NetworkStats { requests: number; failed: number; rateLimited: boolean }

export function emptyNetworkStats(): NetworkStats {
  return { requests: 0, failed: 0, rateLimited: false };
}

export class HttpStatusError extends Error {
  constructor(message: string, readonly status: number) { super(message); }
}

export interface JingshibangHttpOptions {
  token: string;
  guard: RequestSafetyGuard;
  scheduler?: RequestScheduler;
  stats?: NetworkStats;
  fetchImpl?: typeof fetch;
  timeoutMs?: number;
  maxPdfBytes?: number;
}

/**
 * Jingshibang wraps business errors in HTTP 200 JSON. Login problems surface as
 * `{status: 400, msg: "请先登录"}` or CRMEB-style 41000x token codes.
 */
export function isLoginRequired(payload: unknown): boolean {
  if (!payload || typeof payload !== "object") return false;
  const { status, msg } = payload as { status?: unknown; msg?: unknown };
  if (status === 200) return false;
  if (status === 401 || status === 410000 || status === 410001 || status === 410002) return true;
  return typeof msg === "string" && /登录|token/i.test(msg);
}

/** Read a response body, aborting once it exceeds maxBytes. */
async function readLimited(response: Response, maxBytes: number): Promise<Buffer> {
  const declared = Number(response.headers.get("content-length") ?? "");
  if (Number.isFinite(declared) && declared > maxBytes) {
    await response.body?.cancel();
    throw new Error(`Response is ${declared} bytes, above the ${maxBytes}-byte limit`);
  }
  if (!response.body) return Buffer.alloc(0);
  const chunks: Buffer[] = [];
  let total = 0;
  for await (const chunk of response.body as unknown as AsyncIterable<Uint8Array>) {
    total += chunk.byteLength;
    if (total > maxBytes) throw new Error(`Response exceeded the ${maxBytes}-byte limit`);
    chunks.push(Buffer.from(chunk));
  }
  return Buffer.concat(chunks, total);
}

/**
 * Minimal browser-free HTTP layer for the three endpoints the normal preview flow uses
 * (/api/products, /api/product/detail/:id, /api/public/filepreview). Every request goes through
 * the safety allowlist and the polite RequestScheduler; 401/403/429 and "please log in" payloads
 * stop the crawl immediately. Redirects are refused so traffic never leaves the allowed origin.
 */
export class JingshibangHttp {
  readonly stats: NetworkStats;
  private readonly scheduler: RequestScheduler;
  private readonly fetchImpl: typeof fetch;
  private readonly timeoutMs: number;
  private readonly maxPdfBytes: number;

  constructor(private readonly options: JingshibangHttpOptions) {
    this.stats = options.stats ?? emptyNetworkStats();
    this.scheduler = options.scheduler ?? new RequestScheduler();
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.timeoutMs = options.timeoutMs ?? config.HTTP_TIMEOUT_MS;
    this.maxPdfBytes = options.maxPdfBytes ?? config.PDF_MAX_BYTES;
  }

  async getJson(rawUrl: string): Promise<unknown> {
    return this.request(rawUrl, "api", "application/json, text/plain, */*", async (response, url) => {
      const text = (await readLimited(response, 20 * 1024 * 1024)).toString("utf8");
      let payload: unknown;
      try { payload = JSON.parse(text); } catch {
        throw new Error(`Non-JSON response from ${url.pathname} (${response.headers.get("content-type") ?? "unknown type"})`);
      }
      if (isLoginRequired(payload)) {
        const msg = (payload as { msg?: unknown }).msg;
        throw new StopCrawlError(`Authentication expired or missing (${typeof msg === "string" ? msg : "login required"}); run npm run auth`, 401);
      }
      return payload;
    });
  }

  /**
   * Fetch the preview PDF exactly as the paperDetail page's PDF.js viewer does: same endpoint,
   * same `token` query parameter. This is the online preview, not the quota-metered download.
   */
  async getPreviewPdf(rawUrl: string): Promise<{ buffer: Buffer; sourceUrl: string }> {
    const withToken = new URL(rawUrl);
    withToken.searchParams.set("token", this.options.token);
    return this.request(withToken.toString(), "preview", "application/pdf, */*", async (response, url) => {
      const buffer = await readLimited(response, this.maxPdfBytes);
      if (isPdfBuffer(buffer)) return { buffer, sourceUrl: safeSourceUrl(url.toString()) };
      let payload: unknown;
      try { payload = JSON.parse(buffer.toString("utf8")); } catch { payload = null; }
      if (isLoginRequired(payload)) throw new StopCrawlError("Preview rejected: authentication expired; run npm run auth", 401);
      const msg = payload && typeof payload === "object" ? (payload as { msg?: unknown }).msg : undefined;
      throw new Error(`Preview did not return a PDF (${response.headers.get("content-type") ?? "unknown type"}, ${buffer.length} bytes${typeof msg === "string" ? `, msg=${msg}` : ""})`);
    });
  }

  private request<T>(
    rawUrl: string,
    purpose: "api" | "preview",
    accept: string,
    read: (response: Response, url: URL) => Promise<T>,
  ): Promise<T> {
    const url = this.options.guard.assertAllowedRequest(rawUrl, purpose);
    const safeUrl = redactText(safeSourceUrl(url.toString()));
    return this.scheduler.run(async () => {
      this.stats.requests += 1;
      let response: Response;
      try {
        response = await this.fetchImpl(url, {
          headers: {
            Accept: accept,
            "Authori-zation": `Bearer ${this.options.token}`,
            Authorization: `Bearer ${this.options.token}`,
          },
          redirect: "error",
          signal: AbortSignal.timeout(this.timeoutMs),
        });
      } catch (error) {
        this.stats.failed += 1;
        logger.warn("HTTP", { url: safeUrl, error: redactText(error instanceof Error ? error.message : String(error)) });
        throw error;
      }
      const status = response.status;
      if (status === 401 || status === 403 || status === 429) {
        this.stats.failed += 1;
        if (status === 429) this.stats.rateLimited = true;
        await response.body?.cancel().catch(() => undefined);
        logger.warn(status === 429 ? "RATE_LIMIT" : "HTTP_STOP", { status, url: safeUrl });
        const retryAfter = Number(response.headers.get("retry-after") ?? "");
        throw new StopCrawlError(`HTTP ${status} received from ${url.pathname}; crawl stopped`, status,
          Number.isFinite(retryAfter) && retryAfter > 0 ? retryAfter : undefined);
      }
      if (!response.ok) {
        this.stats.failed += 1;
        await response.body?.cancel().catch(() => undefined);
        throw new HttpStatusError(`HTTP ${status} from ${url.pathname}`, status);
      }
      try {
        const result = await read(response, url);
        logger.debug("HTTP", { status, url: safeUrl });
        return result;
      } catch (error) {
        if (!(error instanceof StopCrawlError)) this.stats.failed += 1;
        throw error;
      }
    });
  }
}
