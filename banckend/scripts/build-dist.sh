#!/usr/bin/env bash
# 构建「自带精简 JRE」的可分发目录，目标机无需安装 Java。
#
# 用法:
#   scripts/build-dist.sh
#   JAVA_HOME=/path/to/jdk17 scripts/build-dist.sh
#
# 产物:
#   dist/3dbinpacking-<os>-<arch>/
#     bin/3dbinpacking           Unix 启动器
#     bin/3dbinpacking.bat       Windows 启动器
#     lib/3dbinpacking.jar       可执行 shaded jar
#     runtime/                   jlink 精简 JRE
#     README.txt                 目标机使用说明
#   dist/3dbinpacking-<os>-<arch>.tar.gz
set -euo pipefail

SCRIPT_DIR=$(CDPATH= cd "$(dirname "$0")" && pwd)
ROOT=$(CDPATH= cd "$SCRIPT_DIR/.." && pwd)
cd "$ROOT"

die() {
    echo "错误：$*" >&2
    exit 1
}

command -v mvn >/dev/null 2>&1 || die "找不到 mvn，请先安装 Maven"

# --- 选择 JDK：优先 JAVA_HOME，其次 macOS java_home，最后当前 java ---
resolve_java_home() {
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/jlink" ]; then
        printf '%s\n' "$JAVA_HOME"
        return 0
    fi

    if [ "$(uname -s)" = "Darwin" ] && [ -x /usr/libexec/java_home ]; then
        local jh
        jh=$(/usr/libexec/java_home -v 17 2>/dev/null || true)
        if [ -n "$jh" ] && [ -x "$jh/bin/jlink" ]; then
            printf '%s\n' "$jh"
            return 0
        fi
    fi

    if command -v java >/dev/null 2>&1; then
        local jh
        jh=$(java -XshowSettings:properties -version 2>&1 \
            | awk -F'= ' '/^ *java.home = /{print $2; exit}')
        if [ -n "$jh" ] && [ -x "$jh/bin/jlink" ]; then
            printf '%s\n' "$jh"
            return 0
        fi
    fi

    return 1
}

JDK_HOME=$(resolve_java_home) || die "找不到带 jlink 的 JDK 17+；请设置 JAVA_HOME"

JAVA_MAJOR=$("$JDK_HOME/bin/java" -version 2>&1 \
    | awk -F'"' '/version/{split($2, v, "."); print (v[1] == "1" ? v[2] : v[1]); exit}')
[ "${JAVA_MAJOR:-0}" -ge 17 ] || die "需要 JDK 17+，当前为 Java ${JAVA_MAJOR:-未知}"

echo "==> 使用 JDK: $JDK_HOME (Java $JAVA_MAJOR)"

# --- 构建可执行 jar ---
# 需要额外 Maven 参数时可通过 MVN_ARGS 传入，例如受限环境指定本地仓库：
#   MVN_ARGS="-Dmaven.repo.local=/tmp/m2local -o" scripts/build-dist.sh
echo "==> mvn package"
JAVA_HOME="$JDK_HOME" PATH="$JDK_HOME/bin:$PATH" \
    mvn -B -q -DskipTests ${MVN_ARGS:-} package

JAR=$(find target -maxdepth 1 -type f -name '3dbinpacking-*.jar' \
    ! -name 'original-*' -print -quit)
[ -n "$JAR" ] || die "target 下找不到 3dbinpacking-*.jar"

# --- 平台标识（jlink 运行时与构建平台绑定） ---
case "$(uname -s)" in
    Darwin) OS=macos ;;
    Linux) OS=linux ;;
    MINGW*|MSYS*|CYGWIN*) OS=windows ;;
    *) OS=$(uname -s | tr '[:upper:]' '[:lower:]') ;;
esac

case "$(uname -m)" in
    arm64|aarch64) ARCH=arm64 ;;
    x86_64|amd64) ARCH=x64 ;;
    *) ARCH=$(uname -m) ;;
esac

NAME="3dbinpacking-${OS}-${ARCH}"
DIST="$ROOT/dist/$NAME"

rm -rf "$DIST"
mkdir -p "$DIST/bin" "$DIST/lib"

# --- 精简 JRE：本项目只依赖 java.base 与 jdk.unsupported ---
echo "==> jlink 精简运行时"
"$JDK_HOME/bin/jlink" \
    --add-modules java.base,jdk.unsupported \
    --strip-debug \
    --no-header-files \
    --no-man-pages \
    --compress=2 \
    --output "$DIST/runtime"

cp "$JAR" "$DIST/lib/3dbinpacking.jar"

# --- 启动器：目标机不需要 java 在 PATH 上 ---
cat > "$DIST/bin/3dbinpacking" <<'SH'
#!/usr/bin/env sh
set -eu
APP_HOME=$(CDPATH= cd "$(dirname "$0")/.." && pwd)
exec "$APP_HOME/runtime/bin/java" -jar "$APP_HOME/lib/3dbinpacking.jar" "$@"
SH
chmod +x "$DIST/bin/3dbinpacking"

cat > "$DIST/bin/3dbinpacking.bat" <<'BAT'
@echo off
setlocal
set "APP_HOME=%~dp0.."
"%APP_HOME%\runtime\bin\java.exe" -jar "%APP_HOME%\lib\3dbinpacking.jar" %*
BAT

cat > "$DIST/README.txt" <<'TXT'
3dbinpacking - 自带 Java 运行时的独立版本

用法（Unix）:
  ./bin/3dbinpacking --input <目录> --output <结果.csv>

用法（Windows）:
  bin\3dbinpacking.bat --input <目录> --output <结果.csv>

默认读取打包进 jar 的 case01，并写到当前目录下的 target/packing-result.csv。
退出码：0 = 已产出方案（可能含移出），1 = 输入/读写错误，
        2 = 一件都放不下。

本目录已包含精简 Java 运行时，目标机无需安装 Java。
注意：runtime/ 与构建平台（OS + CPU 架构）绑定，不能跨平台复用。
TXT

if command -v tar >/dev/null 2>&1; then
    echo "==> 打包 tar.gz"
    tar -czf "$ROOT/dist/$NAME.tar.gz" -C "$ROOT/dist" "$NAME"
fi

echo
echo "完成：$DIST"
du -sh "$DIST" 2>/dev/null || true
[ -f "$ROOT/dist/$NAME.tar.gz" ] && du -sh "$ROOT/dist/$NAME.tar.gz" 2>/dev/null || true
echo
echo "目标机运行："
echo "  $DIST/bin/3dbinpacking --input <case目录> --output <结果.csv>"
