import fs from "node:fs/promises";
import path from "node:path";

export async function ensureDir(directory: string): Promise<void> {
  await fs.mkdir(directory, { recursive: true });
}

export async function pathExists(filePath: string): Promise<boolean> {
  try { await fs.access(filePath); return true; } catch { return false; }
}

export async function atomicWrite(filePath: string, data: string | Buffer, options?: { mode?: number }): Promise<void> {
  await ensureDir(path.dirname(filePath));
  const tempPath = `${filePath}.${process.pid}.${Date.now()}.tmp`;
  await fs.writeFile(tempPath, data, options?.mode !== undefined ? { mode: options.mode } : undefined);
  if (options?.mode !== undefined) {
    await fs.chmod(tempPath, options.mode).catch(() => undefined);
  }
  await fs.rename(tempPath, filePath);
}
