#!/bin/bash
set -e

BASE="/Users/nick/IdeaProjects/human-guided-development/backend/src"
ALL_JAVA=$(find "$BASE" -name "*.java")

# ─────────────────────────────────────────────
# HELPER
# ─────────────────────────────────────────────
move_file() {
  local from_dir=$1 file=$2 subdir=$3 old_pkg=$4 new_pkg=$5
  mv "$from_dir/$file" "$from_dir/$subdir/$file"
  sed -i '' "s|^package ${old_pkg};|package ${new_pkg};|" "$from_dir/$subdir/$file"
  echo "    $file -> $subdir/"
}

add_imports_after_package() {
  local file=$1 pkg=$2 imports=$3
  sed -i '' "s|^package ${pkg};$|package ${pkg};\n\n${imports}|" "$file"
}

# ─────────────────────────────────────────────
# catalog.rule
# ─────────────────────────────────────────────
RULE="$BASE/main/java/ru/hgd/sdlc/application/catalog/rule"
RULE_PKG="ru.hgd.sdlc.application.catalog.rule"

echo "==> [catalog.rule] Creating directories..."
mkdir -p "$RULE/port/in" "$RULE/port/out" "$RULE/command" "$RULE/query" "$RULE/result"

echo "==> [catalog.rule] Moving files..."
move_file "$RULE" "RuleCommandUseCase.java"          "port/in"  "$RULE_PKG" "${RULE_PKG}.port.in"
move_file "$RULE" "RuleQueryUseCase.java"            "port/in"  "$RULE_PKG" "${RULE_PKG}.port.in"
move_file "$RULE" "RuleTemplateQueryUseCase.java"    "port/in"  "$RULE_PKG" "${RULE_PKG}.port.in"
move_file "$RULE" "RuleRepository.java"              "port/out" "$RULE_PKG" "${RULE_PKG}.port.out"
move_file "$RULE" "SaveRuleCommand.java"             "command"  "$RULE_PKG" "${RULE_PKG}.command"
move_file "$RULE" "DeleteRuleDraftCommand.java"      "command"  "$RULE_PKG" "${RULE_PKG}.command"
move_file "$RULE" "RequestRuleDeprecationCommand.java" "command" "$RULE_PKG" "${RULE_PKG}.command"
move_file "$RULE" "RuleCatalogQuery.java"            "query"    "$RULE_PKG" "${RULE_PKG}.query"
move_file "$RULE" "RuleResult.java"                  "result"   "$RULE_PKG" "${RULE_PKG}.result"
move_file "$RULE" "RuleSummaryResult.java"           "result"   "$RULE_PKG" "${RULE_PKG}.result"
move_file "$RULE" "RuleCatalogPageResult.java"       "result"   "$RULE_PKG" "${RULE_PKG}.result"

echo "==> [catalog.rule] Updating imports globally..."
for f in $ALL_JAVA; do
  sed -i '' \
    -e "s|import ${RULE_PKG}\.RuleCommandUseCase;|import ${RULE_PKG}.port.in.RuleCommandUseCase;|g" \
    -e "s|import ${RULE_PKG}\.RuleQueryUseCase;|import ${RULE_PKG}.port.in.RuleQueryUseCase;|g" \
    -e "s|import ${RULE_PKG}\.RuleTemplateQueryUseCase;|import ${RULE_PKG}.port.in.RuleTemplateQueryUseCase;|g" \
    -e "s|import ${RULE_PKG}\.RuleRepository;|import ${RULE_PKG}.port.out.RuleRepository;|g" \
    -e "s|import ${RULE_PKG}\.SaveRuleCommand;|import ${RULE_PKG}.command.SaveRuleCommand;|g" \
    -e "s|import ${RULE_PKG}\.DeleteRuleDraftCommand;|import ${RULE_PKG}.command.DeleteRuleDraftCommand;|g" \
    -e "s|import ${RULE_PKG}\.RequestRuleDeprecationCommand;|import ${RULE_PKG}.command.RequestRuleDeprecationCommand;|g" \
    -e "s|import ${RULE_PKG}\.RuleCatalogQuery;|import ${RULE_PKG}.query.RuleCatalogQuery;|g" \
    -e "s|import ${RULE_PKG}\.RuleResult;|import ${RULE_PKG}.result.RuleResult;|g" \
    -e "s|import ${RULE_PKG}\.RuleSummaryResult;|import ${RULE_PKG}.result.RuleSummaryResult;|g" \
    -e "s|import ${RULE_PKG}\.RuleCatalogPageResult;|import ${RULE_PKG}.result.RuleCatalogPageResult;|g" \
    "$f"
done

echo "==> [catalog.rule] Adding imports to use case interfaces..."
add_imports_after_package "$RULE/port/in/RuleCommandUseCase.java" "${RULE_PKG}.port.in" \
  "import ${RULE_PKG}.command.DeleteRuleDraftCommand;\nimport ${RULE_PKG}.command.RequestRuleDeprecationCommand;\nimport ${RULE_PKG}.command.SaveRuleCommand;\nimport ${RULE_PKG}.result.RuleResult;"

add_imports_after_package "$RULE/port/in/RuleQueryUseCase.java" "${RULE_PKG}.port.in" \
  "import ${RULE_PKG}.query.RuleCatalogQuery;\nimport ${RULE_PKG}.result.RuleCatalogPageResult;\nimport ${RULE_PKG}.result.RuleResult;\nimport ${RULE_PKG}.result.RuleSummaryResult;"

# RuleTemplateQueryUseCase references RuleTemplateService.RuleTemplate (stays in root)
add_imports_after_package "$RULE/port/in/RuleTemplateQueryUseCase.java" "${RULE_PKG}.port.in" \
  "import ${RULE_PKG}.RuleTemplateService;"

echo "==> [catalog.rule] Adding imports to RuleService..."
add_imports_after_package "$RULE/RuleService.java" "$RULE_PKG" \
  "import ${RULE_PKG}.port.in.RuleCommandUseCase;\nimport ${RULE_PKG}.port.in.RuleQueryUseCase;\nimport ${RULE_PKG}.port.out.RuleRepository;\nimport ${RULE_PKG}.command.DeleteRuleDraftCommand;\nimport ${RULE_PKG}.command.RequestRuleDeprecationCommand;\nimport ${RULE_PKG}.command.SaveRuleCommand;\nimport ${RULE_PKG}.query.RuleCatalogQuery;\nimport ${RULE_PKG}.result.RuleCatalogPageResult;\nimport ${RULE_PKG}.result.RuleResult;\nimport ${RULE_PKG}.result.RuleSummaryResult;"

echo "==> [catalog.rule] Adding imports to RuleTemplateService..."
add_imports_after_package "$RULE/RuleTemplateService.java" "$RULE_PKG" \
  "import ${RULE_PKG}.port.in.RuleTemplateQueryUseCase;"

# ─────────────────────────────────────────────
# catalog.skill
# ─────────────────────────────────────────────
SKILL="$BASE/main/java/ru/hgd/sdlc/application/catalog/skill"
SKILL_PKG="ru.hgd.sdlc.application.catalog.skill"

echo "==> [catalog.skill] Creating directories..."
mkdir -p "$SKILL/port/in" "$SKILL/port/out" "$SKILL/command" "$SKILL/query" "$SKILL/result"

echo "==> [catalog.skill] Moving files..."
move_file "$SKILL" "SkillCommandUseCase.java"           "port/in"  "$SKILL_PKG" "${SKILL_PKG}.port.in"
move_file "$SKILL" "SkillQueryUseCase.java"             "port/in"  "$SKILL_PKG" "${SKILL_PKG}.port.in"
move_file "$SKILL" "SkillTemplateQueryUseCase.java"     "port/in"  "$SKILL_PKG" "${SKILL_PKG}.port.in"
move_file "$SKILL" "SkillRepository.java"               "port/out" "$SKILL_PKG" "${SKILL_PKG}.port.out"
move_file "$SKILL" "SaveSkillCommand.java"              "command"  "$SKILL_PKG" "${SKILL_PKG}.command"
move_file "$SKILL" "DeleteSkillDraftCommand.java"       "command"  "$SKILL_PKG" "${SKILL_PKG}.command"
move_file "$SKILL" "ApproveSkillPublicationCommand.java" "command" "$SKILL_PKG" "${SKILL_PKG}.command"
move_file "$SKILL" "RejectSkillPublicationCommand.java"  "command" "$SKILL_PKG" "${SKILL_PKG}.command"
move_file "$SKILL" "RequestSkillDeprecationCommand.java" "command" "$SKILL_PKG" "${SKILL_PKG}.command"
move_file "$SKILL" "SkillCatalogQuery.java"             "query"    "$SKILL_PKG" "${SKILL_PKG}.query"
move_file "$SKILL" "ListPendingPublicationQuery.java"   "query"    "$SKILL_PKG" "${SKILL_PKG}.query"
move_file "$SKILL" "SkillResult.java"                   "result"   "$SKILL_PKG" "${SKILL_PKG}.result"
move_file "$SKILL" "SkillSummaryResult.java"            "result"   "$SKILL_PKG" "${SKILL_PKG}.result"
move_file "$SKILL" "SkillCatalogPageResult.java"        "result"   "$SKILL_PKG" "${SKILL_PKG}.result"
move_file "$SKILL" "SkillFileResult.java"               "result"   "$SKILL_PKG" "${SKILL_PKG}.result"
move_file "$SKILL" "SkillFileContentResult.java"        "result"   "$SKILL_PKG" "${SKILL_PKG}.result"
move_file "$SKILL" "SkillFilePayload.java"              "result"   "$SKILL_PKG" "${SKILL_PKG}.result"

echo "==> [catalog.skill] Updating imports globally..."
for f in $ALL_JAVA; do
  sed -i '' \
    -e "s|import ${SKILL_PKG}\.SkillCommandUseCase;|import ${SKILL_PKG}.port.in.SkillCommandUseCase;|g" \
    -e "s|import ${SKILL_PKG}\.SkillQueryUseCase;|import ${SKILL_PKG}.port.in.SkillQueryUseCase;|g" \
    -e "s|import ${SKILL_PKG}\.SkillTemplateQueryUseCase;|import ${SKILL_PKG}.port.in.SkillTemplateQueryUseCase;|g" \
    -e "s|import ${SKILL_PKG}\.SkillRepository;|import ${SKILL_PKG}.port.out.SkillRepository;|g" \
    -e "s|import ${SKILL_PKG}\.SaveSkillCommand;|import ${SKILL_PKG}.command.SaveSkillCommand;|g" \
    -e "s|import ${SKILL_PKG}\.DeleteSkillDraftCommand;|import ${SKILL_PKG}.command.DeleteSkillDraftCommand;|g" \
    -e "s|import ${SKILL_PKG}\.ApproveSkillPublicationCommand;|import ${SKILL_PKG}.command.ApproveSkillPublicationCommand;|g" \
    -e "s|import ${SKILL_PKG}\.RejectSkillPublicationCommand;|import ${SKILL_PKG}.command.RejectSkillPublicationCommand;|g" \
    -e "s|import ${SKILL_PKG}\.RequestSkillDeprecationCommand;|import ${SKILL_PKG}.command.RequestSkillDeprecationCommand;|g" \
    -e "s|import ${SKILL_PKG}\.SkillCatalogQuery;|import ${SKILL_PKG}.query.SkillCatalogQuery;|g" \
    -e "s|import ${SKILL_PKG}\.ListPendingPublicationQuery;|import ${SKILL_PKG}.query.ListPendingPublicationQuery;|g" \
    -e "s|import ${SKILL_PKG}\.SkillResult;|import ${SKILL_PKG}.result.SkillResult;|g" \
    -e "s|import ${SKILL_PKG}\.SkillSummaryResult;|import ${SKILL_PKG}.result.SkillSummaryResult;|g" \
    -e "s|import ${SKILL_PKG}\.SkillCatalogPageResult;|import ${SKILL_PKG}.result.SkillCatalogPageResult;|g" \
    -e "s|import ${SKILL_PKG}\.SkillFileResult;|import ${SKILL_PKG}.result.SkillFileResult;|g" \
    -e "s|import ${SKILL_PKG}\.SkillFileContentResult;|import ${SKILL_PKG}.result.SkillFileContentResult;|g" \
    -e "s|import ${SKILL_PKG}\.SkillFilePayload;|import ${SKILL_PKG}.result.SkillFilePayload;|g" \
    "$f"
done

echo "==> [catalog.skill] Adding imports to use case interfaces..."
add_imports_after_package "$SKILL/port/in/SkillCommandUseCase.java" "${SKILL_PKG}.port.in" \
  "import ${SKILL_PKG}.command.ApproveSkillPublicationCommand;\nimport ${SKILL_PKG}.command.DeleteSkillDraftCommand;\nimport ${SKILL_PKG}.command.RejectSkillPublicationCommand;\nimport ${SKILL_PKG}.command.RequestSkillDeprecationCommand;\nimport ${SKILL_PKG}.command.SaveSkillCommand;\nimport ${SKILL_PKG}.result.SkillResult;"

add_imports_after_package "$SKILL/port/in/SkillQueryUseCase.java" "${SKILL_PKG}.port.in" \
  "import ${SKILL_PKG}.query.ListPendingPublicationQuery;\nimport ${SKILL_PKG}.query.SkillCatalogQuery;\nimport ${SKILL_PKG}.result.SkillCatalogPageResult;\nimport ${SKILL_PKG}.result.SkillFileContentResult;\nimport ${SKILL_PKG}.result.SkillFileResult;\nimport ${SKILL_PKG}.result.SkillResult;\nimport ${SKILL_PKG}.result.SkillSummaryResult;"

# SkillTemplateQueryUseCase references SkillTemplateService.SkillTemplate (stays in root)
add_imports_after_package "$SKILL/port/in/SkillTemplateQueryUseCase.java" "${SKILL_PKG}.port.in" \
  "import ${SKILL_PKG}.SkillTemplateService;"

echo "==> [catalog.skill] Adding imports to SkillService..."
add_imports_after_package "$SKILL/SkillService.java" "$SKILL_PKG" \
  "import ${SKILL_PKG}.port.in.SkillCommandUseCase;\nimport ${SKILL_PKG}.port.in.SkillQueryUseCase;\nimport ${SKILL_PKG}.port.out.SkillRepository;\nimport ${SKILL_PKG}.command.ApproveSkillPublicationCommand;\nimport ${SKILL_PKG}.command.DeleteSkillDraftCommand;\nimport ${SKILL_PKG}.command.RejectSkillPublicationCommand;\nimport ${SKILL_PKG}.command.RequestSkillDeprecationCommand;\nimport ${SKILL_PKG}.command.SaveSkillCommand;\nimport ${SKILL_PKG}.query.ListPendingPublicationQuery;\nimport ${SKILL_PKG}.query.SkillCatalogQuery;\nimport ${SKILL_PKG}.result.SkillCatalogPageResult;\nimport ${SKILL_PKG}.result.SkillFileContentResult;\nimport ${SKILL_PKG}.result.SkillFileResult;\nimport ${SKILL_PKG}.result.SkillResult;\nimport ${SKILL_PKG}.result.SkillSummaryResult;"

echo "==> [catalog.skill] Adding imports to SkillTemplateService..."
add_imports_after_package "$SKILL/SkillTemplateService.java" "$SKILL_PKG" \
  "import ${SKILL_PKG}.port.in.SkillTemplateQueryUseCase;"

echo "==> [catalog.skill] Adding imports to SkillPackageService..."
add_imports_after_package "$SKILL/SkillPackageService.java" "$SKILL_PKG" \
  "import ${SKILL_PKG}.result.SkillFilePayload;"

echo "==> Done. Run: JAVA_HOME=.../temurin-21 ./gradlew compileJava"
