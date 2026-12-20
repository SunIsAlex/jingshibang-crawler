import fs from "node:fs/promises";
import path from "node:path";
import readline from "node:readline/promises";
import type { Browser, BrowserContext, Page } from "playwright";
import { ensureFreshAuthState, requireAuthToken } from "../auth/auth-state.js";
import { config } from "../config.js";
import { routes } from "../jingshibang/routes.js";
import { ensureDir } from "../utils/files.js";
import { logger } from "../utils/logger.js";

/**
 * OPTIONAL Playwright layer. The crawler's default path is browser-free (see jingshibang/http.ts);
 * this module is only loaded via dynamic import for `npm run auth -- --browser` and the legacy
 * canvas-screenshot fallback. `playwright` is an optionalDependency and is never imported eagerly.
 */

export interface BrowserSession {
  browser: Browser;
  context: BrowserContext;
  page: Page;
  close(): Promise<void>;
}

async function loadPlaywright(): Promise<typeof import("playwright")> {
  try {
    return await import("playwright");
  } catch (error) {
    throw new Error(
      "Playwright is not installed. It is optional and only needed for `npm run auth -- --browser` "
      + "or the canvas-screenshot fallback. Use `npm run auth` (WeChat QR, browser-free) and PREVIEW_SOURCE=pdf, "
      + `or install it with \`npm install playwright\`. (${error instanceof Error ? error.message : String(error)})`,
    );
  }
}

export async function launchBrowser(headless: boolean): Promise<Browser> {
  const { chromium } = await loadPlaywright();
  const executablePath = config.BROWSER_EXECUTABLE_PATH.trim();
  if (executablePath) return chromium.launch({ headless, executablePath });
  const channel = config.BROWSER_CHANNEL.trim();
  try {
    return await chromium.launch({ headless, ...(channel ? { channel } : {}) });
  } catch (error) {
    if (!channel) throw error;
    logger.warn("BROWSER", { message: `Channel ${channel} unavailable; trying Playwright Chromium` });
    return chromium.launch({ headless });
  }
}

export async function createBrowserSession(options: { requireAuth?: boolean; headless?: boolean } = {}): Promise<BrowserSession> {
  // Validates the token (and picks up a finished pending QR scan) before paying for a browser launch.
  if (options.requireAuth !== false) await requireAuthToken(config.authStatePath);
  const status = await ensureFreshAuthState(config.authStatePath);
  const browser = await launchBrowser(options.headless ?? config.HEADLESS);
  const context = await browser.newContext({
    ...(status.exists ? { storageState: config.authStatePath } : {}),
    viewport: { width: 1440, height: 1000 },
    locale: "zh-CN",
  });
  context.setDefaultTimeout(config.BROWSER_TIMEOUT_MS);
  const page = await context.newPage();
  return { browser, context, page, close: () => browser.close() };
}

export async function interactiveLogin(): Promise<void> {
  const browser = await launchBrowser(false);
  try {
    const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: "zh-CN" });
    const page = await context.newPage();
    await page.goto(routes.home, { waitUntil: "domcontentloaded" });
    console.log("请在打开的浏览器中亲自完成菁师帮登录。完成后回到终端按 Enter；不要把密码输入终端。");
    const prompt = readline.createInterface({ input: process.stdin, output: process.stdout });
    try {
      await prompt.question("");
    } finally {
      prompt.close();
    }
    await ensureDir(path.dirname(config.authStatePath));
    const tempStatePath = `${config.authStatePath}.${process.pid}.${Date.now()}.tmp`;
    await context.storageState({ path: tempStatePath });
    await fs.chmod(tempStatePath, 0o600).catch(() => undefined);
    await fs.rename(tempStatePath, config.authStatePath);
    const status = await ensureFreshAuthState(config.authStatePath);
    if (!status.valid) {
      throw new Error(
        status.expired
          ? "Captured session token is already expired. Please try logging in again."
          : "No authentication token was found in the browser session. Please complete login before pressing Enter.",
      );
    }
    logger.info("AUTH", { saved: true, path: config.AUTH_STATE_PATH });
  } finally {
    await browser.close();
  }
}
