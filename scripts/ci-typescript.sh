#!/usr/bin/env bash
# Source-only verification: never load .env.local or submit a live payment.
set -euo pipefail

SDK_REPO_ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$SDK_REPO_ROOT/typescript"
pnpm install --frozen-lockfile --ignore-scripts
pnpm audit --prod --audit-level high
pnpm --filter @okxweb3/app-sdk typecheck
pnpm --filter @okxweb3/app-sdk test
