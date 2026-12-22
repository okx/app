import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

// Works in a clean Git archive too; never opens env files or build/dependency trees.
const root = fileURLToPath(new URL('../', import.meta.url));
const excluded = new Set(['node_modules', 'target', 'dist']);
function markdown(directory) {
  return readdirSync(directory, { withFileTypes: true }).flatMap((entry) => {
    if (excluded.has(entry.name) || (entry.name.startsWith('.') && entry.name !== '.github')) return [];
    const path = join(directory, entry.name);
    return entry.isDirectory() ? markdown(path) : entry.isFile() && entry.name.endsWith('.md') ? [path] : [];
  });
}

test('public Markdown relative links resolve inside this source checkout', () => {
  const broken = [];
  const files = markdown(root);
  assert.ok(files.length > 0);
  for (const file of files) {
    const source = readFileSync(file, 'utf8');
    for (const match of source.matchAll(/\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g)) {
      const link = match[1].replace(/^<|>$/g, '').split('#')[0];
      if (!link || /^[a-z][\w+.-]*:/i.test(link) || link.startsWith('//')) continue;
      let target;
      try { target = resolve(dirname(file), decodeURIComponent(link)); } catch { target = undefined; }
      const location = target === undefined ? '..' : relative(root, target);
      if (!target || location === '..' || location.startsWith(`..${sep}`) || isAbsolute(location) || !existsSync(target)) {
        broken.push(`${relative(root, file)}:${source.slice(0, match.index).split('\n').length}`);
      }
    }
  }
  assert.deepEqual(broken, [], 'Broken/out-of-checkout relative links at these file:line locations');
});
