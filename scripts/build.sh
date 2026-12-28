#!/usr/bin/env sh
# 构建 ICLA：前端（Vue 3 + Vite）→ 后端 Spring Boot 内嵌静态资源 → release/icla.jar
set -eu

ROOT="$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)"
cd "$ROOT"

if [ -z "${MAVEN:-}" ]; then
  if command -v mvn >/dev/null 2>&1; then MAVEN="$(command -v mvn)"; else
    echo "[!] 未找到 Maven，请设置 MAVEN=/path/to/mvn（Maven 3.9+）。" >&2
    exit 1
  fi
fi

echo "==> 构建前端"
cd "$ROOT/frontend"
if [ -f package-lock.json ]; then npm ci --no-audit --no-fund; else npm install --no-audit --no-fund; fi
npm run build

echo "==> 构建后端（内嵌前端静态资源）"
cd "$ROOT/backend"
if [ -n "${MAVEN_SETTINGS:-}" ]; then
  "$MAVEN" -s "$MAVEN_SETTINGS" ${SKIP_TESTS:+-DskipTests} clean package
else
  "$MAVEN" ${SKIP_TESTS:+-DskipTests} clean package
fi

mkdir -p "$ROOT/release"
cp "$ROOT/backend/target/icla.jar" "$ROOT/release/icla.jar"
echo ""
echo "构建完成：$ROOT/release/icla.jar"
echo "启动：sh start.sh  或  java -jar release/icla.jar"
