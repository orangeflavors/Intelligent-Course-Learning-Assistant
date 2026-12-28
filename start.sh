#!/usr/bin/env sh
# 知课 ICLA · 面向课程学习的智能回答与知识检索系统
# 启动成品（需要 Java 21+；不需要 Node、Maven、MySQL 或联网）。
set -eu

ROOT="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
cd "$ROOT"

if [ ! -f "release/icla.jar" ]; then
  echo "[!] 未找到 release/icla.jar。请先运行 scripts/build.sh 构建，或使用完整交付包。" >&2
  exit 1
fi

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
  JAVA="$(command -v java)"
else
  echo "[!] 未检测到 Java 21+。请安装 JDK 21 并设置 JAVA_HOME 或 PATH。" >&2
  exit 1
fi

: "${ICLA_PORT:=8090}"
: "${ICLA_DATA_DIR:=$ROOT/data}"
export ICLA_PORT ICLA_DATA_DIR

echo "知课 ICLA · 面向课程学习的智能回答与知识检索系统"
echo "访问地址: http://127.0.0.1:${ICLA_PORT}/"
echo "数据目录: ${ICLA_DATA_DIR}"
echo "演示账号: student / teacher / admin（密码 Study123!）"
echo "按 Ctrl+C 可停止服务。"
echo

exec "$JAVA" -jar release/icla.jar
