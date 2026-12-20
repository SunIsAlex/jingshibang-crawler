import { requireAuthToken } from "../auth/auth-state.js";
import { config } from "../config.js";
import { JingshibangClient } from "./client.js";
import { emptyNetworkStats, JingshibangHttp, type NetworkStats } from "./http.js";
import { RequestSafetyGuard } from "./security.js";

export interface JingshibangSession {
  client: JingshibangClient;
  guard: RequestSafetyGuard;
  stats: NetworkStats;
  close(): Promise<void>;
}

/**
 * Wire up the browser-free client. Playwright is only imported (lazily) if a paper actually needs
 * the canvas-screenshot fallback, so normal runs never launch or even load a browser.
 */
export async function openJingshibang(options: { stats?: NetworkStats } = {}): Promise<JingshibangSession> {
  const token = await requireAuthToken(config.authStatePath);
  const guard = new RequestSafetyGuard();
  const stats = options.stats ?? emptyNetworkStats();
  const http = new JingshibangHttp({ token, guard, stats });
  const canvasFactory = config.PREVIEW_SOURCE === "pdf" ? undefined : async () => {
    const { BrowserCanvasPreview } = await import("../browser/canvas-preview.js");
    return BrowserCanvasPreview.open(guard, stats);
  };
  const client = new JingshibangClient(http, guard, canvasFactory);
  return { client, guard, stats, close: () => client.close() };
}
