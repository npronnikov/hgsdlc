#!/bin/bash
set -e

BASE="/Users/nick/IdeaProjects/human-guided-development/backend/src"
APP="$BASE/main/java/ru/hgd/sdlc/application/project"
TEST="$BASE/test/java/ru/hgd/sdlc/application/project"

echo "==> Creating new directories..."
mkdir -p "$APP/port/in"
mkdir -p "$APP/port/out"
mkdir -p "$APP/command"
mkdir -p "$APP/query"
mkdir -p "$APP/result"

echo "==> Moving files and updating package declarations..."

move_file() {
  local file=$1
  local subdir=$2
  local new_pkg=$3
  mv "$APP/$file" "$APP/$subdir/$file"
  sed -i '' "s|^package ru\.hgd\.sdlc\.application\.project;|package $new_pkg;|" "$APP/$subdir/$file"
  echo "    moved: $file -> $subdir/"
}

move_file "ProjectCommandUseCase.java"  "port/in"  "ru.hgd.sdlc.application.project.port.in"
move_file "ProjectQueryUseCase.java"    "port/in"  "ru.hgd.sdlc.application.project.port.in"
move_file "ProjectRepository.java"     "port/out" "ru.hgd.sdlc.application.project.port.out"
move_file "CreateProjectCommand.java"  "command"  "ru.hgd.sdlc.application.project.command"
move_file "UpdateProjectCommand.java"  "command"  "ru.hgd.sdlc.application.project.command"
move_file "DeleteProjectCommand.java"  "command"  "ru.hgd.sdlc.application.project.command"
move_file "ArchiveProjectCommand.java" "command"  "ru.hgd.sdlc.application.project.command"
move_file "GetProjectQuery.java"       "query"    "ru.hgd.sdlc.application.project.query"
move_file "ListProjectsQuery.java"     "query"    "ru.hgd.sdlc.application.project.query"
move_file "ProjectResult.java"         "result"   "ru.hgd.sdlc.application.project.result"
move_file "ProjectSummaryResult.java"  "result"   "ru.hgd.sdlc.application.project.result"

echo "==> Updating imports across all Java files..."

ALL_JAVA=$(find "$BASE" -name "*.java")

for f in $ALL_JAVA; do
  sed -i '' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ProjectCommandUseCase;|import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ProjectQueryUseCase;|import ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ProjectRepository;|import ru.hgd.sdlc.application.project.port.out.ProjectRepository;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.CreateProjectCommand;|import ru.hgd.sdlc.application.project.command.CreateProjectCommand;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.UpdateProjectCommand;|import ru.hgd.sdlc.application.project.command.UpdateProjectCommand;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.DeleteProjectCommand;|import ru.hgd.sdlc.application.project.command.DeleteProjectCommand;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ArchiveProjectCommand;|import ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.GetProjectQuery;|import ru.hgd.sdlc.application.project.query.GetProjectQuery;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ListProjectsQuery;|import ru.hgd.sdlc.application.project.query.ListProjectsQuery;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ProjectResult;|import ru.hgd.sdlc.application.project.result.ProjectResult;|g' \
    -e 's|import ru\.hgd\.sdlc\.application\.project\.ProjectSummaryResult;|import ru.hgd.sdlc.application.project.result.ProjectSummaryResult;|g' \
    "$f"
done

echo "==> Adding missing imports to ProjectService (same-package classes moved to subpackages)..."

SERVICE="$APP/ProjectService.java"

# Insert imports after the last existing import line
IMPORT_BLOCK="import ru.hgd.sdlc.application.project.port.in.ProjectCommandUseCase;\nimport ru.hgd.sdlc.application.project.port.in.ProjectQueryUseCase;\nimport ru.hgd.sdlc.application.project.port.out.ProjectRepository;\nimport ru.hgd.sdlc.application.project.command.ArchiveProjectCommand;\nimport ru.hgd.sdlc.application.project.command.CreateProjectCommand;\nimport ru.hgd.sdlc.application.project.command.DeleteProjectCommand;\nimport ru.hgd.sdlc.application.project.command.UpdateProjectCommand;\nimport ru.hgd.sdlc.application.project.query.GetProjectQuery;\nimport ru.hgd.sdlc.application.project.query.ListProjectsQuery;\nimport ru.hgd.sdlc.application.project.result.ProjectResult;\nimport ru.hgd.sdlc.application.project.result.ProjectSummaryResult;"

# Insert after the line "import ru.hgd.sdlc.domain.project.ProjectStatus;"
sed -i '' "s|import ru\.hgd\.sdlc\.domain\.project\.ProjectStatus;|import ru.hgd.sdlc.domain.project.ProjectStatus;\n$IMPORT_BLOCK|" "$SERVICE"

echo "==> Done! Running build check..."
cd /Users/nick/IdeaProjects/human-guided-development/backend
./gradlew compileJava 2>&1 | tail -30
