import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { analyse, checkChanges, compareVersions, lintSql } from './migration-lint.mjs';

const rules = (sql, opts) => lintSql('V99__x.sql', sql, opts).filter((f) => f.level === 'error').map((f) => f.rule);
const SHA = 'a'.repeat(40);

test('expand-only migrations are accepted', () => {
  assert.deepEqual(rules(`
    CREATE TABLE leap_247.widget (id BIGSERIAL PRIMARY KEY, name TEXT);
    ALTER TABLE leap_247.orders ADD COLUMN note TEXT;
    ALTER TABLE leap_247.orders ADD COLUMN IF NOT EXISTS flag BOOLEAN NOT NULL DEFAULT FALSE;
    CREATE INDEX idx_widget_name ON leap_247.widget(name);
    UPDATE leap_247.orders SET note = '' WHERE note IS NULL;`), []);
});

test('breaking changes are blocked with an actionable message', () => {
  const cases = {
    'DROP TABLE leap_247.widget;': 'drop-object',
    'ALTER TABLE t DROP COLUMN old_col;': 'drop-object',
    'ALTER TABLE t RENAME COLUMN a TO b;': 'rename',
    'ALTER TABLE t RENAME TO u;': 'rename',
    'ALTER TABLE t ALTER COLUMN a TYPE BIGINT;': 'alter-column-type',
    'ALTER TABLE t ALTER COLUMN a SET DATA TYPE TEXT;': 'alter-column-type',
    'ALTER TABLE t ALTER COLUMN a SET NOT NULL;': 'set-not-null',
    'ALTER TABLE t ADD COLUMN a INT NOT NULL;': 'add-not-null-column',
    'TRUNCATE t;': 'truncate',
    'DELETE FROM t;': 'delete-without-where',
  };
  for (const [sql, rule] of Object.entries(cases)) {
    const found = lintSql('V99__x.sql', sql).filter((f) => f.level === 'error');
    assert.equal(found[0]?.rule, rule, sql);
    assert.match(found[0].message, /release|WHERE|DEFAULT|contract|nullable|data/i, `actionable: ${sql}`);
  }
});

test('comments, strings and DO bodies do not trigger rules', () => {
  assert.deepEqual(rules(`-- DROP TABLE x;
    /* TRUNCATE y; */ INSERT INTO t(v) VALUES ('DROP TABLE z');
    DO $$ BEGIN DELETE FROM t; END $$;`), []);
});

test('a contract marker waives drops only when the SHA is an ancestor of the failsafe', () => {
  const sql = `-- flyway-contract: ${SHA} stopped reading old_col\nALTER TABLE t DROP COLUMN old_col;`;
  assert.deepEqual(rules(sql, { isContractApproved: () => true }), []);
  assert.deepEqual(rules(sql, { isContractApproved: () => false }), ['contract-marker', 'drop-object']);
  // Renames and type changes cannot be waived: they need the expand/copy/contract sequence.
  assert.deepEqual(rules(`-- flyway-contract: ${SHA}\nALTER TABLE t RENAME COLUMN a TO b;`, { isContractApproved: () => true }), ['rename']);
});

test('rebuildable-data deletes need an explicit reasoned waiver; constraints with NOT NULL checks are not new NOT NULL columns', () => {
  assert.deepEqual(rules('DELETE FROM cache_table;'), ['delete-without-where']);
  assert.deepEqual(rules('-- flyway-allow: delete-without-where derived cache rebuilt below\nDELETE FROM cache_table;'), []);
  assert.deepEqual(rules('-- flyway-allow: delete-without-where\nDELETE FROM cache_table;'), ['delete-without-where']);
  assert.deepEqual(rules('ALTER TABLE t ADD CONSTRAINT ck CHECK (a IS NOT NULL OR b IS NOT NULL);'), []);
});

test('Flyway history protection: edits, deletes, out-of-order and duplicate versions are blocked', () => {
  const dir = 'server/src/main/resources/db/migration/';
  const { added, errors } = checkChanges([
    { status: 'M', path: `${dir}V3__a.sql` },
    { status: 'D', path: `${dir}V4__b.sql` },
    { status: 'A', path: `${dir}V2__late.sql` },
    { status: 'A', path: `${dir}V5__dup.sql` },
    { status: 'A', path: `${dir}bad-name.sql` },
    { status: 'A', path: `${dir}V6__ok.sql` },
  ], ['1', '3', '4', '5']);
  assert.deepEqual(errors.map((e) => e.rule), ['history-modified', 'history-modified', 'out-of-order', 'duplicate-version', 'filename']);
  assert.equal(added.length, 4);
  assert.ok(compareVersions('10', '9') > 0 && compareVersions('1.2', '1.10') < 0);
});

test('analyse detects only new migrations between the deployed and release commits', () => {
  const repo = mkdtempSync(join(tmpdir(), 'mig-'));
  const run = (...a) => execFileSync('git', a, { cwd: repo, encoding: 'utf8' }).trim();
  const migrations = join(repo, 'server/src/main/resources/db/migration');
  try {
    mkdirSync(migrations, { recursive: true });
    run('init', '-q');
    run('config', 'user.email', 't@t'); run('config', 'user.name', 't');
    writeFileSync(join(migrations, 'V1__init.sql'), 'CREATE TABLE a(id INT);');
    run('add', '.'); run('commit', '-qm', 'init');
    const deployed = run('rev-parse', 'HEAD');
    writeFileSync(join(repo, 'README.md'), 'x'); run('add', '.'); run('commit', '-qm', 'no migration');
    assert.equal(analyseIn(repo, deployed, run('rev-parse', 'HEAD')).hasMigrations, false);

    writeFileSync(join(migrations, 'V2__add.sql'), 'ALTER TABLE a ADD COLUMN b INT;');
    run('add', '.'); run('commit', '-qm', 'safe');
    const safe = analyseIn(repo, deployed, run('rev-parse', 'HEAD'));
    assert.deepEqual([safe.hasMigrations, safe.blocked, safe.added.length], [true, false, 1]);

    writeFileSync(join(migrations, 'V3__drop.sql'), 'ALTER TABLE a DROP COLUMN b;');
    writeFileSync(join(migrations, 'V1__init.sql'), 'CREATE TABLE a(id BIGINT);');
    run('add', '.'); run('commit', '-qm', 'unsafe');
    const unsafe = analyseIn(repo, deployed, run('rev-parse', 'HEAD'));
    assert.equal(unsafe.blocked, true);
    assert.deepEqual(unsafe.errors.map((e) => e.rule).sort(), ['drop-object', 'history-modified']);
  } finally {
    rmSync(repo, { recursive: true, force: true });
  }
});

function analyseIn(cwd, base, head) {
  const previous = process.cwd();
  process.chdir(cwd);
  try { return analyse({ base, head }); } finally { process.chdir(previous); }
}
