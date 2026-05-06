#!/bin/bash
set -e

BASE="/Users/nick/IdeaProjects/human-guided-development/backend/src"
APP="$BASE/main/java/ru/hgd/sdlc/application/auth"
OLD_PKG="ru.hgd.sdlc.application.auth"

echo "==> Creating directories..."
mkdir -p "$APP/port/in" "$APP/port/out" "$APP/command" "$APP/result" "$APP/exception"

move_file() {
  local file=$1 subdir=$2 new_pkg=$3
  mv "$APP/$file" "$APP/$subdir/$file"
  sed -i '' "s|^package ${OLD_PKG};|package ${new_pkg};|" "$APP/$subdir/$file"
  echo "    $file -> $subdir/"
}

echo "==> Moving files..."
move_file "AuthCommandUseCase.java"         "port/in"   "${OLD_PKG}.port.in"
move_file "AuthQueryUseCase.java"           "port/in"   "${OLD_PKG}.port.in"
move_file "UserManagementCommandUseCase.java" "port/in" "${OLD_PKG}.port.in"
move_file "UserManagementQueryUseCase.java" "port/in"   "${OLD_PKG}.port.in"
move_file "AuthSessionRepository.java"      "port/out"  "${OLD_PKG}.port.out"
move_file "UserRepository.java"             "port/out"  "${OLD_PKG}.port.out"
move_file "LoginCommand.java"               "command"   "${OLD_PKG}.command"
move_file "LogoutCommand.java"              "command"   "${OLD_PKG}.command"
move_file "CreateUserCommand.java"          "command"   "${OLD_PKG}.command"
move_file "UpdateUserCommand.java"          "command"   "${OLD_PKG}.command"
move_file "ChangePasswordCommand.java"      "command"   "${OLD_PKG}.command"
move_file "DeleteUserCommand.java"          "command"   "${OLD_PKG}.command"
move_file "LoginResult.java"                "result"    "${OLD_PKG}.result"
move_file "UserResult.java"                 "result"    "${OLD_PKG}.result"
move_file "AuthException.java"              "exception" "${OLD_PKG}.exception"

echo "==> Updating imports across all Java files..."
ALL_JAVA=$(find "$BASE" -name "*.java")
for f in $ALL_JAVA; do
  sed -i '' \
    -e "s|import ${OLD_PKG}\.AuthCommandUseCase;|import ${OLD_PKG}.port.in.AuthCommandUseCase;|g" \
    -e "s|import ${OLD_PKG}\.AuthQueryUseCase;|import ${OLD_PKG}.port.in.AuthQueryUseCase;|g" \
    -e "s|import ${OLD_PKG}\.UserManagementCommandUseCase;|import ${OLD_PKG}.port.in.UserManagementCommandUseCase;|g" \
    -e "s|import ${OLD_PKG}\.UserManagementQueryUseCase;|import ${OLD_PKG}.port.in.UserManagementQueryUseCase;|g" \
    -e "s|import ${OLD_PKG}\.AuthSessionRepository;|import ${OLD_PKG}.port.out.AuthSessionRepository;|g" \
    -e "s|import ${OLD_PKG}\.UserRepository;|import ${OLD_PKG}.port.out.UserRepository;|g" \
    -e "s|import ${OLD_PKG}\.LoginCommand;|import ${OLD_PKG}.command.LoginCommand;|g" \
    -e "s|import ${OLD_PKG}\.LogoutCommand;|import ${OLD_PKG}.command.LogoutCommand;|g" \
    -e "s|import ${OLD_PKG}\.CreateUserCommand;|import ${OLD_PKG}.command.CreateUserCommand;|g" \
    -e "s|import ${OLD_PKG}\.UpdateUserCommand;|import ${OLD_PKG}.command.UpdateUserCommand;|g" \
    -e "s|import ${OLD_PKG}\.ChangePasswordCommand;|import ${OLD_PKG}.command.ChangePasswordCommand;|g" \
    -e "s|import ${OLD_PKG}\.DeleteUserCommand;|import ${OLD_PKG}.command.DeleteUserCommand;|g" \
    -e "s|import ${OLD_PKG}\.LoginResult;|import ${OLD_PKG}.result.LoginResult;|g" \
    -e "s|import ${OLD_PKG}\.UserResult;|import ${OLD_PKG}.result.UserResult;|g" \
    -e "s|import ${OLD_PKG}\.AuthException;|import ${OLD_PKG}.exception.AuthException;|g" \
    "$f"
done

echo "==> Adding missing imports to use case interfaces..."

# AuthCommandUseCase: LoginResult, LoginCommand, LogoutCommand
sed -i '' "s|^package ${OLD_PKG}\.port\.in;$|package ${OLD_PKG}.port.in;\n\nimport ${OLD_PKG}.command.LoginCommand;\nimport ${OLD_PKG}.command.LogoutCommand;\nimport ${OLD_PKG}.result.LoginResult;|" \
  "$APP/port/in/AuthCommandUseCase.java"

# UserManagementCommandUseCase: UserResult + all commands
sed -i '' "s|^package ${OLD_PKG}\.port\.in;$|package ${OLD_PKG}.port.in;\n\nimport ${OLD_PKG}.command.ChangePasswordCommand;\nimport ${OLD_PKG}.command.CreateUserCommand;\nimport ${OLD_PKG}.command.DeleteUserCommand;\nimport ${OLD_PKG}.command.UpdateUserCommand;\nimport ${OLD_PKG}.result.UserResult;|" \
  "$APP/port/in/UserManagementCommandUseCase.java"

# UserManagementQueryUseCase: UserResult + List (already has java.util.List)
sed -i '' "s|^package ${OLD_PKG}\.port\.in;$|package ${OLD_PKG}.port.in;\n\nimport ${OLD_PKG}.result.UserResult;|" \
  "$APP/port/in/UserManagementQueryUseCase.java"

echo "==> Adding missing imports to AuthService..."
AUTHSVC="$APP/AuthService.java"
sed -i '' "s|^package ${OLD_PKG};$|package ${OLD_PKG};\n\nimport ${OLD_PKG}.command.LoginCommand;\nimport ${OLD_PKG}.command.LogoutCommand;\nimport ${OLD_PKG}.exception.AuthException;\nimport ${OLD_PKG}.port.in.AuthCommandUseCase;\nimport ${OLD_PKG}.port.in.AuthQueryUseCase;\nimport ${OLD_PKG}.port.out.AuthSessionRepository;\nimport ${OLD_PKG}.result.LoginResult;|" \
  "$AUTHSVC"

echo "==> Adding missing imports to UserManagementService..."
USERSVC="$APP/UserManagementService.java"
sed -i '' "s|^package ${OLD_PKG};$|package ${OLD_PKG};\n\nimport ${OLD_PKG}.command.ChangePasswordCommand;\nimport ${OLD_PKG}.command.CreateUserCommand;\nimport ${OLD_PKG}.command.DeleteUserCommand;\nimport ${OLD_PKG}.command.UpdateUserCommand;\nimport ${OLD_PKG}.port.in.UserManagementCommandUseCase;\nimport ${OLD_PKG}.port.in.UserManagementQueryUseCase;\nimport ${OLD_PKG}.port.out.UserRepository;\nimport ${OLD_PKG}.result.UserResult;|" \
  "$USERSVC"

echo "==> Adding missing imports to SeedUserInitializer..."
SEED="$APP/SeedUserInitializer.java"
sed -i '' "s|^package ${OLD_PKG};$|package ${OLD_PKG};\n\nimport ${OLD_PKG}.command.CreateUserCommand;\nimport ${OLD_PKG}.port.in.UserManagementCommandUseCase;\nimport ${OLD_PKG}.port.out.UserRepository;|" \
  "$SEED"
