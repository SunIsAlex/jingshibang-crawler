import fs from "node:fs";
import path from "node:path";
import { DatabaseSync, type SQLInputValue, type StatementSync } from "node:sqlite";
import { fileURLToPath } from "node:url";
import { config } from "../config.js";

export interface SqliteRunResult {
  changes: number | bigint;
  lastInsertRowid: number | bigint;
}

export interface SqliteStatement {
  get(...params: unknown[]): unknown;
  all(...params: unknown[]): unknown[];
  run(...params: unknown[]): SqliteRunResult;
}

export interface SqliteDatabase {
  exec(sql: string): void;
  pragma(statement: string): unknown;
  prepare(sql: string): SqliteStatement;
  transaction<T extends unknown[], R>(fn: (...args: T) => R): (...args: T) => R;
  close(): void;
}

function normalizeValue(value: unknown): unknown {
  if (value instanceof Uint8Array && !Buffer.isBuffer(value)) {
    return Buffer.from(value.buffer, value.byteOffset, value.byteLength);
  }
  return value;
}

function normalizeRow(row: unknown): unknown {
  if (!row || typeof row !== "object") return row;
  const record = row as Record<string, unknown>;
  const out: Record<string, unknown> = {};
  for (const key of Object.keys(record)) {
    out[key] = normalizeValue(record[key]);
  }
  return out;
}

function normalizeParamObject(input: Record<string, unknown>): Record<string, SQLInputValue> {
  const out: Record<string, SQLInputValue> = {};
  for (const [key, value] of Object.entries(input)) {
    out[key] = value === undefined ? null : (value as SQLInputValue);
  }
  return out;
}

function isPlainNamedParamObject(value: unknown): value is Record<string, unknown> {
  if (!value || typeof value !== "object") return false;
  if (Array.isArray(value) || ArrayBuffer.isView(value)) return false;
  const proto = Object.getPrototypeOf(value);
  return proto === Object.prototype || proto === null;
}

function bindParams(params: unknown[]): unknown[] {
  if (params.length === 1 && isPlainNamedParamObject(params[0])) {
    return [normalizeParamObject(params[0])];
  }
  return params.map((value) => (value === undefined ? null : value));
}

class NodeSqliteStatement implements SqliteStatement {
  constructor(private readonly stmt: StatementSync) {}

  get(...params: unknown[]): unknown {
    const args = bindParams(params) as Parameters<StatementSync["get"]>;
    const row = this.stmt.get(...args);
    return row === undefined ? undefined : normalizeRow(row);
  }

  all(...params: unknown[]): unknown[] {
    const args = bindParams(params) as Parameters<StatementSync["all"]>;
    const rows = this.stmt.all(...args);
    return rows.map((row) => normalizeRow(row));
  }

  run(...params: unknown[]): SqliteRunResult {
    const args = bindParams(params) as Parameters<StatementSync["run"]>;
    const result = this.stmt.run(...args);
    return { changes: result.changes, lastInsertRowid: result.lastInsertRowid };
  }
}

class NodeSqliteAdapter implements SqliteDatabase {
  private readonly raw: DatabaseSync;
  private txDepth = 0;

  constructor(databasePath: string) {
    this.raw = new DatabaseSync(databasePath, {
      allowBareNamedParameters: true,
      allowUnknownNamedParameters: true,
      timeout: 5000,
    });
  }

  exec(sql: string): void {
    this.raw.exec(sql);
  }

  pragma(statement: string): unknown {
    if (statement.includes("=")) {
      this.raw.exec(`PRAGMA ${statement}`);
      return undefined;
    }
    return this.raw.prepare(`PRAGMA ${statement}`).all().map((row) => normalizeRow(row));
  }

  prepare(sql: string): SqliteStatement {
    return new NodeSqliteStatement(this.raw.prepare(sql));
  }

  transaction<T extends unknown[], R>(fn: (...args: T) => R): (...args: T) => R {
    return (...args: T): R => {
      const depth = this.txDepth;
      const savepoint = `sp_${depth}`;
      if (depth === 0) {
        this.raw.exec("BEGIN IMMEDIATE");
      } else {
        this.raw.exec(`SAVEPOINT ${savepoint}`);
      }
      this.txDepth = depth + 1;
      try {
        const result = fn(...args);
        if (depth === 0) {
          this.raw.exec("COMMIT");
        } else {
          this.raw.exec(`RELEASE SAVEPOINT ${savepoint}`);
        }
        return result;
      } catch (error) {
        try {
          if (depth === 0) {
            this.raw.exec("ROLLBACK");
          } else {
            this.raw.exec(`ROLLBACK TO SAVEPOINT ${savepoint}`);
            this.raw.exec(`RELEASE SAVEPOINT ${savepoint}`);
          }
        } catch {
          // Ignore secondary rollback error and rethrow the original error.
        }
        throw error;
      } finally {
        this.txDepth = depth;
      }
    };
  }

  close(): void {
    this.raw.close();
  }
}

function resolveSchemaPath(currentDir: string): string {
  const adjacent = path.join(currentDir, "schema.sql");
  if (fs.existsSync(adjacent)) return adjacent;
  return path.resolve(currentDir, "../../../src/database/schema.sql");
}

export class AppDatabase {
  readonly db: SqliteDatabase;

  constructor(databasePath = config.databasePath) {
    if (databasePath !== ":memory:") {
      fs.mkdirSync(path.dirname(databasePath), { recursive: true });
    }
    this.db = new NodeSqliteAdapter(databasePath);
    this.db.pragma("foreign_keys = ON");
    this.db.pragma("busy_timeout = 5000");
  }

  migrate(): void {
    const currentDir = path.dirname(fileURLToPath(import.meta.url));
    const schema = fs.readFileSync(resolveSchemaPath(currentDir), "utf8");
    this.db.exec(schema);
    this.migrateLegacyImageUniqueness();
    this.ensureColumn("questions", "extraction_method", "TEXT");
  }

  private ensureColumn(table: string, column: string, definition: string): void {
    const columns = this.db.prepare(`PRAGMA table_info(${table})`).all() as Array<{ name: string }>;
    if (!columns.some((item) => item.name === column)) {
      this.db.exec(`ALTER TABLE ${table} ADD COLUMN ${column} ${definition}`);
    }
  }

  private migrateLegacyImageUniqueness(): void {
    const tableSql = (name: string) =>
      (this.db.prepare("SELECT sql FROM sqlite_master WHERE type='table' AND name=?").get(name) as
        | { sql?: string }
        | undefined)?.sql ?? "";
    const assetsLegacy = /UNIQUE\s*\(\s*sha256\s*\)/i.test(tableSql("assets"));
    const pagesLegacy = /UNIQUE\s*\(\s*sha256\s*\)/i.test(tableSql("paper_pages"));
    if (!assetsLegacy && !pagesLegacy) return;

    this.db.pragma("foreign_keys = OFF");
    try {
      this.db.transaction(() => {
        if (assetsLegacy) {
          this.db.exec(`
            ALTER TABLE assets RENAME TO assets_legacy;
            CREATE TABLE assets (
              id INTEGER PRIMARY KEY,
              question_id INTEGER REFERENCES questions(id) ON DELETE CASCADE,
              remote_url TEXT,
              local_path TEXT NOT NULL,
              sha256 TEXT NOT NULL,
              mime_type TEXT NOT NULL,
              downloaded_at TEXT NOT NULL,
              UNIQUE(question_id, sha256)
            );
            INSERT INTO assets SELECT * FROM assets_legacy;
            DROP TABLE assets_legacy;
          `);
        }
        if (pagesLegacy) {
          this.db.exec(`
            ALTER TABLE paper_pages RENAME TO paper_pages_legacy;
            CREATE TABLE paper_pages (
              id INTEGER PRIMARY KEY,
              paper_id INTEGER NOT NULL REFERENCES papers(id) ON DELETE CASCADE,
              page_no INTEGER NOT NULL,
              remote_url TEXT,
              local_path TEXT NOT NULL,
              sha256 TEXT NOT NULL,
              width INTEGER NOT NULL,
              height INTEGER NOT NULL,
              UNIQUE(paper_id, page_no)
            );
            INSERT INTO paper_pages SELECT * FROM paper_pages_legacy;
            DROP TABLE paper_pages_legacy;
          `);
        }
      })();
    } finally {
      this.db.pragma("foreign_keys = ON");
    }
  }

  close(): void {
    this.db.close();
  }
}
