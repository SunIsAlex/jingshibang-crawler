import { redactText } from "../utils/logger.js";

/** A preview PDF fetched from Jingshibang. */
export interface CapturedPdf {
  buffer: Buffer;
  sha256: string;
  /** Source URL with temporary credentials removed. Never persist the raw URL. */
  sourceUrl: string;
}

export function isPdfBuffer(buffer: Buffer): boolean {
  // The PDF header may be preceded by up to 1 KiB of junk.
  return buffer.subarray(0, 1_024).includes("%PDF-");
}

export function safeSourceUrl(rawUrl: string): string {
  try {
    const url = new URL(rawUrl);
    for (const key of [...url.searchParams.keys()]) {
      if (/token|sign|signature|expires|credential|session|auth|key/i.test(key)) url.searchParams.set(key, "[REDACTED]");
    }
    return redactText(url.toString());
  } catch { return "[unparseable-url]"; }
}
