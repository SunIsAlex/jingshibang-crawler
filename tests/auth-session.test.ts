import fs from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { decodeJwtExpMs, ensureFreshAuthState } from "../src/auth/auth-state.js";
import { Logger, redactText } from "../src/utils/logger.js";

function makeJwt(payload: Record<string, unknown>): string {
  const header = Buffer.from(JSON.stringify({ alg: "HS256", typ: "JWT" })).toString("base64url");
  const body = Buffer.from(JSON.stringify(payload)).toString("base64url");
  return `${header}.${body}.sig`;
}

const tempDirs: string[] = [];

afterEach(async () => {
  while (tempDirs.length > 0) {
    const dir = tempDirs.pop()!;
    await fs.rm(dir, { recursive: true, force: true });
  }
});

describe("auth session helpers", () => {
  it("decodes valid JWT exp claims in milliseconds", () => {
    const token = makeJwt({ exp: 1_900_000_000 });
    expect(decodeJwtExpMs(token)).toBe(1_900_000_000_000);
    expect(decodeJwtExpMs("not-a-jwt")).toBeNull();
    expect(decodeJwtExpMs(makeJwt({ exp: -1 }))).toBeNull();
  });

  it("aligns tokenExpiresAt and adds secure cookie for valid JWTs", async () => {
    const dir = await fs.mkdtemp(path.join(os.tmpdir(), "jsb-auth-"));
    tempDirs.push(dir);
    const authPath = path.join(dir, "auth-state.json");
    const futureExpSec = Math.floor(Date.now() / 1000) + 86_400;
    const token = makeJwt({ exp: futureExpSec });
    await fs.writeFile(authPath, JSON.stringify({
      cookies: [],
      origins: [{
        origin: "https://www.jingshibang.com",
        localStorage: [
          { name: "token", value: token },
          { name: "tokenExpiresAt", value: String(Date.now() + 3600_000) },
        ],
      }],
    }));

    const status = await ensureFreshAuthState(authPath);
    expect(status).toEqual({ exists: true, valid: true, expired: false });

    const updated = JSON.parse(await fs.readFile(authPath, "utf8"));
    const expItem = updated.origins[0].localStorage.find((x: { name: string }) => x.name === "tokenExpiresAt");
    expect(expItem.value).toBe(String(futureExpSec * 1000));
    expect(updated.cookies.find((c: { name: string }) => c.name === "token")).toMatchObject({
      value: token,
      secure: true,
    });
  });

  it("flags expired tokens and throws on corrupted JSON", async () => {
    const dir = await fs.mkdtemp(path.join(os.tmpdir(), "jsb-auth-"));
    tempDirs.push(dir);
    const expiredPath = path.join(dir, "expired.json");
    const expiredToken = makeJwt({ exp: Math.floor(Date.now() / 1000) - 60 });
    await fs.writeFile(expiredPath, JSON.stringify({
      cookies: [],
      origins: [{ origin: "https://www.jingshibang.com", localStorage: [{ name: "token", value: expiredToken }] }],
    }));
    expect(await ensureFreshAuthState(expiredPath)).toEqual({ exists: true, valid: false, expired: true });

    const corruptPath = path.join(dir, "corrupt.json");
    await fs.writeFile(corruptPath, "{not-json");
    await expect(ensureFreshAuthState(corruptPath)).rejects.toThrow(/Corrupted auth state JSON/);
  });

  it("redacts uid, wechat_flag, tokens, and bearer credentials in logs", () => {
    expect(redactText("https://www.jingshibang.com/api/wechat/pcauth2?wechat_flag=secret123&token=jwt456"))
      .toBe("https://www.jingshibang.com/api/wechat/pcauth2?wechat_flag=[REDACTED]&token=[REDACTED]");
    expect(redactText("Bearer abc.def.ghi")).toBe("Bearer [REDACTED]");

    const spy = vi.spyOn(console, "log").mockImplementation(() => undefined);
    try {
      new Logger().info("AUTH", { uid: 42, weChatFlag: "flag-1", token: "jwt-1", ok: true });
      const logged = spy.mock.calls[0]?.[0] as string;
      expect(logged).toContain('"uid":"[REDACTED]"');
      expect(logged).toContain('"weChatFlag":"[REDACTED]"');
      expect(logged).toContain('"token":"[REDACTED]"');
      expect(logged).toContain('"ok":true');
    } finally {
      spy.mockRestore();
    }
  });
});
