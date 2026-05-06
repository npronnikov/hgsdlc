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
# publication
# ─────────────────────────────────────────────
PUB="$BASE/main/java/ru/hgd/sdlc/application/publication"
PUB_PKG="ru.hgd.sdlc.application.publication"
echo "==> [publication] Moving..."
mkdir -p "$PUB/port/in" "$PUB/port/out"
move_file "$PUB" "PublicationCommandUseCase.java" "port/in"  "$PUB_PKG" "${PUB_PKG}.port.in"
move_file "$PUB" "PublicationQueryUseCase.java"   "port/in"  "$PUB_PKG" "${PUB_PKG}.port.in"
move_file "$PUB" "PublicationRepository.java"     "port/out" "$PUB_PKG" "${PUB_PKG}.port.out"

# ─────────────────────────────────────────────
# settings
# ─────────────────────────────────────────────
SET="$BASE/main/java/ru/hgd/sdlc/application/settings"
SET_PKG="ru.hgd.sdlc.application.settings"
echo "==> [settings] Moving..."
mkdir -p "$SET/port/in" "$SET/port/out" "$SET/command" "$SET/query" "$SET/result"
move_file "$SET" "SettingsCommandUseCase.java"        "port/in"  "$SET_PKG" "${SET_PKG}.port.in"
move_file "$SET" "SettingsQueryUseCase.java"          "port/in"  "$SET_PKG" "${SET_PKG}.port.in"
move_file "$SET" "CatalogRepairUseCase.java"          "port/in"  "$SET_PKG" "${SET_PKG}.port.in"
move_file "$SET" "SettingsRepository.java"            "port/out" "$SET_PKG" "${SET_PKG}.port.out"
move_file "$SET" "UpdateRuntimeSettingsCommand.java"  "command"  "$SET_PKG" "${SET_PKG}.command"
move_file "$SET" "UpdateCatalogSettingsCommand.java"  "command"  "$SET_PKG" "${SET_PKG}.command"
move_file "$SET" "RepairCatalogCommand.java"          "command"  "$SET_PKG" "${SET_PKG}.command"
move_file "$SET" "GetRuntimeSettingsQuery.java"       "query"    "$SET_PKG" "${SET_PKG}.query"
move_file "$SET" "GetRuntimeAgentCommandQuery.java"   "query"    "$SET_PKG" "${SET_PKG}.query"
move_file "$SET" "ListPublishModesQuery.java"         "query"    "$SET_PKG" "${SET_PKG}.query"
move_file "$SET" "ParsedMetadata.java"                "result"   "$SET_PKG" "${SET_PKG}.result"
move_file "$SET" "ParsedSkillPackageFile.java"        "result"   "$SET_PKG" "${SET_PKG}.result"
move_file "$SET" "UpsertOutcome.java"                 "result"   "$SET_PKG" "${SET_PKG}.result"

# ─────────────────────────────────────────────
# workflow
# ─────────────────────────────────────────────
WF="$BASE/main/java/ru/hgd/sdlc/application/workflow"
WF_PKG="ru.hgd.sdlc.application.workflow"
echo "==> [workflow] Moving..."
mkdir -p "$WF/port/in" "$WF/port/out" "$WF/command" "$WF/query" "$WF/result"
move_file "$WF" "FlowCommandUseCase.java"           "port/in"  "$WF_PKG" "${WF_PKG}.port.in"
move_file "$WF" "FlowQueryUseCase.java"             "port/in"  "$WF_PKG" "${WF_PKG}.port.in"
move_file "$WF" "WorkflowRepository.java"           "port/out" "$WF_PKG" "${WF_PKG}.port.out"
move_file "$WF" "SaveFlowCommand.java"              "command"  "$WF_PKG" "${WF_PKG}.command"
move_file "$WF" "DeleteFlowDraftCommand.java"       "command"  "$WF_PKG" "${WF_PKG}.command"
move_file "$WF" "RequestFlowDeprecationCommand.java" "command" "$WF_PKG" "${WF_PKG}.command"
move_file "$WF" "FlowCatalogQuery.java"             "query"    "$WF_PKG" "${WF_PKG}.query"
move_file "$WF" "FlowCatalogPage.java"              "result"   "$WF_PKG" "${WF_PKG}.result"
move_file "$WF" "FlowModel.java"                    "result"   "$WF_PKG" "${WF_PKG}.result"
move_file "$WF" "NodeModel.java"                    "result"   "$WF_PKG" "${WF_PKG}.result"
move_file "$WF" "PathRequirement.java"              "result"   "$WF_PKG" "${WF_PKG}.result"
move_file "$WF" "ExecutionContextEntry.java"        "result"   "$WF_PKG" "${WF_PKG}.result"

# ─────────────────────────────────────────────
# Global sed — ПОСЛЕ всех перемещений
# ─────────────────────────────────────────────
echo "==> Global import replacement..."
find "$BASE" -name "*.java" | while read f; do
  sed -i '' \
    -e "s|import ${PUB_PKG}\.PublicationCommandUseCase;|import ${PUB_PKG}.port.in.PublicationCommandUseCase;|g" \
    -e "s|import ${PUB_PKG}\.PublicationQueryUseCase;|import ${PUB_PKG}.port.in.PublicationQueryUseCase;|g" \
    -e "s|import ${PUB_PKG}\.PublicationRepository;|import ${PUB_PKG}.port.out.PublicationRepository;|g" \
    -e "s|import ${SET_PKG}\.SettingsCommandUseCase;|import ${SET_PKG}.port.in.SettingsCommandUseCase;|g" \
    -e "s|import ${SET_PKG}\.SettingsQueryUseCase;|import ${SET_PKG}.port.in.SettingsQueryUseCase;|g" \
    -e "s|import ${SET_PKG}\.CatalogRepairUseCase;|import ${SET_PKG}.port.in.CatalogRepairUseCase;|g" \
    -e "s|import ${SET_PKG}\.SettingsRepository;|import ${SET_PKG}.port.out.SettingsRepository;|g" \
    -e "s|import ${SET_PKG}\.UpdateRuntimeSettingsCommand;|import ${SET_PKG}.command.UpdateRuntimeSettingsCommand;|g" \
    -e "s|import ${SET_PKG}\.UpdateCatalogSettingsCommand;|import ${SET_PKG}.command.UpdateCatalogSettingsCommand;|g" \
    -e "s|import ${SET_PKG}\.RepairCatalogCommand;|import ${SET_PKG}.command.RepairCatalogCommand;|g" \
    -e "s|import ${SET_PKG}\.GetRuntimeSettingsQuery;|import ${SET_PKG}.query.GetRuntimeSettingsQuery;|g" \
    -e "s|import ${SET_PKG}\.GetRuntimeAgentCommandQuery;|import ${SET_PKG}.query.GetRuntimeAgentCommandQuery;|g" \
    -e "s|import ${SET_PKG}\.ListPublishModesQuery;|import ${SET_PKG}.query.ListPublishModesQuery;|g" \
    -e "s|import ${SET_PKG}\.ParsedMetadata;|import ${SET_PKG}.result.ParsedMetadata;|g" \
    -e "s|import ${SET_PKG}\.ParsedSkillPackageFile;|import ${SET_PKG}.result.ParsedSkillPackageFile;|g" \
    -e "s|import ${SET_PKG}\.UpsertOutcome;|import ${SET_PKG}.result.UpsertOutcome;|g" \
    -e "s|import ${WF_PKG}\.FlowCommandUseCase;|import ${WF_PKG}.port.in.FlowCommandUseCase;|g" \
    -e "s|import ${WF_PKG}\.FlowQueryUseCase;|import ${WF_PKG}.port.in.FlowQueryUseCase;|g" \
    -e "s|import ${WF_PKG}\.WorkflowRepository;|import ${WF_PKG}.port.out.WorkflowRepository;|g" \
    -e "s|import ${WF_PKG}\.SaveFlowCommand;|import ${WF_PKG}.command.SaveFlowCommand;|g" \
    -e "s|import ${WF_PKG}\.DeleteFlowDraftCommand;|import ${WF_PKG}.command.DeleteFlowDraftCommand;|g" \
    -e "s|import ${WF_PKG}\.RequestFlowDeprecationCommand;|import ${WF_PKG}.command.RequestFlowDeprecationCommand;|g" \
    -e "s|import ${WF_PKG}\.FlowCatalogQuery;|import ${WF_PKG}.query.FlowCatalogQuery;|g" \
    -e "s|import ${WF_PKG}\.FlowCatalogPage;|import ${WF_PKG}.result.FlowCatalogPage;|g" \
    -e "s|import ${WF_PKG}\.FlowModel;|import ${WF_PKG}.result.FlowModel;|g" \
    -e "s|import ${WF_PKG}\.NodeModel;|import ${WF_PKG}.result.NodeModel;|g" \
    -e "s|import ${WF_PKG}\.PathRequirement;|import ${WF_PKG}.result.PathRequirement;|g" \
    -e "s|import ${WF_PKG}\.ExecutionContextEntry;|import ${WF_PKG}.result.ExecutionContextEntry;|g" \
    "$f"
done
echo "    done"

# ─────────────────────────────────────────────
# Add imports — publication use cases (no same-pkg types)
# Add imports — publication services
# ─────────────────────────────────────────────
echo "==> [publication] Adding imports to services..."
add_imports "$PUB/PublicationService.java" "$PUB_PKG" \
  "import ${PUB_PKG}.port.in.PublicationCommandUseCase;\nimport ${PUB_PKG}.port.in.PublicationQueryUseCase;\nimport ${PUB_PKG}.port.out.PublicationRepository;"

add_imports "$PUB/PublicationPrPollService.java" "$PUB_PKG" \
  "import ${PUB_PKG}.port.out.PublicationRepository;"

# ─────────────────────────────────────────────
# Add imports — settings use case interfaces
# ─────────────────────────────────────────────
echo "==> [settings] Adding imports to use case interfaces..."

# SettingsCommandUseCase → SettingsService (inner type) + commands
add_imports "$SET/port/in/SettingsCommandUseCase.java" "${SET_PKG}.port.in" \
  "import ${SET_PKG}.SettingsService;\nimport ${SET_PKG}.command.UpdateCatalogSettingsCommand;\nimport ${SET_PKG}.command.UpdateRuntimeSettingsCommand;"

# SettingsQueryUseCase → SettingsService (inner types) + queries
add_imports "$SET/port/in/SettingsQueryUseCase.java" "${SET_PKG}.port.in" \
  "import ${SET_PKG}.SettingsService;\nimport ${SET_PKG}.query.GetRuntimeAgentCommandQuery;\nimport ${SET_PKG}.query.GetRuntimeSettingsQuery;\nimport ${SET_PKG}.query.ListPublishModesQuery;"

# CatalogRepairUseCase → CatalogService (inner type) + command
add_imports "$SET/port/in/CatalogRepairUseCase.java" "${SET_PKG}.port.in" \
  "import ${SET_PKG}.CatalogService;\nimport ${SET_PKG}.command.RepairCatalogCommand;"

echo "==> [settings] Adding imports to services..."
add_imports "$SET/SettingsService.java" "$SET_PKG" \
  "import ${SET_PKG}.port.in.SettingsCommandUseCase;\nimport ${SET_PKG}.port.in.SettingsQueryUseCase;\nimport ${SET_PKG}.port.out.SettingsRepository;\nimport ${SET_PKG}.command.UpdateCatalogSettingsCommand;\nimport ${SET_PKG}.command.UpdateRuntimeSettingsCommand;\nimport ${SET_PKG}.query.GetRuntimeAgentCommandQuery;\nimport ${SET_PKG}.query.GetRuntimeSettingsQuery;\nimport ${SET_PKG}.query.ListPublishModesQuery;"

add_imports "$SET/CatalogService.java" "$SET_PKG" \
  "import ${SET_PKG}.port.in.CatalogRepairUseCase;\nimport ${SET_PKG}.port.out.SettingsRepository;\nimport ${SET_PKG}.command.RepairCatalogCommand;\nimport ${SET_PKG}.result.ParsedMetadata;\nimport ${SET_PKG}.result.ParsedSkillPackageFile;\nimport ${SET_PKG}.result.UpsertOutcome;"

add_imports "$SET/CatalogUpsertService.java" "$SET_PKG" \
  "import ${SET_PKG}.result.ParsedMetadata;\nimport ${SET_PKG}.result.ParsedSkillPackageFile;\nimport ${SET_PKG}.result.UpsertOutcome;"

add_imports "$SET/CatalogSettingsSeedInitializer.java" "$SET_PKG" \
  "import ${SET_PKG}.port.out.SettingsRepository;"

# ─────────────────────────────────────────────
# Add imports — workflow use case interfaces + services
# ─────────────────────────────────────────────
echo "==> [workflow] Adding imports to use case interfaces..."

add_imports "$WF/port/in/FlowCommandUseCase.java" "${WF_PKG}.port.in" \
  "import ${WF_PKG}.command.DeleteFlowDraftCommand;\nimport ${WF_PKG}.command.RequestFlowDeprecationCommand;\nimport ${WF_PKG}.command.SaveFlowCommand;"

add_imports "$WF/port/in/FlowQueryUseCase.java" "${WF_PKG}.port.in" \
  "import ${WF_PKG}.query.FlowCatalogQuery;\nimport ${WF_PKG}.result.FlowCatalogPage;"

echo "==> [workflow] Adding imports to FlowService..."
add_imports "$WF/FlowService.java" "$WF_PKG" \
  "import ${WF_PKG}.port.in.FlowCommandUseCase;\nimport ${WF_PKG}.port.in.FlowQueryUseCase;\nimport ${WF_PKG}.port.out.WorkflowRepository;\nimport ${WF_PKG}.command.DeleteFlowDraftCommand;\nimport ${WF_PKG}.command.RequestFlowDeprecationCommand;\nimport ${WF_PKG}.command.SaveFlowCommand;\nimport ${WF_PKG}.query.FlowCatalogQuery;\nimport ${WF_PKG}.result.FlowCatalogPage;"

echo "==> All done. Compiling..."
cd /Users/nick/IdeaProjects/human-guided-development/backend
JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home ./gradlew compileJava compileTestJava 2>&1 | grep -E "(error:|cannot find|BUILD)" | head -30
