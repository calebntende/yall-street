// Static safeguards for the deployment pipeline: they fail if a future edit reorders the lifecycle or weakens a protection.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { test } from 'node:test';

const read = (p) => readFileSync(new URL(`../../${p}`, import.meta.url), 'utf8');
const deploy = read('.github/workflows/deploy.yml');
const at = (text, needle) => {
  const i = text.indexOf(needle);
  assert.notEqual(i, -1, `missing: ${needle}`);
  return i;
};

test('deploys only from main and serializes production changes without cancelling in-flight runs', () => {
  assert.match(deploy, /on:\s+push:\s+branches: \[main\]/);
  assert.match(deploy, /group: deploy-production\s+cancel-in-progress: false/);
  assert.equal(deploy.match(/group: deploy-production/g).length, 1);
});

test('release lifecycle order: gate, re-verify, image, snapshot, migrate, deploy, promote', () => {
  const order = [
    'migration-gate:', 'release:', 'Re-verify the gate', 'Require production to match', 'Build and push API image',
    'Create and verify RDS snapshot', 'Run validated migrations', 'Release to AWS', 'Promote the verified release',
  ].map((n) => at(deploy, n));
  assert.deepEqual(order, [...order].sort((a, b) => a - b));
});

test('migration and snapshot steps only run for changed migrations and never when stale', () => {
  for (const step of ['Create and verify RDS snapshot', 'Run validated migrations']) {
    const block = deploy.slice(at(deploy, step), at(deploy, step) + 400);
    assert.match(block, /has_migrations == 'true'/, step);
    assert.match(block, /STALE != 'true'/, step);
  }
  assert.match(deploy, /needs: \[guard, validate, migration-gate\]/);
});

test('the gate runs on a throwaway local database and the release passes its verdict to aws-release.sh', () => {
  assert.match(deploy, /image: postgres:16/);
  assert.match(deploy, /scripts\/verify-migration-compat\.sh/);
  assert.match(deploy, /MIGRATION_GATE_SHA: \$\{\{ github\.sha \}\}/);
});

test('Flyway validation is never disabled and destructive Flyway commands are never used', () => {
  const files = [
    ...['.github/workflows/deploy.yml', 'server/src/main/resources/application.yml', 'server/src/main/resources/application-dev.yml',
      'server/src/main/java/com/neueda/leap/migration/FlywayMigrationMain.java'],
    ...readdirSync(new URL('../', import.meta.url)).filter((f) => f.endsWith('.sh')).map((f) => `scripts/${f}`),
    ...readdirSync(new URL('./', import.meta.url)).filter((f) => f.endsWith('.sh')).map((f) => `scripts/release/${f}`),
  ];
  const forbidden = [
    /validate-on-migrate\s*[:=]\s*false/i, /validateOnMigrate\(false\)/, /validate_on_migrate\s*[:=]\s*false/i,
    /ignore-?migration-?patterns/i, /ignoreMissingMigrations/i, /out-of-order\s*[:=]\s*true/i, /outOfOrder\s*[:=]\s*true/i,
    /\bflyway\b[^\n]*\b(repair|clean|baseline)\b/i, /cleanDisabled\(false\)/,
  ];
  for (const f of files) {
    const text = read(f).split('\n').filter((l) => !/^\s*(#|\/\/|\*)/.test(l)).join('\n');
    for (const re of forbidden) assert.doesNotMatch(text, re, `${f} must not match ${re}`);
  }
});

test('the migration task is serialized and runs the candidate image with validation on', () => {
  const task = read('scripts/release/run-migration-task.sh');
  assert.match(task, /--started-by "\$STARTED_BY"/);
  assert.match(task, /Another migration task is already running/);
  assert.match(task, /FlywayMigrationMain/);
  assert.match(read('server/src/main/java/com/neueda/leap/migration/FlywayMigrationMain.java'), /validateOnMigrate\(true\)/);
  assert.match(read('server/Dockerfile'), /ENTRYPOINT \["java"\]\s+CMD \["-jar", "app\.jar"\]/);
});

test('snapshots are verified and never deleted by the pipeline', () => {
  const snap = read('scripts/release/rds-snapshot.sh');
  assert.match(snap, /db-snapshot-completed/);
  assert.match(snap, /"\$s_status" == "available"/);
  for (const f of ['scripts/release/rds-snapshot.sh', 'scripts/release/run-migration-task.sh', 'scripts/aws-release.sh', 'scripts/promote-failsafe.sh']) {
    assert.doesNotMatch(read(f), /delete-db-snapshot|delete-db-instance|s3 rm .*failsafe/, f);
  }
});

test('aws-release.sh refuses unvalidated migrations and does not blindly roll back onto an unverified schema', () => {
  const rel = read('scripts/aws-release.sh');
  assert.match(rel, /MIGRATION_GATE_SHA" == "\$RELEASE_SHA"/);
  assert.match(rel, /MIGRATIONS_APPLIED" == "true" && "\$ROLLBACK_SCHEMA_VERIFIED" != "true"/);
  assert.match(rel, /cloudfront create-invalidation/);
  assert.match(rel, /smoke-test-aws\.mjs/);
});

test('every migrating release is promoted automatically only after verification', () => {
  assert.ok(at(deploy, 'Release to AWS') < at(deploy, 'PROMOTE_TARGET: s3'));
  assert.match(read('scripts/promote-failsafe.sh'), /live_frontend" == "\$CANDIDATE_SHA"/);
});
