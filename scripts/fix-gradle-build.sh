#!/usr/bin/env bash
# ------------------------------------------------------------------
# fix-gradle-build.sh
#
# 解决 Gradle 构建报错:
#   Could not move temporary workspace (...) to immutable location (...)
#   java.nio.file.AccessDeniedException
#
# 背景:
#   部分企业 DLP/EDR 安全客户端(如 DSEClient / CopyFileBackUp 驱动)会在
#   文件写入后异步备份/扫描,导致刚写完的文件目录被短暂占用。Gradle 在
#   依赖解析阶段需要把 transform 临时目录"原子 rename"到不可变缓存位置,
#   正好撞上占用时就会抛 AccessDeniedException,构建中断(与代码无关)。
#
#   [验证方法] 对刚生成的目录手动执行 mv,失败;等待数秒后再试,成功。
#
# 方案:
#   构建失败后,把已经生成但没搬移成功的 transform 临时目录
#   (<hash>-<uuid> -> <hash>)归位,然后重试,直到构建成功或达到重试上限。
#   每轮构建都会让缓存更完整(收敛),通常 1~3 轮即可成功。
#
#   另一种同源表现: 安全软件会在文件生成后异步"原地重写/替换"它(先变成
#   等长全零文件、短暂消失、再恢复)。若 javac 恰好在此期间读取生成的
#   kapt 桩代码,会报 "无法映射的 UTF-8 字符 / unmappable character"。
#   脚本识别到该特征后会等待文件恢复并重试(仍损坏时才清理 kapt3)。
#
# 用法(支持 Git Bash 与 WSL 的 bash):
#   bash scripts/fix-gradle-build.sh                      # 默认 assembleDebug
#   bash scripts/fix-gradle-build.sh assembleRelease      # 指定任务
#   bash scripts/fix-gradle-build.sh assembleDebug --stacktrace
#
# 注意: 本项目 gradlew 为 Windows(CRLF) 换行, WSL 的 bash 不能直接执行
#       ./gradlew; 脚本在 WSL 下会自动改用 cmd.exe 调 gradlew.bat。
#
# 环境变量:
#   MAX_ATTEMPTS          最大重试轮数,默认 10
#   RELOCATE_WAIT_SECONDS 失败后等待多少秒再归位(等安全驱动释放句柄),默认 3
#   GRADLE_USER_HOME      Gradle 缓存根目录,默认 D:/gradle_cache
# ------------------------------------------------------------------
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"

MAX_ATTEMPTS="${MAX_ATTEMPTS:-10}"
RELOCATE_WAIT_SECONDS="${RELOCATE_WAIT_SECONDS:-3}"
GRADLE_USER_HOME_RESOLVED="${GRADLE_USER_HOME:-D:/gradle_cache}"

# 判断是否运行在 WSL (Linux 子系统的 bash) 中
IS_WSL=0
if [ -r /proc/version ] && grep -qiE "(microsoft|wsl)" /proc/version 2>/dev/null; then
  IS_WSL=1
fi

# Windows 路径 -> WSL 路径 (D:/gradle_cache -> /mnt/d/gradle_cache)
to_wsl_path() {
  local p="$1"
  if command -v wslpath >/dev/null 2>&1; then
    local converted
    if converted="$(wslpath -u "$p" 2>/dev/null)"; then
      echo "$converted"
      return 0
    fi
  fi
  if [[ "$p" =~ ^([A-Za-z]):[/\\](.*)$ ]]; then
    local drive="${BASH_REMATCH[1],,}"
    local rest="${BASH_REMATCH[2]//\\//}"
    echo "/mnt/$drive/$rest"
  else
    echo "$p"
  fi
}

# 选择调用方式:
#   Git Bash(msys): ./gradlew (sh 脚本)
#   WSL:            cmd.exe /c gradlew.bat (gradlew 为 CRLF, WSL 无法直接执行)
if [ "$IS_WSL" -eq 1 ] && command -v cmd.exe >/dev/null 2>&1; then
  GRADLE_CMD=(cmd.exe /c gradlew.bat)
  CACHE_ROOT="$(to_wsl_path "$GRADLE_USER_HOME_RESOLVED")/caches"
else
  IS_WSL=0
  GRADLE_CMD=(./gradlew)
  CACHE_ROOT="$GRADLE_USER_HOME_RESOLVED/caches"
fi

# 默认任务
if [ "$#" -eq 0 ]; then
  set -- assembleDebug
fi

echo "项目目录:    $PROJECT_DIR"
echo "运行模式:    $([ "$IS_WSL" -eq 1 ] && echo "WSL (cmd.exe gradlew.bat)" || echo "Git Bash (./gradlew)")"
echo "Gradle 缓存: $CACHE_ROOT"
echo "构建任务:    $*"
echo "最大重试:    $MAX_ATTEMPTS 轮"
echo

# 识别"生成文件被安全软件瞬态置零"的特征:
#   - 日志夹带 NUL 字节(被读到的乱码源行会原样打进日志), 且
#   - 出现 javac 的 UTF-8 编码错误(中文为 GBK 输出, 用 UTF-8/(0x 等 ASCII 特征匹配)
is_transient_corruption() {
  local f="$1"
  local total nonul
  total=$(wc -c < "$f" 2>/dev/null || echo 0)
  nonul=$(tr -d '\000' < "$f" 2>/dev/null | wc -c)
  if [ "$total" -gt "$nonul" ]; then
    if grep -aqE "unmappable character|UTF-8" "$f" 2>/dev/null; then
      return 0
    fi
  fi
  return 1
}

# 清理 Kotlin DSL 脚本缓存(访问器缓存损坏时使用)
clean_kotlin_dsl_cache() {
  local dsl_dir
  for dsl_dir in "$CACHE_ROOT"/*/kotlin-dsl; do
    [ -d "$dsl_dir" ] || continue
    rm -rf "$dsl_dir" 2>/dev/null && echo "  已清理: $dsl_dir"
  done
  rm -rf "$PROJECT_DIR/.gradle" 2>/dev/null && echo "  已清理: $PROJECT_DIR/.gradle"
}

# 把所有 <version>/transforms 下的 "已完成但未搬移" 临时目录归位。
# 目录命名: <32位hash>-<uuid(8-4-4-4-12)>
relocate_all_transforms() {
  local moved_total=0 blocked_total=0
  local tdir

  for tdir in "$CACHE_ROOT"/*/transforms; do
    [ -d "$tdir" ] || continue

    local d base moved=0 blocked=0 t
    for d in "$tdir"/*-*-*-*-*; do
      [ -d "$d" ] || continue
      base="${d%%-*}"
      if [ ! -d "$base" ]; then
        for t in 1 2 3 4 5; do
          if mv "$d" "$base" 2>/dev/null; then
            moved=$((moved + 1))
            break
          fi
          sleep 2
        done
        [ -d "$d" ] && blocked=$((blocked + 1))
      else
        # 目标已存在,清理多余临时目录
        rm -rf "$d" 2>/dev/null
      fi
    done

    if [ $((moved + blocked)) -gt 0 ]; then
      echo "  $(basename "$(dirname "$tdir")")/transforms: 归位 $moved 个, 仍被占用 $blocked 个"
    fi
    moved_total=$((moved_total + moved))
    blocked_total=$((blocked_total + blocked))
  done

  if [ $((moved_total + blocked_total)) -eq 0 ]; then
    echo "  没有需要归位的 transform 目录"
  else
    echo "  合计: 归位 $moved_total 个, 仍被占用 $blocked_total 个"
  fi
}

cd "$PROJECT_DIR" || { echo "无法进入项目目录"; exit 1; }

dsl_recovered=0
attempt=1
while [ "$attempt" -le "$MAX_ATTEMPTS" ]; do
  echo "=============================================================="
  echo ">>> 第 $attempt/$MAX_ATTEMPTS 轮构建: ${GRADLE_CMD[*]} $*"
  echo "=============================================================="

  log_file="$PROJECT_DIR/build/fix-gradle-build-attempt-$attempt.log"
  mkdir -p "$PROJECT_DIR/build" 2>/dev/null
  if [ "$IS_WSL" -eq 1 ]; then
    GRADLE_USER_HOME="$GRADLE_USER_HOME_RESOLVED" "${GRADLE_CMD[@]}" "$@" 2>&1 | tee "$log_file"
  else
    "${GRADLE_CMD[@]}" "$@" 2>&1 | tee "$log_file"
  fi
  rc=${PIPESTATUS[0]}

  if [ "$rc" -eq 0 ]; then
    echo
    echo "=============================================================="
    echo ">>> 构建成功 (第 $attempt 轮)"
    echo "=============================================================="
    # 如果产出 debug APK,顺带列出来
    apk_dir="$PROJECT_DIR/app/build/outputs/apk/debug"
    if [ -d "$apk_dir" ]; then
      echo "APK 产物:"
      ls -1 "$apk_dir"/*.apk 2>/dev/null | sed 's/^/  /'
    fi
    exit 0
  fi

  echo
  echo ">>> 第 $attempt 轮构建失败 (exit=$rc)"
  if grep -aq "Could not move temporary workspace" "$log_file" 2>/dev/null; then
    echo ">>> 检测到 transform 缓存 rename 被安全软件占用,等待 ${RELOCATE_WAIT_SECONDS}s 后归位..."
    sleep "$RELOCATE_WAIT_SECONDS"
    relocate_all_transforms
  elif is_transient_corruption "$log_file"; then
    # 安全软件瞬态将生成文件置零/替换,导致读取方(如 javac)读到 NUL 乱码。
    # 通常文件会自行恢复,直接重试即可;只有仍损坏时才清理生成目录。
    echo ">>> 检测到生成代码被安全软件瞬态破坏(文件短时全零/NUL),等待恢复后重试..."
    sleep "$RELOCATE_WAIT_SECONDS"
    stale=0
    while IFS= read -r jf; do
      [ -f "$jf" ] || continue
      if [ "$(wc -c < "$jf" 2>/dev/null)" != "$(tr -d '\000' < "$jf" 2>/dev/null | wc -c)" ]; then
        stale=1
        break
      fi
    done < <(grep -aoE '[A-Za-z]:[/\\][^:"]*\.java' "$log_file" 2>/dev/null | sort -u | head -20)
    if [ "$stale" -eq 1 ]; then
      echo ">>> 生成文件仍为损坏状态,清理 kapt3 后重试..."
      rm -rf "$PROJECT_DIR/app/build/tmp/kapt3" \
             "$PROJECT_DIR/app/build/generated" 2>/dev/null
    fi
  elif grep -aq "Cannot access class 'org.gradle.accessors" "$log_file" 2>/dev/null; then
    # 版本目录访问器(LibrariesForLibs)缓存损坏,一次性自动清理后重试
    if [ "$dsl_recovered" -eq 0 ]; then
      echo ">>> 检测到 Kotlin DSL 访问器缓存损坏,清理缓存后重试..."
      "${GRADLE_CMD[@]}" --stop >/dev/null 2>&1
      clean_kotlin_dsl_cache
      dsl_recovered=1
    else
      echo ">>> 访问器缓存清理后仍失败,已停止。完整日志: $log_file"
      exit "$rc"
    fi
  else
    echo ">>> 未检测到已知的安全软件干扰特征,可能是真正的编译错误。"
    echo ">>> 最后 20 行日志:"
    tail -20 "$log_file" | sed 's/^/    /'
    echo
    echo ">>> 该错误与安全软件占用无关,重试不会解决,已停止。"
    echo ">>> 完整日志: $log_file"
    exit "$rc"
  fi

  attempt=$((attempt + 1))
  echo
done

echo
echo "=============================================================="
echo ">>> 已达到最大重试轮数 ($MAX_ATTEMPTS),构建仍未成功。"
echo ">>> 建议: 将 $GRADLE_USER_HOME_RESOLVED 加入安全软件(DLP/EDR)的信任/排除路径,"
echo ">>>       或联系 IT 处理。最后日志见 $log_file"
echo "=============================================================="
exit 1
