import fs from "node:fs/promises";
import path from "node:path";
import { config } from "../config.js";
import { StopCrawlError } from "../crawler/scheduler.js";
import { atomicWrite, ensureDir, pathExists } from "../utils/files.js";
import { logger, redactText } from "../utils/logger.js";

/**
 * Browser-free authentication helpers. Everything here uses plain fetch() and the
 * Playwright-compatible storage-state JSON at AUTH_STATE_PATH, so the crawler can
 * authenticate and run without launching a browser.
 */

interface PendingQrState {
  weChatFlag: string;
  qrUrl: string;
  createdAt: number;
}

interface StoredAuthState {
  cookies?: Array<{ name?: string; value?: string; secure?: boolean; [key: string]: unknown }>;
  origins?: Array<{ origin?: string; localStorage?: Array<{ name: string; value: string }> }>;
}

export interface AuthStateStatus {
  exists: boolean;
  valid: boolean;
  expired: boolean;
}

const pendingQrRefreshMs = 4 * 60_000;
const pendingQrMaxAgeMs = 10 * 60_000;
export const jingshibangOrigin = "https://www.jingshibang.com";

function getPendingQrPath(authStatePath = config.authStatePath): string {
  return path.join(path.dirname(authStatePath), "pending-qr.json");
}

class HttpStatusError extends Error {
  constructor(
    message: string,
    readonly status: number,
    readonly retryAfterSeconds?: number,
  ) {
    super(message);
  }
}

export function decodeJwtExpMs(token: string): number | null {
  try {
    const parts = token.split(".");
    if (!parts[1]) return null;
    const payload = JSON.parse(Buffer.from(parts[1], "base64url").toString("utf8")) as { exp?: unknown };
    return typeof payload?.exp === "number" && Number.isFinite(payload.exp) && payload.exp > 0
      ? payload.exp * 1000
      : null;
  } catch {
    return null;
  }
}

async function readAuthState(authStatePath: string): Promise<StoredAuthState> {
  const raw = await fs.readFile(authStatePath, "utf8");
  try {
    return JSON.parse(raw) as StoredAuthState;
  } catch (error) {
    throw new Error(
      `Corrupted auth state JSON at ${authStatePath}: ${error instanceof Error ? error.message : String(error)}. Run npm run auth to re-authenticate.`,
    );
  }
}

/** The Jingshibang JWT from localStorage (preferred) or the token cookie. */
export function extractToken(state: StoredAuthState): string | undefined {
  const ls = state?.origins?.find((o) => o.origin === jingshibangOrigin)?.localStorage;
  const lsToken = Array.isArray(ls) ? ls.find((x) => x.name === "token")?.value : undefined;
  const cookieToken = Array.isArray(state?.cookies) ? state.cookies.find((c) => c.name === "token")?.value : undefined;
  return lsToken || cookieToken || undefined;
}

/**
 * Jingshibang's frontend sets localStorage.tokenExpiresAt to only 12h even though the server JWT
 * is valid for 7 days, and deletes localStorage.token on boot if Date.now() >= tokenExpiresAt.
 * Keep tokenExpiresAt aligned with the JWT's actual exp so valid tokens aren't wiped prematurely
 * when the state is loaded into a browser.
 */
export async function ensureFreshAuthState(authStatePath: string): Promise<AuthStateStatus> {
  if (!(await pathExists(authStatePath))) {
    return { exists: false, valid: false, expired: false };
  }
  const state = await readAuthState(authStatePath);
  const ls = state?.origins?.find((o) => o.origin === jingshibangOrigin)?.localStorage;
  const token = extractToken(state);
  if (!token) {
    return { exists: true, valid: false, expired: false };
  }

  const jwtExpMs = decodeJwtExpMs(token);
  if (jwtExpMs !== null && jwtExpMs <= Date.now()) {
    return { exists: true, valid: false, expired: true };
  }

  if (Array.isArray(ls) && jwtExpMs && jwtExpMs > Date.now() + 60_000) {
    let changed = false;
    const expStr = String(jwtExpMs);
    const expItem = ls.find((x) => x.name === "tokenExpiresAt");
    if (!expItem) {
      ls.push({ name: "tokenExpiresAt", value: expStr });
      changed = true;
    } else if (Number(expItem.value) < jwtExpMs) {
      expItem.value = expStr;
      changed = true;
    }

    if (Array.isArray(state.cookies)) {
      const existingCookie = state.cookies.find((c) => c.name === "token");
      if (!existingCookie) {
        state.cookies.push({
          name: "token",
          value: token,
          domain: "www.jingshibang.com",
          path: "/",
          expires: -1,
          httpOnly: false,
          secure: true,
          sameSite: "Lax",
        });
        changed = true;
      } else if (!existingCookie.secure) {
        existingCookie.secure = true;
        changed = true;
      }
    }

    if (changed) {
      await atomicWrite(authStatePath, JSON.stringify(state, null, 2), { mode: 0o600 });
    }
  }

  return { exists: true, valid: true, expired: false };
}

/**
 * Return a valid, unexpired token for direct API calls. Picks up a QR scan that finished after a
 * previous `npm run auth` was interrupted. Throws an actionable error otherwise.
 */
export async function requireAuthToken(authStatePath = config.authStatePath): Promise<string> {
  let status = await ensureFreshAuthState(authStatePath);
  if (!status.valid) {
    await checkPendingQrAuth(authStatePath);
    status = await ensureFreshAuthState(authStatePath);
  }
  if (!status.exists) {
    throw new Error(`Authentication state not found at ${authStatePath}. Run npm run auth first.`);
  }
  if (!status.valid && status.expired) {
    const existingToken = extractToken(await readAuthState(authStatePath));
    if (existingToken) {
      try {
        const res = await fetchJson<{ status?: number; data?: { uid?: unknown } }>(
          `${jingshibangOrigin}/api/user`,
          {
            headers: {
              "Authori-zation": `Bearer ${existingToken}`,
              Authorization: `Bearer ${existingToken}`,
            },
            timeoutMs: 15_000,
          },
        );
        if (res?.status === 200 && Number(res?.data?.uid) > 0) {
          logger.info("AUTH", { serverVerified: true, jwtExpPassed: true });
          return existingToken;
        }
      } catch (error) {
        logger.debug("AUTH", { step: "verify-expired-token", message: redactText(error instanceof Error ? error.message : String(error)) });
      }
    }
  }
  if (!status.valid) {
    throw new Error(
      status.expired
        ? `Authentication token in ${authStatePath} has expired. Run npm run auth first.`
        : `Authentication state in ${authStatePath} does not contain a valid token. Run npm run auth first.`,
    );
  }
  const token = extractToken(await readAuthState(authStatePath));
  if (!token) throw new Error(`Authentication state in ${authStatePath} does not contain a token. Run npm run auth first.`);
  return token;
}

async function fetchJson<T = unknown>(
  url: string,
  options: { method?: string; headers?: Record<string, string>; timeoutMs?: number } = {},
): Promise<T> {
  const response = await fetch(url, {
    method: options.method ?? "GET",
    ...(options.headers ? { headers: options.headers } : {}),
    signal: AbortSignal.timeout(options.timeoutMs ?? 15_000),
  });
  if (!response.ok) {
    const retryAfter = Number(response.headers.get("retry-after") ?? "");
    throw new HttpStatusError(
      `HTTP ${response.status} from ${redactText(url)}`,
      response.status,
      Number.isFinite(retryAfter) ? retryAfter : undefined,
    );
  }
  return (await response.json()) as T;
}

function assertValidQrUrl(rawUrl: string): URL {
  const url = new URL(rawUrl);
  if (url.protocol !== "https:") {
    throw new Error(`Refusing non-HTTPS QR code URL protocol: ${url.protocol}`);
  }
  return url;
}

async function downloadQrImage(rawUrl: string, destPath: string): Promise<void> {
  const url = assertValidQrUrl(rawUrl);
  const response = await fetch(url, {
    redirect: "follow",
    signal: AbortSignal.timeout(20_000),
  });
  if (response.url) {
    assertValidQrUrl(response.url);
  }
  if (!response.ok) {
    throw new Error(`Failed to download QR code image: HTTP ${response.status}`);
  }
  const contentType = response.headers.get("content-type") ?? "";
  if (contentType && !/^image\//i.test(contentType)) {
    throw new Error(`Unexpected QR image content-type: ${contentType}`);
  }
  const buffer = Buffer.from(await response.arrayBuffer());
  if (buffer.length === 0) {
    throw new Error("Downloaded QR code image was empty");
  }
  await atomicWrite(path.resolve(destPath), buffer);
}

async function saveWeChatTokenToAuthState(token: string, authStatePath = config.authStatePath): Promise<void> {
  let userInfo: Record<string, unknown> = {};
  try {
    const userRes = await fetchJson<{ status?: number; data?: Record<string, unknown> }>(
      `${jingshibangOrigin}/api/user`,
      {
        headers: {
          "Authori-zation": `Bearer ${token}`,
          Authorization: `Bearer ${token}`,
        },
      },
    );
    if (userRes?.data && typeof userRes.data === "object") {
      userInfo = userRes.data;
    }
  } catch (error) {
    logger.debug("AUTH", { step: "fetch-user", message: redactText(error instanceof Error ? error.message : String(error)) });
  }

  const jwtExpMs = decodeJwtExpMs(token) ?? Date.now() + 7 * 24 * 3600 * 1000;
  // Playwright storage-state layout, so the same file also works for the optional browser fallback.
  const authState = {
    cookies: [
      {
        name: "token",
        value: token,
        domain: "www.jingshibang.com",
        path: "/",
        expires: -1,
        httpOnly: false,
        secure: true,
        sameSite: "Lax",
      },
    ],
    origins: [
      {
        origin: jingshibangOrigin,
        localStorage: [
          { name: "token", value: token },
          { name: "tabCount", value: "1" },
          { name: "userInfo", value: JSON.stringify(userInfo) },
          { name: "tokenExpiresAt", value: String(jwtExpMs) },
        ],
      },
    ],
  };

  await atomicWrite(authStatePath, JSON.stringify(authState, null, 2), { mode: 0o600 });
  await fs.rm(getPendingQrPath(authStatePath), { force: true }).catch(() => undefined);
  logger.info("AUTH", { saved: true, path: config.AUTH_STATE_PATH, method: "qr-api" });
}

export async function checkPendingQrAuth(authStatePath = config.authStatePath): Promise<boolean> {
  const pendingQrPath = getPendingQrPath(authStatePath);
  if (!(await pathExists(pendingQrPath))) return false;
  try {
    const pending = JSON.parse(await fs.readFile(pendingQrPath, "utf8")) as PendingQrState;
    if (!pending?.weChatFlag || typeof pending.createdAt !== "number" || Date.now() - pending.createdAt > pendingQrMaxAgeMs) {
      await fs.rm(pendingQrPath, { force: true }).catch(() => undefined);
      return false;
    }
    const res = await fetchJson<{ status?: number; data?: { token?: string } }>(
      `${jingshibangOrigin}/api/wechat/pcauth2?wechat_flag=${encodeURIComponent(pending.weChatFlag)}`,
    );
    if (res?.status === 200 && res.data?.token) {
      await saveWeChatTokenToAuthState(res.data.token, authStatePath);
      return true;
    }
  } catch (error) {
    logger.debug("AUTH", { step: "check-pending-qr", message: redactText(error instanceof Error ? error.message : String(error)) });
  }
  return false;
}

/**
 * Headless login for machines without a display: fetches the WeChat login QR code via Jingshibang's API,
 * persists weChatFlag to pending-qr.json so scans are never lost across restarts, and stores
 * auth-state.json once the user scans the QR code.
 */
export async function qrCodeLogin(qrFile: string, timeoutMs = 5 * 60_000): Promise<void> {
  if (await checkPendingQrAuth(config.authStatePath)) {
    console.log("已检测到先前扫码完成的登录状态，凭证已保存。");
    return;
  }

  const pendingQrPath = getPendingQrPath(config.authStatePath);
  await ensureDir(path.dirname(path.resolve(qrFile)));
  await ensureDir(path.dirname(pendingQrPath));

  let pending: PendingQrState | null = null;
  if (await pathExists(pendingQrPath)) {
    try {
      const existing = JSON.parse(await fs.readFile(pendingQrPath, "utf8")) as PendingQrState;
      if (existing?.weChatFlag && existing?.qrUrl && typeof existing.createdAt === "number" && Date.now() - existing.createdAt < pendingQrRefreshMs) {
        assertValidQrUrl(existing.qrUrl);
        pending = existing;
      }
    } catch {
      await fs.rm(pendingQrPath, { force: true }).catch(() => undefined);
    }
  }

  const refreshQr = async (): Promise<PendingQrState> => {
    const res = await fetchJson<{ status?: number; data?: { url?: string; weChatFlag?: string } }>(
      `${jingshibangOrigin}/api/getwxpic`,
      { method: "POST" },
    );
    const qrUrl = res?.data?.url;
    const weChatFlag = res?.data?.weChatFlag;
    if (!qrUrl || !weChatFlag) {
      throw new Error(`Unexpected /api/getwxpic response: ${redactText(JSON.stringify(res))}`);
    }
    assertValidQrUrl(qrUrl);
    const next: PendingQrState = { weChatFlag, qrUrl, createdAt: Date.now() };
    await atomicWrite(pendingQrPath, JSON.stringify(next, null, 2), { mode: 0o600 });
    await downloadQrImage(qrUrl, qrFile);
    console.log(`请用已关注"北京题库"的微信扫描二维码：${path.resolve(qrFile)}`);
    return next;
  };

  if (!pending) {
    pending = await refreshQr();
  } else if (!(await pathExists(qrFile))) {
    await downloadQrImage(pending.qrUrl, qrFile);
    console.log(`请用已关注"北京题库"的微信扫描二维码：${path.resolve(qrFile)}`);
  } else {
    console.log(`请用已关注"北京题库"的微信扫描二维码：${path.resolve(qrFile)}`);
  }

  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (Date.now() - pending.createdAt > pendingQrRefreshMs) {
      pending = await refreshQr();
    }
    let token: string | undefined;
    try {
      const res = await fetchJson<{ status?: number; msg?: string; data?: { token?: string; status?: string } }>(
        `${jingshibangOrigin}/api/wechat/pcauth2?wechat_flag=${encodeURIComponent(pending.weChatFlag)}`,
      );
      if (res?.status === 200 && res.data?.token) {
        token = res.data.token;
      }
    } catch (error) {
      if (error instanceof HttpStatusError && (error.status === 403 || error.status === 429)) {
        throw new StopCrawlError(`QR login stopped due to HTTP ${error.status}`, error.status, error.retryAfterSeconds);
      }
      logger.debug("AUTH", { step: "poll-qr", message: redactText(error instanceof Error ? error.message : String(error)) });
    }
    if (token) {
      await saveWeChatTokenToAuthState(token, config.authStatePath);
      return;
    }
    await new Promise((r) => setTimeout(r, 2_000));
  }

  throw new Error("Login was not completed before the QR login timed out");
}
