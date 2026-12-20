import { describe, expect, it, vi } from "vitest";
import { RequestScheduler, StopCrawlError } from "../src/crawler/scheduler.js";
import { buildPreviewUrl, buildProductsUrl, JingshibangClient } from "../src/jingshibang/client.js";
import { isLoginRequired, JingshibangHttp } from "../src/jingshibang/http.js";
import { RequestSafetyGuard } from "../src/jingshibang/security.js";

const noDelay = () => new RequestScheduler(0, 0, 0);

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
}

function makeHttp(fetchImpl: typeof fetch, guard = new RequestSafetyGuard()) {
  return { guard, http: new JingshibangHttp({ token: "secret-token", guard, scheduler: noDelay(), fetchImpl, timeoutMs: 5_000 }) };
}

describe("buildProductsUrl", () => {
  it("uses the search-page shape for a bare keyword", () => {
    const url = new URL(buildProductsUrl({ keyword: "对数函数", page: 2 }));
    expect(url.pathname).toBe("/api/products");
    expect(Object.fromEntries(url.searchParams)).toEqual({ page: "2", limit: "20", keyword: "对数函数", tab_type: "", selectOrder: "" });
  });

  it("uses the list-page shape for filters", () => {
    const url = new URL(buildProductsUrl({ subject: "英语", grade: "高三", year: 2026, region: "海淀" }));
    expect(url.searchParams.get("store_subject")).toBe("英语");
    expect(url.searchParams.get("store_grade")).toBe("高三");
    expect(url.searchParams.get("store_year")).toBe("2026");
    expect(url.searchParams.get("district")).toBe("海淀");
    expect(url.searchParams.get("include_assembly")).toBe("1");
    expect(url.searchParams.get("page")).toBe("1");
  });
});

describe("buildPreviewUrl", () => {
  it("prefers the answer PDF like the paperDetail viewer", () => {
    const url = new URL(buildPreviewUrl("123", { pdf_answer: "/a b.pdf", pdf_paper: "/p.pdf" })!);
    expect(url.searchParams.get("type")).toBe("answer");
    expect(url.searchParams.get("filepath")).toBe("/a b.pdf");
    expect(url.searchParams.has("token")).toBe(false);
    expect(buildPreviewUrl("123", { pdf_answer: "", pdf_paper: "/p.pdf" })).toContain("type=paper");
    expect(buildPreviewUrl("123", { pdf_answer: "", pdf_paper: "" })).toBeNull();
  });
});

describe("isLoginRequired", () => {
  it("detects wrapped login errors", () => {
    expect(isLoginRequired({ status: 400, msg: "请先登录" })).toBe(true);
    expect(isLoginRequired({ status: 410000, msg: "x" })).toBe(true);
    expect(isLoginRequired({ status: 200, msg: "ok" })).toBe(false);
    expect(isLoginRequired({ status: 400, msg: "参数错误" })).toBe(false);
  });
});

describe("JingshibangHttp", () => {
  it("sends both auth headers, refuses redirects and counts requests", async () => {
    const fetchImpl = vi.fn(async (_url: URL | RequestInfo, _init?: RequestInit) => jsonResponse({ status: 200, msg: "ok", data: [] }));
    const { http } = makeHttp(fetchImpl as unknown as typeof fetch);
    await http.getJson("https://www.jingshibang.com/api/products?page=1");
    const init = fetchImpl.mock.calls[0]![1] as RequestInit;
    expect((init.headers as Record<string, string>)["Authori-zation"]).toBe("Bearer secret-token");
    expect((init.headers as Record<string, string>).Authorization).toBe("Bearer secret-token");
    expect(init.redirect).toBe("error");
    expect(http.stats.requests).toBe(1);
  });

  it.each([401, 403, 429])("stops immediately on HTTP %i without retrying", async (status) => {
    const fetchImpl = vi.fn(async () => new Response("", { status }));
    const guard = new RequestSafetyGuard();
    const http = new JingshibangHttp({ token: "t", guard, scheduler: new RequestScheduler(0, 0, 3), fetchImpl: fetchImpl as unknown as typeof fetch });
    await expect(http.getJson("https://www.jingshibang.com/api/products")).rejects.toBeInstanceOf(StopCrawlError);
    expect(fetchImpl).toHaveBeenCalledTimes(1);
    expect(http.stats.rateLimited).toBe(status === 429);
  });

  it("stops on a wrapped 请先登录 payload", async () => {
    const { http } = makeHttp((async () => jsonResponse({ status: 400, msg: "请先登录" })) as unknown as typeof fetch);
    await expect(http.getJson("https://www.jingshibang.com/api/products")).rejects.toMatchObject({ status: 401 });
  });

  it("blocks endpoints outside the allowlist before sending anything", async () => {
    const fetchImpl = vi.fn();
    const { http } = makeHttp(fetchImpl as unknown as typeof fetch);
    await expect(http.getJson("https://www.jingshibang.com/api/download/1")).rejects.toThrow(/Blocked/);
    await expect(http.getJson("https://evil.example.com/api/products")).rejects.toThrow(/cross-origin/);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it("adds the token only to the preview request and redacts it from the stored source URL", async () => {
    const pdf = Buffer.from("%PDF-1.7\n%%EOF");
    const fetchImpl = vi.fn(async (_url: URL | RequestInfo, _init?: RequestInit) => new Response(pdf, { status: 200, headers: { "content-type": "application/pdf" } }));
    const { http } = makeHttp(fetchImpl as unknown as typeof fetch);
    const result = await http.getPreviewPdf("https://www.jingshibang.com/api/public/filepreview?product_id=1&type=answer&filepath=%2Fa.pdf");
    expect((fetchImpl.mock.calls[0]![0] as URL).searchParams.get("token")).toBe("secret-token");
    expect(result.buffer.equals(pdf)).toBe(true);
    expect(result.sourceUrl).not.toContain("secret-token");
  });

  it("rejects non-PDF preview bodies and oversize PDFs", async () => {
    const { http } = makeHttp((async () => jsonResponse({ status: 400, msg: "文件不存在" })) as unknown as typeof fetch);
    await expect(http.getPreviewPdf("https://www.jingshibang.com/api/public/filepreview?product_id=1")).rejects.toThrow(/did not return a PDF/);
    const big = new JingshibangHttp({ token: "t", guard: new RequestSafetyGuard(), scheduler: noDelay(), maxPdfBytes: 1_024,
      fetchImpl: (async () => new Response(Buffer.alloc(4_096, 0x25))) as unknown as typeof fetch });
    await expect(big.getPreviewPdf("https://www.jingshibang.com/api/public/filepreview?product_id=1")).rejects.toThrow(/limit/);
  });
});

describe("JingshibangClient", () => {
  it("discovers papers via the API and registers their ids", async () => {
    const fetchImpl = vi.fn(async () => jsonResponse({ status: 200, msg: "ok", data: [{ id: 42, store_name: "2026 北京 高三 英语" }] }));
    const { http, guard } = makeHttp(fetchImpl as unknown as typeof fetch);
    const client = new JingshibangClient(http, guard);
    const papers = await client.discover({ subject: "英语", grade: "高三" });
    expect(papers.map((paper) => paper.id)).toEqual(["42"]);
    expect(() => guard.assertKnownPaperId("42")).not.toThrow();
  });

  it("refuses undiscovered paper ids without sending a request", async () => {
    const fetchImpl = vi.fn();
    const { http, guard } = makeHttp(fetchImpl as unknown as typeof fetch);
    await expect(new JingshibangClient(http, guard).getDetail("999")).rejects.toThrow(/not discovered/);
    expect(fetchImpl).not.toHaveBeenCalled();
  });

  it("treats uid=0 without PDF paths as an expired login", async () => {
    const { http, guard } = makeHttp((async () => jsonResponse({ status: 200, msg: "ok",
      data: { uid: 0, storeInfo: { id: 7, store_name: "x", pdf_paper: "", pdf_answer: "" } } })) as unknown as typeof fetch);
    await expect(new JingshibangClient(http, guard).getDetail("7", true)).rejects.toBeInstanceOf(StopCrawlError);
  });
});
