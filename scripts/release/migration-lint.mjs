#!/usr/bin/env node
// Migration safety gate. Detects the Flyway migrations a release adds relative to what is deployed and blocks the ones that
// would break the running (or failsafe) backend, BEFORE anything in production is modified.
//
//   node scripts/release/migration-lint.mjs --base <deployedSha> --head <releaseSha> [--failsafe <sha>] [--output <file>]
//
// Exit 0 = safe (or no migrations), 1 = blocked. The JSON report lists added migrations, errors and warnings.
// Policy: expand-and-contract. A release may only EXPAND the schema (new tables, nullable/defaulted columns, indexes).
// Breaking changes are split across releases; the final "contract" step (drop / set not null) needs an explicit marker
//   -- flyway-contract: <40-char sha> <why>
// where the sha is a release that already stopped using the object and is an ancestor of (or equal to) the failsafe.
// Deleting/truncating tables that the migration itself rebuilds needs "-- flyway-allow: <rule> <reason>" (visible in review).
import { execFileSync } from 'node:child_process';
import { appendFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

export const MIGRATION_DIRS = ['server/src/main/resources/db/migration', 'server/src/main/resources/db/dev'];
const VERSIONED = /^V(\d+(?:[._]\d+)*)__[A-Za-z0-9][A-Za-z0-9_]*\.sql$/;
const ALLOW_MARKER = /^\s*--\s*flyway-allow:[ \t]*([a-z-]+)[ \t]+(\S.*)$/gim; // reviewed waiver for rebuildable data
const CONTRACT_MARKER = /^\s*--\s*flyway-contract:\s*([0-9a-f]{40})\b/im;

const versionKey = (v) => v.replace(/_/g, '.').split('.').map(Number);
export function compareVersions(a, b) {
  const x = versionKey(a), y = versionKey(b);
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (x[i] ?? 0) - (y[i] ?? 0);
    if (d) return d;
  }
  return 0;
}

export function stripSql(sql) {
  return sql
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/--[^\n]*/g, ' ')
    .replace(/\$([A-Za-z_]*)\$[\s\S]*?\$\1\$/g, "''") // DO $$ ... $$ bodies are opaque
    .replace(/'(?:[^']|'')*'/g, "''");
}

// Each rule: id, test on one normalised statement, a message that says what to do, and whether a contract marker may waive it.
const RULES = [
  { id: 'drop-object', level: 'error', contractable: true,
    test: (s) => /^drop\s+(table|schema|type|view|materialized\s+view)\b/.test(s)
      || /^alter\s+table\b.*\bdrop\s+column\b/.test(s),
    message: 'Dropping tables/columns breaks the running backend and the failsafe, which still read or write them. Split it: (1) release N stops using the object, (2) once that release is the promoted failsafe, drop it in release N+1 with "-- flyway-contract: <sha of release N>".' },
  { id: 'rename', level: 'error', contractable: false,
    test: (s) => /^alter\s+table\b.*\brename\s+(to|column)\b/.test(s) || /^alter\s+table\b.*\brename\s+\w+\s+to\b/.test(s),
    message: 'Renames are not backward compatible. Add the new table/column, have the application write both, backfill, switch reads, then drop the old one in a later contract release.' },
  { id: 'alter-column-type', level: 'error', contractable: false,
    test: (s) => /^alter\s+table\b.*\balter\s+(column\s+)?\w+\s+(set\s+data\s+)?type\b/.test(s),
    message: 'Changing a column type rewrites the table and can break the running backend. Add a new column of the new type, backfill it in batches, migrate reads/writes, then contract the old column in a later release.' },
  { id: 'set-not-null', level: 'error', contractable: true,
    test: (s) => /^alter\s+table\b.*\balter\s+(column\s+)?\w+\s+set\s+not\s+null\b/.test(s),
    message: 'SET NOT NULL makes inserts from the running backend fail. First release: backfill and write the value from the application. Later contract release (after that release is the failsafe): set NOT NULL with "-- flyway-contract: <sha>".' },
  { id: 'add-not-null-column', level: 'error', contractable: false,
    test: (s) => /^alter\s+table\b.*\badd\s+(column\s+)?(if\s+not\s+exists\s+)?(?!constraint\b)\w+\s+[^,]*\bnot\s+null\b/.test(s)
      && !/\bdefault\b/.test(s) && !/\bgenerated\b/.test(s),
    message: 'ADD COLUMN ... NOT NULL without a DEFAULT fails on existing rows and on inserts from the running backend. Add the column as nullable (or with a DEFAULT) and tighten it in a later contract release.' },
  { id: 'truncate', level: 'error', contractable: false, allowable: true,
    test: (s) => /^truncate\b/.test(s),
    message: 'TRUNCATE destroys production data. Use a bounded data fix with a WHERE clause, or, if the table only holds data the migration rebuilds, add "-- flyway-allow: truncate <why the data is rebuilt>".' },
  { id: 'delete-without-where', level: 'error', contractable: false, allowable: true,
    test: (s) => /^delete\s+from\b/.test(s) && !/\bwhere\b/.test(s),
    message: 'DELETE without WHERE removes every row. Add a WHERE clause that matches only the rows to remove, or, if the table only holds data this migration rebuilds, add "-- flyway-allow: delete-without-where <why the data is rebuilt>".' },
  { id: 'update-without-where', level: 'warn', contractable: false,
    test: (s) => /^update\b/.test(s) && !/\bwhere\b/.test(s),
    message: 'UPDATE without WHERE rewrites every row and holds locks; prefer batched backfills.' },
  { id: 'stricter-constraint', level: 'warn', contractable: false,
    test: (s) => /^alter\s+table\b.*\badd\s+constraint\b.*\b(check|unique|foreign\s+key|exclude)\b/.test(s) && !/\bnot\s+valid\b/.test(s),
    message: 'A new CHECK/UNIQUE/FOREIGN KEY constraint can reject writes from the running backend; the compatibility gate exercises the current and failsafe backends against it. Consider NOT VALID + VALIDATE CONSTRAINT.' },
  { id: 'drop-constraint-or-index', level: 'warn', contractable: false,
    test: (s) => /^drop\s+index\b/.test(s) || /^alter\s+table\b.*\bdrop\s+constraint\b/.test(s),
    message: 'Dropping an index/constraint can slow or loosen the running backend; confirm it is no longer relied upon.' },
];

// Split on ';' and normalise whitespace/case. Good enough for the DDL used here; $$ bodies were already neutralised.
export function statements(sql) {
  return stripSql(sql).split(';').map((s) => s.replace(/\s+/g, ' ').trim().toLowerCase()).filter(Boolean);
}

/** lintSql(name, sql, { isContractApproved(sha) => boolean }) => findings[] */
export function lintSql(name, sql, { isContractApproved = () => false } = {}) {
  const findings = [];
  const marker = CONTRACT_MARKER.exec(sql);
  let contractOk = false;
  if (marker) {
    contractOk = isContractApproved(marker[1]);
    if (!contractOk) {
      findings.push({ level: 'error', file: name, rule: 'contract-marker',
        message: `Contract marker references ${marker[1]}, which is not an ancestor of (or equal to) the failsafe release. The failsafe must already be a release that no longer uses the object; promote it first or reference the correct SHA.` });
    }
  }
  const allowed = new Set([...sql.matchAll(ALLOW_MARKER)].map((m) => m[1]));
  for (const statement of statements(sql)) {
    for (const rule of RULES) {
      if (!rule.test(statement)) continue;
      if (rule.contractable && contractOk) continue;
      if (rule.allowable && allowed.has(rule.id)) continue;
      findings.push({ level: rule.level, file: name, rule: rule.id, statement: statement.slice(0, 140), message: rule.message });
    }
  }
  return findings;
}

/** checkChanges([{status, path}], deployedVersions) => { added[], errors[] } — Flyway history protection. */
export function checkChanges(changes, deployedVersions) {
  const added = [], errors = [];
  const maxDeployed = [...deployedVersions].sort(compareVersions).at(-1);
  const seen = new Map([...deployedVersions].map((v) => [v, 'deployed']));
  for (const { status, path } of changes) {
    const name = path.split('/').pop();
    if (status === 'A') {
      added.push(path);
      const m = VERSIONED.exec(name);
      if (!m) {
        errors.push({ level: 'error', file: path, rule: 'filename',
          message: `"${name}" is not a valid versioned migration name. Use V<version>__<description>.sql (repeatable/undo migrations are not supported by this pipeline).` });
        continue;
      }
      const v = m[1].replace(/_/g, '.');
      if (seen.has(v)) {
        errors.push({ level: 'error', file: path, rule: 'duplicate-version',
          message: `Version ${v} already exists (${seen.get(v)}). Pick the next unused version number.` });
      } else if (maxDeployed && compareVersions(v, maxDeployed) < 0 && path.includes('/db/migration/')) {
        errors.push({ level: 'error', file: path, rule: 'out-of-order',
          message: `Version ${v} is lower than the highest deployed version ${maxDeployed}. Flyway would reject or silently skip it; renumber it above ${maxDeployed}.` });
      }
      seen.set(v, path);
    } else {
      errors.push({ level: 'error', file: path, rule: 'history-modified',
        message: `Migration ${path} was ${status === 'D' ? 'deleted' : 'modified'} after being deployed. Flyway checksums forbid this and validation will not be disabled. Revert the change and add a NEW migration instead.` });
    }
  }
  return { added, errors };
}

const git = (...args) => execFileSync('git', args, { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });

export function gitChanges(base, head) {
  const out = git('diff', '--name-status', '--no-renames', base, head, '--', ...MIGRATION_DIRS);
  return out.split('\n').filter(Boolean).map((line) => {
    const [status, path] = line.split('\t');
    return { status, path };
  });
}

export function deployedVersions(base) {
  const out = git('ls-tree', '-r', '--name-only', base, '--', ...MIGRATION_DIRS);
  return out.split('\n').filter(Boolean).map((p) => VERSIONED.exec(p.split('/').pop())?.[1]?.replace(/_/g, '.')).filter(Boolean);
}

function isAncestor(a, b) {
  try { execFileSync('git', ['merge-base', '--is-ancestor', a, b], { stdio: 'ignore' }); return true; } catch { return false; }
}

export function analyse({ base, head, failsafe }) {
  const changes = gitChanges(base, head);
  const { added, errors } = checkChanges(changes, deployedVersions(base));
  const findings = [...errors];
  for (const path of added) {
    findings.push(...lintSql(path, git('show', `${head}:${path}`), {
      isContractApproved: (sha) => Boolean(failsafe) && isAncestor(sha, failsafe) }));
  }
  const problems = findings.filter((f) => f.level === 'error');
  return { base, head, failsafe: failsafe ?? null, hasMigrations: changes.length > 0, added,
    blocked: problems.length > 0, errors: problems, warnings: findings.filter((f) => f.level === 'warn') };
}

export function report(r) {
  const out = [];
  out.push(r.hasMigrations ? `Migrations changed between ${r.base.slice(0, 12)} and ${r.head.slice(0, 12)}: ${r.added.join(', ') || '(none added)'}` : 'No migration changes.');
  for (const f of r.warnings) out.push(`::warning file=${f.file}::[${f.rule}] ${f.message}`);
  for (const f of r.errors) out.push(`::error file=${f.file}::[${f.rule}] ${f.statement ? `\`${f.statement}\` — ` : ''}${f.message}`);
  if (r.blocked) out.push('BLOCKED: production was not modified. Fix the migration(s) above (see docs/github-actions-cd.md, "Safe migrations").');
  return out.join('\n');
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const argv = process.argv.slice(2), args = {};
  for (let i = 0; i < argv.length; i += 2) args[argv[i].replace(/^--/, '')] = argv[i + 1];
  if (!args.base || !args.head) { console.error('usage: migration-lint.mjs --base <sha> --head <sha> [--failsafe <sha>] [--output file]'); process.exit(2); }
  const result = analyse({ base: args.base, head: args.head, failsafe: args.failsafe });
  console.log(report(result));
  if (args.output) writeFileSync(args.output, JSON.stringify(result, null, 2));
  if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, `has_migrations=${result.hasMigrations}\n`);
  process.exit(result.blocked ? 1 : 0);
}
