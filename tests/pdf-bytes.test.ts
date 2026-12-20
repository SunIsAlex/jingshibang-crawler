import { describe, expect, it } from "vitest";
import { isPdfBuffer, safeSourceUrl } from "../src/pdf/pdf-bytes.js";

describe("PDF byte helpers", () => {
  it("recognizes PDF bytes", () => {
    expect(isPdfBuffer(Buffer.from("%PDF-1.7\n..."))).toBe(true);
    expect(isPdfBuffer(Buffer.from('{"url":"x"}'))).toBe(false);
  });

  it("never keeps temporary preview credentials in stored URLs", () => {
    const url = safeSourceUrl("https://www.jingshibang.com/api/public/filepreview?product_id=1&type=answer&token=abc&Signature=xyz");
    expect(url).not.toMatch(/abc|xyz/);
    expect(url).toContain("product_id=1");
  });
});
