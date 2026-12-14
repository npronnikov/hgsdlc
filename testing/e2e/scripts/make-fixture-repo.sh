#!/usr/bin/env bash
# Создаёт локальный bare git-репо (клонируемый) для workspace смоук-прогона.
# Печатает абсолютный путь к bare-репо в stdout.
set -euo pipefail
base="${1:-$(mktemp -d)}"
work="$base/seed"
bare="$base/fixture-repo.git"
rm -rf "$work" "$bare"
git init -q "$work"
git -C "$work" -c user.email=e2e@hgsdlc -c user.name=e2e commit -q --allow-empty -m "seed"
git -C "$work" branch -M main
git clone -q --bare "$work" "$bare"
echo "$bare"
