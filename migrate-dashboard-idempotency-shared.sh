#!/bin/bash
set -e
BASE="/Users/nick/IdeaProjects/human-guided-development/backend/src"

move_file() {
  local dir=$1 file=$2 subdir=$3 old_pkg=$4 new_pkg=$5
  mv "$dir/$file" "$dir/$subdir/$file"
  sed -i '' "s|^package ${old_pkg};|package ${new_pkg};|" "$dir/$subdir/$file"
  echo "    $file -> $subdir/"
}

add_imports() {
  local file=$1 pkg=$2 imports=$3
  sed -i '' "s|^package ${pkg};$|package ${pkg};\n\n${imports}|" "$file"
}

# ─────────────────────────────────────────────
# dashboard
# ─────────────────────────────────────────────
DASH="$BASE/main/java/ru/hgd/sdlc/application/dashboard"
DASH_PKG="ru.hgd.sdlc.application.dashboard"
echo "==> [dashboard] Moving..."
mkdir -p "$DASH/port/in"
move_file "$DASH" "OverviewQueryUseCase.java" "port/in" "$DASH_PKG" "${DASH_PKG}.port.in"

# ─────────────────────────────────────────────
# idempotency
# ─────────────────────────────────────────────
IDEM="$BASE/main/java/ru/hgd/sdlc/application/idempotency"
IDEM_PKG="ru.hgd.sdlc.application.idempotency"
echo "==> [idempotency] Moving..."
mkdir -p "$IDEM/port/out"
move_file "$IDEM" "IdempotencyRepository.java" "port/out" "$IDEM_PKG" "${IDEM_PKG}.port.out"

# ─────────────────────────────────────────────
# shared — port/ -> port/out/
# ─────────────────────────────────────────────
SHARED="$BASE/main/java/ru/hgd/sdlc/application/shared"
SHARED_PKG="ru.hgd.sdlc.application.shared"
echo "==> [shared] Moving port -> port/out..."
mkdir -p "$SHARED/port/out"
move_file "$SHARED/port" "ClockPort.java"            "out" "${SHARED_PKG}.port" "${SHARED_PKG}.port.out"
move_file "$SHARED/port" "IdentityPort.java"         "out" "${SHARED_PKG}.port" "${SHARED_PKG}.port.out"
move_file "$SHARED/port" "ProcessExecutionPort.java" "out" "${SHARED_PKG}.port" "${SHARED_PKG}.port.out"
move_file "$SHARED/port" "WorkspacePort.java"        "out" "${SHARED_PKG}.port" "${SHARED_PKG}.port.out"

# ─────────────────────────────────────────────
# Global sed — after all moves
# ─────────────────────────────────────────────
echo "==> Global import replacement..."
find "$BASE" -name "*.java" | while read f; do
  sed -i '' \
    -e "s|import ${DASH_PKG}\.OverviewQueryUseCase;|import ${DASH_PKG}.port.in.OverviewQueryUseCase;|g" \
    -e "s|import ${IDEM_PKG}\.IdempotencyRepository;|import ${IDEM_PKG}.port.out.IdempotencyRepository;|g" \
    -e "s|import ${SHARED_PKG}\.port\.ClockPort;|import ${SHARED_PKG}.port.out.ClockPort;|g" \
    -e "s|import ${SHARED_PKG}\.port\.IdentityPort;|import ${SHARED_PKG}.port.out.IdentityPort;|g" \
    -e "s|import ${SHARED_PKG}\.port\.ProcessExecutionPort;|import ${SHARED_PKG}.port.out.ProcessExecutionPort;|g" \
    -e "s|import ${SHARED_PKG}\.port\.WorkspacePort;|import ${SHARED_PKG}.port.out.WorkspacePort;|g" \
    "$f"
done
echo "    done"

# ─────────────────────────────────────────────
# Add imports — dashboard
# ─────────────────────────────────────────────
echo "==> [dashboard] Adding imports to OverviewQueryUseCase..."
# OverviewQueryUseCase references OverviewService.OverviewData — import the outer class
add_imports "$DASH/port/in/OverviewQueryUseCase.java" "${DASH_PKG}.port.in" \
  "import ${DASH_PKG}.OverviewService;"

echo "==> [dashboard] Adding imports to OverviewService..."
# OverviewService implements OverviewQueryUseCase (now in port/in)
add_imports "$DASH/OverviewService.java" "${DASH_PKG}" \
  "import ${DASH_PKG}.port.in.OverviewQueryUseCase;"

# ─────────────────────────────────────────────
# Add imports — idempotency
# ─────────────────────────────────────────────
echo "==> [idempotency] Adding imports to IdempotencyService..."
# IdempotencyService uses IdempotencyRepository (now in port/out)
add_imports "$IDEM/IdempotencyService.java" "${IDEM_PKG}" \
  "import ${IDEM_PKG}.port.out.IdempotencyRepository;"

echo "==> All done. Compiling..."
cd /Users/nick/IdeaProjects/human-guided-development/backend
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home ./gradlew compileJava compileTestJava 2>&1 | grep -E "(error:|cannot find|BUILD)" | head -40
