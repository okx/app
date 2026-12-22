import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, mkdirSync, writeFileSync, readFileSync, copyFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { spawnSync } from 'node:child_process';

// Isolated CLI doubles: no registry access, credential file, real build or payment.
const expectedCommands = [
  'install --frozen-lockfile --ignore-scripts',
  'audit --prod --audit-level high',
  '--filter @okxweb3/app-sdk typecheck',
  '--filter @okxweb3/app-sdk test',
];

for (let failAt = 0; failAt <= expectedCommands.length; failAt++) {
  test(failAt === 0 ? 'CI runs all SDK gates on success' : `CI preserves failure at gate ${failAt}`, () => {
    const temporary = mkdtempSync(join(tmpdir(), 'app-ci-gate-'));
    try {
      const scripts = join(temporary, 'scripts');
      const sdk = join(temporary, 'typescript');
      const bin = join(temporary, 'bin');
      for (const directory of [scripts, sdk, bin]) mkdirSync(directory, { recursive: true });
      copyFileSync(new URL('./ci-typescript.sh', import.meta.url), join(scripts, 'ci-typescript.sh'));
      const calls = join(temporary, 'calls');
      writeFileSync(calls, '');
      writeFileSync(join(bin, 'pnpm'), '#!/bin/bash\n'
        + 'printf "%s\\n" "$*" >> "$APP_CI_CALLS"\n'
        + 'count=$(wc -l < "$APP_CI_CALLS" | tr -d " ")\n'
        + 'if [ "$count" = "$APP_CI_FAIL_AT" ]; then exit 23; fi\n', { mode: 0o700 });
      const result = spawnSync('/bin/bash', [join(scripts, 'ci-typescript.sh')], {
        cwd: temporary,
        env: { PATH: `${bin}:/usr/bin:/bin`, APP_CI_CALLS: calls, APP_CI_FAIL_AT: String(failAt) },
        encoding: 'utf8',
      });
      assert.equal(result.status, failAt === 0 ? 0 : 23, result.stderr);
      assert.deepEqual(readFileSync(calls, 'utf8').trim().split('\n'),
        expectedCommands.slice(0, failAt || expectedCommands.length));
    } finally {
      rmSync(temporary, { recursive: true, force: true });
    }
  });
}
