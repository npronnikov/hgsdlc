#!/bin/bash
set -e
BASE="/Users/nick/IdeaProjects/human-guided-development/backend/src"
EX="$BASE/main/java/ru/hgd/sdlc/application/execution"
EX_PKG="ru.hgd.sdlc.application.execution"

move_file() {
  local src_dir=$1 file=$2 dst_dir=$3 old_pkg=$4 new_pkg=$5
  mv "$src_dir/$file" "$dst_dir/$file"
  sed -i '' "s|^package ${old_pkg};|package ${new_pkg};|" "$dst_dir/$file"
  echo "    $file ($old_pkg -> $new_pkg)"
}

add_imports() {
  local file=$1 pkg=$2 imports=$3
  sed -i '' "s|^package ${pkg};$|package ${pkg};\n\n${imports}|" "$file"
}

mkdir -p "$EX/port/in" "$EX/port/out" "$EX/result" "$EX/exception"

# ─────────────────────────────────────────────
# port/in — use cases from root
# ─────────────────────────────────────────────
echo "==> [execution] Moving use cases from root to port/in..."
move_file "$EX" "ExecutionCommandUseCase.java" "$EX/port/in" "$EX_PKG" "${EX_PKG}.port.in"
move_file "$EX" "ExecutionQueryUseCase.java"   "$EX/port/in" "$EX_PKG" "${EX_PKG}.port.in"

# ─────────────────────────────────────────────
# port/in — use cases from individual subpackages
# ─────────────────────────────────────────────
echo "==> [execution] Consolidating subpackage use cases into port/in..."
move_file "$EX/approve" "ExecutionApproveUseCase.java" "$EX/port/in" "${EX_PKG}.approve" "${EX_PKG}.port.in"
move_file "$EX/audit"   "ExecutionAuditUseCase.java"   "$EX/port/in" "${EX_PKG}.audit"   "${EX_PKG}.port.in"
move_file "$EX/cancel"  "ExecutionCancelUseCase.java"  "$EX/port/in" "${EX_PKG}.cancel"  "${EX_PKG}.port.in"
move_file "$EX/find"    "ExecutionFindUseCase.java"    "$EX/port/in" "${EX_PKG}.find"    "${EX_PKG}.port.in"
move_file "$EX/input"   "ExecutionInputUseCase.java"   "$EX/port/in" "${EX_PKG}.input"   "${EX_PKG}.port.in"
move_file "$EX/list"    "ExecutionListUseCase.java"    "$EX/port/in" "${EX_PKG}.list"    "${EX_PKG}.port.in"
move_file "$EX/rework"  "ExecutionReworkUseCase.java"  "$EX/port/in" "${EX_PKG}.rework"  "${EX_PKG}.port.in"
move_file "$EX/start"   "ExecutionStartUseCase.java"   "$EX/port/in" "${EX_PKG}.start"   "${EX_PKG}.port.in"

# ─────────────────────────────────────────────
# port/out — repositories + outbound ports from root
# ─────────────────────────────────────────────
echo "==> [execution] Moving repositories and ports to port/out..."
for repo in \
  ExecutionArtifactVersionRepository \
  ExecutionAuditEventRepository \
  ExecutionGateChatMessageRepository \
  ExecutionGateInstanceRepository \
  ExecutionNodeExecutionRepository \
  ExecutionRunRepository \
  CodingAgentPort \
  NodeExecutorPort; do
  move_file "$EX" "${repo}.java" "$EX/port/out" "$EX_PKG" "${EX_PKG}.port.out"
done

# ─────────────────────────────────────────────
# result/ — rename dto/
# ─────────────────────────────────────────────
echo "==> [execution] Renaming dto/ -> result/..."
for f in "$EX/dto/"*.java; do
  filename=$(basename "$f")
  mv "$f" "$EX/result/$filename"
  sed -i '' "s|^package ${EX_PKG}\.dto;|package ${EX_PKG}.result;|" "$EX/result/$filename"
  echo "    $filename"
done

# ─────────────────────────────────────────────
# exception/
# ─────────────────────────────────────────────
echo "==> [execution] Moving CodingAgentException to exception/..."
move_file "$EX" "CodingAgentException.java" "$EX/exception" "$EX_PKG" "${EX_PKG}.exception"

# ─────────────────────────────────────────────
# Global sed — AFTER all moves
# ─────────────────────────────────────────────
echo "==> Global import replacement..."
find "$BASE" -name "*.java" | while read f; do
  sed -i '' \
    -e "s|import ${EX_PKG}\.ExecutionCommandUseCase;|import ${EX_PKG}.port.in.ExecutionCommandUseCase;|g" \
    -e "s|import ${EX_PKG}\.ExecutionQueryUseCase;|import ${EX_PKG}.port.in.ExecutionQueryUseCase;|g" \
    -e "s|import ${EX_PKG}\.approve\.ExecutionApproveUseCase;|import ${EX_PKG}.port.in.ExecutionApproveUseCase;|g" \
    -e "s|import ${EX_PKG}\.audit\.ExecutionAuditUseCase;|import ${EX_PKG}.port.in.ExecutionAuditUseCase;|g" \
    -e "s|import ${EX_PKG}\.cancel\.ExecutionCancelUseCase;|import ${EX_PKG}.port.in.ExecutionCancelUseCase;|g" \
    -e "s|import ${EX_PKG}\.find\.ExecutionFindUseCase;|import ${EX_PKG}.port.in.ExecutionFindUseCase;|g" \
    -e "s|import ${EX_PKG}\.input\.ExecutionInputUseCase;|import ${EX_PKG}.port.in.ExecutionInputUseCase;|g" \
    -e "s|import ${EX_PKG}\.list\.ExecutionListUseCase;|import ${EX_PKG}.port.in.ExecutionListUseCase;|g" \
    -e "s|import ${EX_PKG}\.rework\.ExecutionReworkUseCase;|import ${EX_PKG}.port.in.ExecutionReworkUseCase;|g" \
    -e "s|import ${EX_PKG}\.start\.ExecutionStartUseCase;|import ${EX_PKG}.port.in.ExecutionStartUseCase;|g" \
    -e "s|import ${EX_PKG}\.ExecutionArtifactVersionRepository;|import ${EX_PKG}.port.out.ExecutionArtifactVersionRepository;|g" \
    -e "s|import ${EX_PKG}\.ExecutionAuditEventRepository;|import ${EX_PKG}.port.out.ExecutionAuditEventRepository;|g" \
    -e "s|import ${EX_PKG}\.ExecutionGateChatMessageRepository;|import ${EX_PKG}.port.out.ExecutionGateChatMessageRepository;|g" \
    -e "s|import ${EX_PKG}\.ExecutionGateInstanceRepository;|import ${EX_PKG}.port.out.ExecutionGateInstanceRepository;|g" \
    -e "s|import ${EX_PKG}\.ExecutionNodeExecutionRepository;|import ${EX_PKG}.port.out.ExecutionNodeExecutionRepository;|g" \
    -e "s|import ${EX_PKG}\.ExecutionRunRepository;|import ${EX_PKG}.port.out.ExecutionRunRepository;|g" \
    -e "s|import ${EX_PKG}\.CodingAgentPort;|import ${EX_PKG}.port.out.CodingAgentPort;|g" \
    -e "s|import ${EX_PKG}\.NodeExecutorPort;|import ${EX_PKG}.port.out.NodeExecutorPort;|g" \
    -e "s|import ${EX_PKG}\.dto\.\*;|import ${EX_PKG}.result.*;|g" \
    -e "s|import ${EX_PKG}\.dto\.|import ${EX_PKG}.result.|g" \
    -e "s|import ${EX_PKG}\.CodingAgentException;|import ${EX_PKG}.exception.CodingAgentException;|g" \
    "$f"
done
echo "    done"

# ─────────────────────────────────────────────
# Add imports — same-package access broken for root files
# ─────────────────────────────────────────────
echo "==> Adding imports to RuntimeStepTxService (repositories moved to port/out)..."
add_imports "$EX/RuntimeStepTxService.java" "$EX_PKG" \
  "import ${EX_PKG}.port.out.ExecutionRunRepository;\nimport ${EX_PKG}.port.out.ExecutionNodeExecutionRepository;\nimport ${EX_PKG}.port.out.ExecutionGateInstanceRepository;\nimport ${EX_PKG}.port.out.ExecutionArtifactVersionRepository;\nimport ${EX_PKG}.port.out.ExecutionAuditEventRepository;"

echo "==> Adding imports to RuntimeRecoveryInitializer (use case moved to port/in)..."
add_imports "$EX/RuntimeRecoveryInitializer.java" "$EX_PKG" \
  "import ${EX_PKG}.port.in.ExecutionCommandUseCase;"

echo "==> All done. Compiling..."
cd /Users/nick/IdeaProjects/human-guided-development/backend
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home ./gradlew compileJava compileTestJava 2>&1 | grep -E "(error:|cannot find|BUILD)" | head -40
