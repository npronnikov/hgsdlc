#!/bin/bash
set -e

BASE="/Users/nick/IdeaProjects/human-guided-development/backend/src"
APP="$BASE/main/java/ru/hgd/sdlc/application/benchmark"
OLD_PKG="ru.hgd.sdlc.application.benchmark"

echo "==> Creating directories..."
mkdir -p "$APP/port/in" "$APP/port/out" "$APP/command"

move_file() {
  local file=$1 subdir=$2 new_pkg=$3
  mv "$APP/$file" "$APP/$subdir/$file"
  sed -i '' "s|^package ${OLD_PKG};|package ${new_pkg};|" "$APP/$subdir/$file"
  echo "    $file -> $subdir/"
}

echo "==> Moving files..."
move_file "BenchmarkCommandUseCase.java"      "port/in"  "${OLD_PKG}.port.in"
move_file "BenchmarkQueryUseCase.java"        "port/in"  "${OLD_PKG}.port.in"
move_file "BenchmarkRepository.java"          "port/out" "${OLD_PKG}.port.out"
move_file "CreateBenchmarkCaseCommand.java"   "command"  "${OLD_PKG}.command"
move_file "DeleteBenchmarkCaseCommand.java"   "command"  "${OLD_PKG}.command"
move_file "StartBenchmarkRunCommand.java"     "command"  "${OLD_PKG}.command"
move_file "RerunBenchmarkRunCommand.java"     "command"  "${OLD_PKG}.command"
move_file "SubmitBenchmarkVerdictCommand.java" "command" "${OLD_PKG}.command"

echo "==> Updating imports across all Java files..."
ALL_JAVA=$(find "$BASE" -name "*.java")
for f in $ALL_JAVA; do
  sed -i '' \
    -e "s|import ${OLD_PKG}\.BenchmarkCommandUseCase;|import ${OLD_PKG}.port.in.BenchmarkCommandUseCase;|g" \
    -e "s|import ${OLD_PKG}\.BenchmarkQueryUseCase;|import ${OLD_PKG}.port.in.BenchmarkQueryUseCase;|g" \
    -e "s|import ${OLD_PKG}\.BenchmarkRepository;|import ${OLD_PKG}.port.out.BenchmarkRepository;|g" \
    -e "s|import ${OLD_PKG}\.CreateBenchmarkCaseCommand;|import ${OLD_PKG}.command.CreateBenchmarkCaseCommand;|g" \
    -e "s|import ${OLD_PKG}\.DeleteBenchmarkCaseCommand;|import ${OLD_PKG}.command.DeleteBenchmarkCaseCommand;|g" \
    -e "s|import ${OLD_PKG}\.StartBenchmarkRunCommand;|import ${OLD_PKG}.command.StartBenchmarkRunCommand;|g" \
    -e "s|import ${OLD_PKG}\.RerunBenchmarkRunCommand;|import ${OLD_PKG}.command.RerunBenchmarkRunCommand;|g" \
    -e "s|import ${OLD_PKG}\.SubmitBenchmarkVerdictCommand;|import ${OLD_PKG}.command.SubmitBenchmarkVerdictCommand;|g" \
    "$f"
done

echo "==> Adding imports to BenchmarkCommandUseCase..."
sed -i '' "s|^package ${OLD_PKG}\.port\.in;$|package ${OLD_PKG}.port.in;\n\nimport ${OLD_PKG}.command.CreateBenchmarkCaseCommand;\nimport ${OLD_PKG}.command.DeleteBenchmarkCaseCommand;\nimport ${OLD_PKG}.command.RerunBenchmarkRunCommand;\nimport ${OLD_PKG}.command.StartBenchmarkRunCommand;\nimport ${OLD_PKG}.command.SubmitBenchmarkVerdictCommand;|" \
  "$APP/port/in/BenchmarkCommandUseCase.java"

echo "==> Adding imports to BenchmarkQueryUseCase..."
# BenchmarkDiffService stays in root, so we need an explicit import for its inner type
sed -i '' "s|^package ${OLD_PKG}\.port\.in;$|package ${OLD_PKG}.port.in;\n\nimport ${OLD_PKG}.BenchmarkDiffService;|" \
  "$APP/port/in/BenchmarkQueryUseCase.java"

echo "==> Adding imports to BenchmarkService..."
sed -i '' "s|^import ${OLD_PKG}\.BenchmarkRepository;|import ${OLD_PKG}.port.out.BenchmarkRepository;\nimport ${OLD_PKG}.port.in.BenchmarkCommandUseCase;\nimport ${OLD_PKG}.port.in.BenchmarkQueryUseCase;\nimport ${OLD_PKG}.command.CreateBenchmarkCaseCommand;\nimport ${OLD_PKG}.command.DeleteBenchmarkCaseCommand;\nimport ${OLD_PKG}.command.RerunBenchmarkRunCommand;\nimport ${OLD_PKG}.command.StartBenchmarkRunCommand;\nimport ${OLD_PKG}.command.SubmitBenchmarkVerdictCommand;|" \
  "$APP/BenchmarkService.java"
