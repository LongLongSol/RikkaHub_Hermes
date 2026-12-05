#!/usr/bin/env bash
# ==============================================================================
# set-hermes-login.sh — RikkaHub 模拟器 Hermes 账号密码安全登录交付脚本
# ==============================================================================
#
# 一行用法：
#   ~/.hermes/scripts/set-hermes-login.sh
#
# 功能说明：
#   1. 通过 `read -rs` 交互式读取 Hermes 账号和密码（屏幕不回显），禁止通过命令行
#      参数传递密码或令牌，避免进入 shell history 与 `ps` 进程列表。
#   2. 检查并拉起模拟器 `adb reverse` 隧道（默认复用 rk-gw-channel.sh），先由模拟器
#      内的 App 经 `adb reverse` 探测网关可达性。
#   3. 在脚本进程内存中走与 App 一致的登录接口：
#      优先 RFC 8252 native broker 流程（`/auth/native/authorize` -> `/auth/password-login`
#      -> `/auth/native/token`，自动处理 `public_host_hop=1`），不支持时回落直连
#      `/auth/password-login`，获取 `access_token` 与 30 天可自动续期的 `refresh_token`。
#   4. 登录完成后立即销毁内存中的密码，再将令牌经内存管道（SSH + `adb shell content write`
#      stdin，零命令行参数、零磁盘临时文件）送入 App 仅限 Debug 构建的凭据导入通道
#      `HermesAuthDebugProvider`，由 App 自己通过 `adb reverse` 验证令牌可用性
#      （`/api/auth/me` + `/api/auth/ws-ticket`）并写入 Android Keystore AES-256-GCM
#      加密存储（`HermesCredentialStore`），同时清除历史明文 `apiKey`。
#   5. 写入后立刻打开模拟器中 RikkaHub 的 Hermes 提供商设置页，用 UI 树校验页面已显示
#      「已登录」。支持重复执行以改密码或切换账号。
#
# 安全约束：
#   - 密码仅存在于本脚本进程内存，不落盘、不打印、不写日志，不经命令行参数传递。
#   - 任何正常输出与报错信息均严格脱敏，不包含密码、access_token 或 refresh_token 片段。
#
# 可选非敏感参数（仅用于自定义环境或对接模拟网关验证）：
#   --gateway-url URL     覆盖脚本登录请求的网关地址（默认 jp-1 上用 http://127.0.0.1:9119，
#                         本地 adb 模式复用 App 配置的 baseUrl）
#   --app-base-url URL    覆盖模拟器内 App 探测/验票时访问的网关地址（默认读取 App 配置）
#   --provider-id UUID    指定要写入凭据的 Hermes 提供商 UUID（默认首个启用的 Hermes 提供商）
#   --provider-name NAME  指定网关认证提供方名称（默认自动探测，回落 basic）
#   --adb-host HOST       运行模拟器 adb 的 SSH 主机（默认 cn-0；传 local 表示直接用本机 adb）
#   --serial SERIAL       Android 模拟器/设备序列号（默认 emulator-5580）
#   --package PKG         RikkaHub Debug 包名（默认 me.rerere.rikkahub.debug.hx）
#   --no-tunnel           跳过 rk-gw-channel.sh 隧道检查（对接模拟网关时使用）
#   --no-verify-ui        写入并验票后仍打开设置页，但不强制等待 uiautomator 校验
#   -h, --help            显示本用法说明
#
# 模拟网关自测示例：
#   ~/.hermes/scripts/set-hermes-login.sh --no-tunnel \
#     --gateway-url http://127.0.0.1:39428 --app-base-url http://127.0.0.1:39428
# ==============================================================================

set +x
set -euo pipefail
umask 077

ADB_HOST="cn-0"
SERIAL="emulator-5580"
PACKAGE="me.rerere.rikkahub.debug.hx"
GATEWAY_URL=""
APP_BASE_URL=""
PROVIDER_ID=""
AUTH_PROVIDER_NAME=""
SKIP_TUNNEL=0
VERIFY_UI=1
RK_GW_CHANNEL="/home/ants/.hermes/scripts/rk-gw-channel.sh"

username=""
password=""
IN_SECRET_PROMPT=0

cleanup() {
  username=""
  password=""
  unset username password 2>/dev/null || true
  if [[ "$IN_SECRET_PROMPT" == "1" && -t 0 ]]; then
    stty echo 2>/dev/null || true
  fi
}
trap cleanup EXIT INT TERM

die() {
  printf '错误：%s\n' "$*" >&2
  exit 1
}

reject_secret_arg() {
  printf '错误：禁止通过命令行参数传递账号、密码或令牌（会进入 shell history 和 ps）。\n' >&2
  printf '请直接运行：%s\n' "$0" >&2
  exit 2
}

usage() {
  sed -n '2,47p' "$0" | sed 's/^# \{0,1\}//'
}

validate_safe_token() {
  local label="$1" value="$2"
  [[ "$value" =~ ^[A-Za-z0-9._:/-]+$ ]] || die "${label}包含非法字符：${value}"
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    -p|--password|--password=*|--pass|--pass=*|--pwd|--pwd=*|\
    --token|--token=*|--access-token|--access-token=*|--refresh-token|--refresh-token=*|\
    --secret|--secret=*|-u|--user|--user=*|--username|--username=*)
      reject_secret_arg
      ;;
    --gateway-url)
      [[ $# -ge 2 ]] || die "--gateway-url 缺少参数"
      GATEWAY_URL="$2"
      shift 2
      ;;
    --gateway-url=*)
      GATEWAY_URL="${1#*=}"
      shift
      ;;
    --app-base-url)
      [[ $# -ge 2 ]] || die "--app-base-url 缺少参数"
      APP_BASE_URL="$2"
      shift 2
      ;;
    --app-base-url=*)
      APP_BASE_URL="${1#*=}"
      shift
      ;;
    --provider-id)
      [[ $# -ge 2 ]] || die "--provider-id 缺少参数"
      PROVIDER_ID="$2"
      shift 2
      ;;
    --provider-id=*)
      PROVIDER_ID="${1#*=}"
      shift
      ;;
    --provider-name)
      [[ $# -ge 2 ]] || die "--provider-name 缺少参数"
      AUTH_PROVIDER_NAME="$2"
      shift 2
      ;;
    --provider-name=*)
      AUTH_PROVIDER_NAME="${1#*=}"
      shift
      ;;
    --adb-host)
      [[ $# -ge 2 ]] || die "--adb-host 缺少参数"
      ADB_HOST="$2"
      shift 2
      ;;
    --adb-host=*)
      ADB_HOST="${1#*=}"
      shift
      ;;
    --serial)
      [[ $# -ge 2 ]] || die "--serial 缺少参数"
      SERIAL="$2"
      shift 2
      ;;
    --serial=*)
      SERIAL="${1#*=}"
      shift
      ;;
    --package)
      [[ $# -ge 2 ]] || die "--package 缺少参数"
      PACKAGE="$2"
      shift 2
      ;;
    --package=*)
      PACKAGE="${1#*=}"
      shift
      ;;
    --no-tunnel)
      SKIP_TUNNEL=1
      shift
      ;;
    --no-verify-ui)
      VERIFY_UI=0
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      die "未知参数：$1（运行 $0 --help 查看用法）"
      ;;
    *)
      reject_secret_arg
      ;;
  esac
done

validate_safe_token "ADB 主机" "$ADB_HOST"
validate_safe_token "设备序列号" "$SERIAL"
validate_safe_token "应用包名" "$PACKAGE"
if [[ -n "$PROVIDER_ID" ]]; then
  [[ "$PROVIDER_ID" =~ ^[0-9a-fA-F-]+$ ]] || die "provider-id 格式非法：$PROVIDER_ID"
fi
if [[ -n "$AUTH_PROVIDER_NAME" ]]; then
  [[ "$AUTH_PROVIDER_NAME" =~ ^[A-Za-z0-9._-]+$ ]] || die "provider-name 格式非法：$AUTH_PROVIDER_NAME"
fi
if [[ -n "$GATEWAY_URL" ]]; then
  [[ "$GATEWAY_URL" =~ ^https?://[A-Za-z0-9._:/-]+$ ]] || die "gateway-url 格式非法"
  GATEWAY_URL="${GATEWAY_URL%/}"
fi
if [[ -n "$APP_BASE_URL" ]]; then
  [[ "$APP_BASE_URL" =~ ^https?://[A-Za-z0-9._:/-]+$ ]] || die "app-base-url 格式非法"
  APP_BASE_URL="${APP_BASE_URL%/}"
fi

command -v python3 >/dev/null 2>&1 || die "缺少 python3"
if [[ "$ADB_HOST" != "local" ]]; then
  command -v ssh >/dev/null 2>&1 || die "缺少 ssh"
fi

LOCAL_ADB=""
REMOTE_ADB=""
if [[ "$ADB_HOST" == "local" ]]; then
  if command -v adb >/dev/null 2>&1; then
    LOCAL_ADB="$(command -v adb)"
  elif [[ -x "$HOME/sdk/platform-tools/adb" ]]; then
    LOCAL_ADB="$HOME/sdk/platform-tools/adb"
  else
    die "本机未找到 adb（请安装 platform-tools 或省略 --adb-host local 使用 cn-0）"
  fi
else
  REMOTE_ADB="$(
    printf '%s\n' 'printf "%s\n" "$HOME/sdk/platform-tools/adb"' | \
      ssh -o BatchMode=yes -o ConnectTimeout=15 "$ADB_HOST" "wsl -e bash -s" \
      2>/dev/null | tr -d '\000\r' | grep -v '^wsl:' | tail -n 1 || true
  )"
  [[ -n "$REMOTE_ADB" && "$REMOTE_ADB" == /*/adb ]] || die "无法在 ${ADB_HOST} WSL 中定位 adb 路径"
  validate_safe_token "远端 adb 路径" "$REMOTE_ADB"
fi

# 在目标设备执行非敏感 adb shell 命令（通过 wsl -e bash -s 避免 Windows cmd 引号转义问题，不占用交互 stdin；
# 丢弃 wsl.exe 在 stderr 输出的 UTF-16LE 本地代理提示，避免污染 JSON/XML stdout）。
adb_exec() {
  local subcmd="$1"
  if [[ "$ADB_HOST" == "local" ]]; then
    "$LOCAL_ADB" -s "$SERIAL" shell -n "$subcmd" </dev/null 2>/dev/null | tr -d '\000\r'
  else
    printf 'exec %q -s %q shell -n %q </dev/null\n' "$REMOTE_ADB" "$SERIAL" "$subcmd" | \
      ssh -o BatchMode=yes -o ConnectTimeout=15 "$ADB_HOST" "wsl -e bash -s" \
      2>/dev/null | tr -d '\000\r' || true
  fi
}

adb_state() {
  if [[ "$ADB_HOST" == "local" ]]; then
    "$LOCAL_ADB" -s "$SERIAL" get-state </dev/null 2>/dev/null | tr -d '\000\r' || true
  else
    printf 'exec %q -s %q get-state </dev/null\n' "$REMOTE_ADB" "$SERIAL" | \
      ssh -o BatchMode=yes -o ConnectTimeout=15 "$ADB_HOST" "wsl -e bash -s" \
      2>/dev/null | tr -d '\000\r' | grep -v '^wsl:' | tail -n 1 || true
  fi
}

adb_reverse_list() {
  if [[ "$ADB_HOST" == "local" ]]; then
    "$LOCAL_ADB" -s "$SERIAL" reverse --list </dev/null 2>/dev/null | tr -d '\000\r' || true
  else
    printf 'exec %q -s %q reverse --list </dev/null\n' "$REMOTE_ADB" "$SERIAL" | \
      ssh -o BatchMode=yes -o ConnectTimeout=15 "$ADB_HOST" "wsl -e bash -s" \
      2>/dev/null | tr -d '\000\r' | grep -v '^wsl:' || true
  fi
}

AUTH_URI="content://${PACKAGE}.debug.hermes_auth"

printf '[1/5] 检查模拟器与 adb reverse 隧道...\n' >&2

if [[ $SKIP_TUNNEL -eq 0 && "$ADB_HOST" != "local" && -z "$GATEWAY_URL" && -x "$RK_GW_CHANNEL" ]]; then
  gw_out="$("$RK_GW_CHANNEL" </dev/null 2>&1 || true)"
  health_code="$(printf '%s\n' "$gw_out" | sed -n 's/^health=//p' | tail -n 1)"
  rev_count="$(printf '%s\n' "$gw_out" | sed -n 's/^reverse=//p' | tail -n 1)"
  if [[ "$health_code" != "200" ]]; then
    die "真实网关隧道健康检查失败（health=${health_code:-unknown}），请检查 rk-gw-channel.sh"
  fi
  if [[ -z "$rev_count" || "$rev_count" == "0" ]]; then
    die "模拟器 adb reverse 端口映射未就绪（reverse=${rev_count:-0}）"
  fi
fi

state="$(adb_state)"
[[ "$state" == "device" ]] || die "模拟器 ${SERIAL} 未在线（当前状态：${state:-offline}）"

pkg_path="$(adb_exec "pm path ${PACKAGE}")"
[[ "$pkg_path" == package:* ]] || die "模拟器中未安装 ${PACKAGE}，请先在构建机执行构建并安装"

providers_json="$(adb_exec "content read --uri ${AUTH_URI}/providers")"
if [[ -z "$providers_json" ]] || ! printf '%s' "$providers_json" | python3 -c 'import json,sys; d=json.load(sys.stdin); assert d.get("ok") is True' >/dev/null 2>&1; then
  die "无法访问 App 加密存储导入通道（${AUTH_URI}）。请确认已通过 rk-loop.sh 安装最新 Debug APK。"
fi

# 解析目标 Hermes 提供商配置（ID、名称、App 内 baseUrl）。
IFS=$'\t' read -r TARGET_PROVIDER_ID TARGET_PROVIDER_NAME CONFIGURED_APP_BASE_URL < <(
  printf '%s' "$providers_json" | python3 -c '
import json, sys
req_id = sys.argv[1]
data = json.load(sys.stdin)
rows = data.get("providers") or []
target = None
if req_id:
    for r in rows:
        if r.get("id") == req_id:
            target = r
            break
else:
    for r in rows:
        if r.get("enabled"):
            target = r
            break
    if target is None and rows:
        target = rows[0]
if target is None:
    sys.stderr.write("App 中未找到匹配的 Hermes 提供商配置\n")
    sys.exit(1)
print("\t".join([
    target.get("id", ""),
    target.get("name", "Hermes"),
    (target.get("baseUrl", "") or "").rstrip("/"),
]))
' "$PROVIDER_ID"
) || die "无法在 App 中定位 Hermes 提供商配置"

EFFECTIVE_APP_BASE_URL="${APP_BASE_URL:-$CONFIGURED_APP_BASE_URL}"
[[ -n "$EFFECTIVE_APP_BASE_URL" ]] || die "App 中的 Hermes 提供商未配置服务器地址，请先填写或传入 --app-base-url"

# 校验模拟器内通过 adb reverse 确实能连通网关，并自动发现密码登录提供方。
probe_uri="${AUTH_URI}/probe?providerId=${TARGET_PROVIDER_ID}"
if [[ -n "$APP_BASE_URL" ]]; then
  encoded_app_url="$(python3 -c 'import sys,urllib.parse; print(urllib.parse.quote(sys.argv[1], safe=""))' "$EFFECTIVE_APP_BASE_URL")"
  probe_uri="${probe_uri}&baseUrl=${encoded_app_url}"
fi

# 检查对应本地端口在 adb reverse 列表中（针对 127.0.0.1 地址）。
app_port="$(python3 -c 'import sys,urllib.parse; u=urllib.parse.urlsplit(sys.argv[1]); print(u.port or "")' "$EFFECTIVE_APP_BASE_URL")"
if [[ "$EFFECTIVE_APP_BASE_URL" == http://127.0.0.1:* && -n "$app_port" ]]; then
  rev_list="$(adb_reverse_list)"
  if ! printf '%s\n' "$rev_list" | grep -q "tcp:${app_port}"; then
    die "模拟器缺少 adb reverse tcp:${app_port} 映射（当前：${rev_list:-无}）"
  fi
fi

probe_json="$(adb_exec "content read --uri \"${probe_uri}\"")"
IFS=$'\t' read -r PROBE_OK PROBE_SUPPORTS_PW PROBE_PW_PROVIDER PROBE_NATIVE_PKCE PROBE_VERSION PROBE_ERR < <(
  printf '%s' "$probe_json" | python3 -c '
import json, sys
try:
    d = json.load(sys.stdin)
except Exception:
    print("0\t0\tbasic\t0\t\t模拟器探测返回非 JSON 响应")
    sys.exit(0)
print("\t".join([
    "1" if d.get("ok") else "0",
    "1" if d.get("supportsPassword") else "0",
    d.get("passwordProviderName") or "basic",
    "1" if d.get("supportsNativePkce") else "0",
    d.get("version") or "",
    (d.get("error") or "").replace("\t", " ").replace("\n", " "),
]))
'
)
if [[ "$PROBE_OK" != "1" ]]; then
  die "模拟器经 adb reverse 无法连通网关（${EFFECTIVE_APP_BASE_URL}）：${PROBE_ERR:-未知错误}"
fi
if [[ "$PROBE_SUPPORTS_PW" != "1" ]]; then
  die "目标网关（${EFFECTIVE_APP_BASE_URL}）未启用账号密码登录"
fi

EFFECTIVE_AUTH_PROVIDER="${AUTH_PROVIDER_NAME:-$PROBE_PW_PROVIDER}"

# 确定脚本进程侧用于提交密码登录请求的网关地址：
# - 显式传 --gateway-url 时优先使用；
# - 本机 adb 模式默认直接打 App 对应的 baseUrl（如 http://127.0.0.1:39328）；
# - 默认 jp-1 模式直连本机网关监听 http://127.0.0.1:9119（密码永不离开本机内存），
#   随后由模拟器 App 通过 adb reverse (http://127.0.0.1:39328) 验证令牌并加密落库。
if [[ -n "$GATEWAY_URL" ]]; then
  LOGIN_GATEWAY_URL="$GATEWAY_URL"
elif [[ "$ADB_HOST" == "local" ]]; then
  LOGIN_GATEWAY_URL="$EFFECTIVE_APP_BASE_URL"
else
  if python3 -c 'import urllib.request,sys; r=urllib.request.urlopen("http://127.0.0.1:9119/api/health", timeout=4); sys.exit(0 if r.status==200 else 1)' >/dev/null 2>&1; then
    LOGIN_GATEWAY_URL="http://127.0.0.1:9119"
  elif python3 -c 'import urllib.request,sys; r=urllib.request.urlopen(sys.argv[1]+"/api/health", timeout=4); sys.exit(0 if r.status==200 else 1)' "$EFFECTIVE_APP_BASE_URL" >/dev/null 2>&1; then
    LOGIN_GATEWAY_URL="$EFFECTIVE_APP_BASE_URL"
  else
    die "本机无法访问默认网关 http://127.0.0.1:9119，请通过 --gateway-url 指定可达的网关地址"
  fi
fi

printf '  ✓ 目标提供商：%s（%s）\n' "$TARGET_PROVIDER_NAME" "$TARGET_PROVIDER_ID" >&2
printf '  ✓ 模拟器经 adb reverse 探测通过：%s（网关 v%s，支持密码登录 %s）\n' \
  "$EFFECTIVE_APP_BASE_URL" "${PROBE_VERSION:-unknown}" "$EFFECTIVE_AUTH_PROVIDER" >&2

printf '[2/5] 请输入 Hermes 登录凭据（屏幕不回显，不落盘，不进历史）：\n' >&2
printf 'Hermes 账号 (不回显): ' >&2
IN_SECRET_PROMPT=1
IFS= read -rs username || die "读取账号被中断"
IN_SECRET_PROMPT=0
printf '\n' >&2
username="${username#"${username%%[![:space:]]*}"}"
username="${username%"${username##*[![:space:]]}"}"
[[ -n "$username" ]] || die "账号不能为空"

printf 'Hermes 密码 (不回显): ' >&2
IN_SECRET_PROMPT=1
IFS= read -rs password || die "读取密码被中断"
IN_SECRET_PROMPT=0
printf '\n' >&2
[[ -n "$password" ]] || die "密码不能为空"

printf '[3/5] 正在调用 Hermes 登录接口并获取可续期令牌...\n' >&2

# 使用 bash 内建 printf 通过内核匿名管道把账号/密码送入 Python 进程内存：
# - 无外部进程 argv，不会出现在 ps / /proc/*/cmdline；
# - 无临时文件，密码用完立即从内存销毁；
# - 令牌同样只驻留 Python 内存，经 stdin 管道直写 App 的 Android Keystore 加密存储。
set +e
login_result="$(
  python3 - \
    "$LOGIN_GATEWAY_URL" \
    "$EFFECTIVE_AUTH_PROVIDER" \
    "$TARGET_PROVIDER_ID" \
    "$EFFECTIVE_APP_BASE_URL" \
    "$ADB_HOST" \
    "$SERIAL" \
    "$AUTH_URI" \
    "$LOCAL_ADB" \
    "$REMOTE_ADB" 3< <(printf '%s\0%s' "$username" "$password") <<'PY'
import base64
import hashlib
import http.client
import json
import os
import secrets
import subprocess
import sys
import urllib.parse


def fail(msg: str) -> None:
    sys.stderr.write(f"错误：{msg}\n")
    sys.exit(1)


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def is_same_origin_or_relative(base_url: str, location: str) -> bool:
    if not location:
        return False
    if location.startswith("/"):
        return not location.startswith("//")
    try:
        b = urllib.parse.urlsplit(base_url)
        l = urllib.parse.urlsplit(location)
        bp = b.port or (443 if b.scheme == "https" else 80)
        lp = l.port or (443 if l.scheme == "https" else 80)
        return b.scheme.lower() == l.scheme.lower() and (b.hostname or "").lower() == (l.hostname or "").lower() and bp == lp
    except Exception:
        return False


def extract_cookie_pair(set_cookie_headers: list[str], bare_name: str):
    for raw in set_cookie_headers:
        kv = raw.split(";", 1)[0].strip()
        if "=" not in kv:
            continue
        name, val = kv.split("=", 1)
        name = name.strip()
        val = val.strip().strip('"')
        if not val:
            continue
        stripped = name
        for prefix in ("__Host-", "__Secure-"):
            if stripped.startswith(prefix):
                stripped = stripped[len(prefix):]
                break
        if stripped == bare_name or stripped.startswith(f"{bare_name}_"):
            return name, val
    return None


def parse_basic_token_claims(token: str) -> tuple[str, int]:
    try:
        padded = token + "=" * ((4 - len(token) % 4) % 4)
        blob = base64.urlsafe_b64decode(padded)
        if len(blob) <= 32:
            return "", 0
        obj = json.loads(blob[:-32].decode("utf-8"))
        sub = obj.get("sub") if isinstance(obj.get("sub"), str) else ""
        exp = obj.get("exp") if isinstance(obj.get("exp"), int) else 0
        return sub, exp
    except Exception:
        return "", 0


def http_request(url: str, method: str = "GET", headers: dict | None = None, body_bytes: bytes | None = None, timeout: int = 15):
    parsed = urllib.parse.urlsplit(url)
    host = parsed.hostname
    if not host:
        raise ValueError("invalid gateway url")
    port = parsed.port or (443 if parsed.scheme == "https" else 80)
    path = parsed.path or "/"
    if parsed.query:
        path = f"{path}?{parsed.query}"
    conn_cls = http.client.HTTPSConnection if parsed.scheme == "https" else http.client.HTTPConnection
    conn = conn_cls(host, port, timeout=timeout)
    try:
        req_headers = {"Connection": "close"}
        req_headers.update(headers or {})
        conn.request(method, path, body=body_bytes, headers=req_headers)
        resp = conn.getresponse()
        data = resp.read()
        resp_headers = resp.getheaders()
        return resp.status, resp_headers, data
    finally:
        conn.close()


def get_header(headers: list[tuple[str, str]], key: str) -> str:
    kl = key.lower()
    for k, v in headers:
        if k.lower() == kl:
            return v
    return ""


def get_headers(headers: list[tuple[str, str]], key: str) -> list[str]:
    kl = key.lower()
    return [v for k, v in headers if k.lower() == kl]


def map_login_error(code: int) -> str:
    if code == 401:
        return "用户名或密码错误（HTTP 401）"
    if code == 403:
        return "网关拒绝浏览器/密码登录（HTTP 403）"
    if code == 404:
        return "网关未启用账号密码认证提供方（HTTP 404）"
    if code == 429:
        return "登录尝试过于频繁，请稍后再试（HTTP 429）"
    if code == 503:
        return "网关认证服务暂时不可达（HTTP 503）"
    return f"密码登录失败（HTTP {code}）"


def request_native_pkce_cookie(base_url: str, authorize_url: str, allow_hop_retry: bool = True):
    status, headers, _ = http_request(authorize_url, method="GET")
    if not (300 <= status <= 399):
        return None
    location = get_header(headers, "Location")
    if is_same_origin_or_relative(base_url, location):
        pair = extract_cookie_pair(get_headers(headers, "Set-Cookie"), "hermes_session_pkce")
        return f"{pair[0]}={pair[1]}" if pair else None
    if allow_hop_retry:
        qs = urllib.parse.parse_qs(urllib.parse.urlsplit(location).query)
        if qs.get("public_host_hop") == ["1"]:
            sep = "&" if "?" in authorize_url else "?"
            return request_native_pkce_cookie(base_url, f"{authorize_url}{sep}public_host_hop=1", allow_hop_retry=False)
    return None


def main() -> None:
    (
        gateway_url,
        auth_provider,
        target_provider_id,
        app_base_url,
        adb_host,
        serial,
        auth_uri,
        local_adb,
        remote_adb,
    ) = sys.argv[1:10]

    with os.fdopen(3, "rb") as cred_stream:
        raw_in = bytearray(cred_stream.read())
    try:
        sep = raw_in.find(b"\x00")
        if sep <= 0 or sep == len(raw_in) - 1:
            fail("未能从标准输入读取完整的账号和密码")
        username = bytes(raw_in[:sep]).decode("utf-8")
        password = bytes(raw_in[sep + 1:]).decode("utf-8")
    finally:
        for i in range(len(raw_in)):
            raw_in[i] = 0

    access_token = ""
    refresh_token = ""
    expires_at = 0
    resolved_provider = auth_provider
    resolved_user_id = username
    login_mode = ""

    # 1) 优先走 RFC 8252 native broker 流程（与 HermesAuthClient.tryNativeBrokerPasswordLogin 一致）
    verifier = b64url(secrets.token_bytes(32))
    challenge = b64url(hashlib.sha256(verifier.encode("ascii")).digest())
    state = b64url(secrets.token_bytes(24))
    loopback_redirect = "http://127.0.0.1:1/callback"
    auth_query = urllib.parse.urlencode({
        "provider": auth_provider,
        "code_challenge": challenge,
        "code_challenge_method": "S256",
        "redirect_uri": loopback_redirect,
        "state": state,
    })
    authorize_url = f"{gateway_url}/auth/native/authorize?{auth_query}"

    try:
        pkce_cookie = request_native_pkce_cookie(gateway_url, authorize_url)
    except Exception:
        pkce_cookie = None

    login_payload = bytearray(
        json.dumps(
            {"provider": auth_provider, "username": username, "password": password},
            ensure_ascii=False,
        ).encode("utf-8")
    )
    # 立即释放明文密码引用。
    password = ""
    del password

    try:
        if pkce_cookie:
            try:
                status, _, body = http_request(
                    f"{gateway_url}/auth/password-login",
                    method="POST",
                    headers={
                        "Content-Type": "application/json; charset=utf-8",
                        "Cookie": pkce_cookie,
                    },
                    body_bytes=bytes(login_payload),
                )
            except Exception:
                fail("连接网关执行密码登录失败（网络不可达或超时）")

            if status < 200 or status >= 300:
                fail(map_login_error(status))

            try:
                obj = json.loads(body.decode("utf-8"))
                next_url = obj.get("next") or ""
            except Exception:
                fail("网关密码登录响应格式无效")

            qs = urllib.parse.parse_qs(urllib.parse.urlsplit(next_url).query)
            code = (qs.get("code") or [""])[0]
            returned_state = (qs.get("state") or [""])[0]
            if not code:
                fail("网关密码登录未返回 native 授权码")
            if returned_state != state:
                fail("登录状态校验（state）不匹配，请重试")

            token_req = json.dumps({"code": code, "code_verifier": verifier}).encode("utf-8")
            try:
                t_status, _, t_body = http_request(
                    f"{gateway_url}/auth/native/token",
                    method="POST",
                    headers={"Content-Type": "application/json; charset=utf-8"},
                    body_bytes=token_req,
                )
            except Exception:
                fail("交换 native 令牌失败（网络不可达或超时）")

            if t_status < 200 or t_status >= 300:
                fail(f"交换 native 令牌失败（HTTP {t_status}）")

            try:
                t_obj = json.loads(t_body.decode("utf-8"))
            except Exception:
                fail("网关令牌响应格式无效")

            access_token = (t_obj.get("access_token") or "").strip()
            refresh_token = (t_obj.get("refresh_token") or "").strip()
            if isinstance(t_obj.get("expires_at"), int):
                expires_at = t_obj["expires_at"]
            if isinstance(t_obj.get("provider"), str) and t_obj["provider"].strip():
                resolved_provider = t_obj["provider"].strip()
            if isinstance(t_obj.get("user_id"), str) and t_obj["user_id"].strip():
                resolved_user_id = t_obj["user_id"].strip()
            login_mode = "native_pkce"
        else:
            # 2) 回落：直接 POST /auth/password-login 从 Set-Cookie 提取会话令牌（与 HermesAuthClient.directPasswordLogin 一致）
            try:
                status, headers, _ = http_request(
                    f"{gateway_url}/auth/password-login",
                    method="POST",
                    headers={"Content-Type": "application/json; charset=utf-8"},
                    body_bytes=bytes(login_payload),
                )
            except Exception:
                fail("连接网关执行密码登录失败（网络不可达或超时）")

            if status < 200 or status >= 300:
                fail(map_login_error(status))

            set_cookies = get_headers(headers, "Set-Cookie")
            at_pair = extract_cookie_pair(set_cookies, "hermes_session_at")
            rt_pair = extract_cookie_pair(set_cookies, "hermes_session_rt")
            prov_pair = extract_cookie_pair(set_cookies, "hermes_session_provider")
            if not at_pair:
                fail("密码登录成功，但未收到访问令牌")
            access_token = at_pair[1]
            refresh_token = rt_pair[1] if rt_pair else ""
            if prov_pair:
                resolved_provider = prov_pair[1]
            login_mode = "direct_cookie"
    finally:
        for i in range(len(login_payload)):
            login_payload[i] = 0

    if not access_token:
        fail("网关未返回有效的 access_token")
    if not refresh_token:
        fail("网关未返回 refresh_token，无法启用自动续期")

    sub, exp = parse_basic_token_claims(access_token)
    if not expires_at and exp:
        expires_at = exp
    if not resolved_user_id and sub:
        resolved_user_id = sub

    sys.stderr.write(f"  ✓ 登录成功（流程：{login_mode}，已获取 access_token 与 refresh_token）\n")
    sys.stderr.write("[4/5] 正在将令牌写入模拟器 App Keystore 加密存储并经 adb reverse 验票...\n")

    import_payload = bytearray(
        json.dumps(
            {
                "providerId": target_provider_id,
                "accessToken": access_token,
                "refreshToken": refresh_token,
                "expiresAtSeconds": expires_at,
                "authMethod": "PASSWORD",
                "providerName": resolved_provider,
                "userId": resolved_user_id,
                "username": username,
                "verify": True,
                "verifyBaseUrl": app_base_url,
                "updateBaseUrl": False,
            },
            ensure_ascii=False,
        ).encode("utf-8")
    )

    # 释放令牌字符串引用，仅保留即将清零的 bytearray。
    access_token = ""
    refresh_token = ""
    del access_token, refresh_token

    if adb_host == "local":
        write_cmd = [local_adb, "-s", serial, "shell", "content", "write", "--uri", f"{auth_uri}/credential"]
        status_cmd = [local_adb, "-s", serial, "shell", "-n", f"content read --uri '{auth_uri}/status?wait=1'"]
        status_input = None
    else:
        # 直接由 wsl -e 执行远端 adb（无多余 shell 引号层），stdin 原样流向 content write。
        write_cmd = [
            "ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=15", adb_host,
            f"wsl -e {remote_adb} -s {serial} shell content write --uri {auth_uri}/credential",
        ]
        status_cmd = [
            "ssh", "-o", "BatchMode=yes", "-o", "ConnectTimeout=15", adb_host,
            "wsl -e bash -s",
        ]
        status_input = f"exec {remote_adb} -s {serial} shell -n \"content read --uri '{auth_uri}/status?wait=1'\" </dev/null\n".encode("utf-8")

    try:
        wr = subprocess.run(write_cmd, input=bytes(import_payload), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=30)
    finally:
        for i in range(len(import_payload)):
            import_payload[i] = 0

    if wr.returncode != 0:
        fail(f"向模拟器 App 写入凭据管道失败（退出码 {wr.returncode}）")

    st = subprocess.run(status_cmd, input=status_input, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=45)
    raw_out = st.stdout.decode("utf-8", "replace").replace("\x00", "").replace("\r", "")
    clean_lines = [line for line in raw_out.splitlines() if not line.startswith("wsl:")]
    status_text = "\n".join(clean_lines).strip()
    try:
        status_obj = json.loads(status_text)
    except Exception:
        fail("未能读取 App 加密凭据写入结果（响应非 JSON）")

    if not status_obj.get("ok"):
        err = (status_obj.get("error") or "未知错误").strip()
        fail(f"App 加密存储写入或验票失败：{err}")

    # 输出仅含脱敏元数据（严禁包含令牌或密码）。
    print(json.dumps({
        "providerId": status_obj.get("providerId", ""),
        "providerDisplayName": status_obj.get("providerDisplayName", ""),
        "userId": status_obj.get("userId", ""),
        "authMethod": status_obj.get("authMethod", ""),
        "canAutoRefresh": bool(status_obj.get("canAutoRefresh")),
        "verified": bool(status_obj.get("verified")),
        "expiresAtSeconds": status_obj.get("expiresAtSeconds", 0),
        "statusTitle": status_obj.get("statusTitle", ""),
        "statusSubtitle": status_obj.get("statusSubtitle", ""),
    }, ensure_ascii=False))


if __name__ == "__main__":
    main()
PY
)"
login_rc=$?
set -e

# 立即清空 shell 内存中的明文变量。
password=""
username=""
unset password username

if [[ $login_rc -ne 0 ]]; then
  exit "$login_rc"
fi

IFS=$'\t' read -r SAVED_PROVIDER_ID SAVED_USER_ID SAVED_STATUS_TITLE SAVED_STATUS_SUBTITLE SAVED_AUTO_REFRESH SAVED_VERIFIED < <(
  printf '%s' "$login_result" | python3 -c '
import json, sys
d = json.load(sys.stdin)
print("\t".join([
    d.get("providerId", ""),
    d.get("userId", ""),
    d.get("statusTitle", ""),
    d.get("statusSubtitle", ""),
    "1" if d.get("canAutoRefresh") else "0",
    "1" if d.get("verified") else "0",
]))
'
)

printf '  ✓ App 加密写入完成：%s\n' "$SAVED_STATUS_TITLE" >&2
printf '  ✓ 详情：%s\n' "$SAVED_STATUS_SUBTITLE" >&2
if [[ "$SAVED_AUTO_REFRESH" != "1" ]]; then
  die "凭据已写入但未启用自动续期（缺少 refresh_token）"
fi
if [[ "$SAVED_VERIFIED" != "1" ]]; then
  die "凭据已写入但未能通过 adb reverse 完成网关验票"
fi

printf '[5/5] 正在打开模拟器 App 设置页并验证「已登录」状态...\n' >&2

run_ui_open_and_verify() {
  local adb_bin="$1"
  local serial="$2"
  local pkg="$3"
  local prov_id="$4"
  local verify_ui="$5"
  local expected_user="$6"

  local remote_script
  remote_script="$(cat <<'EOS'
set -euo pipefail
ADB="$1"
SERIAL="$2"
PKG="$3"
PROV_ID="$4"
VERIFY_UI="$5"
EXPECTED_USER="$6"

"$ADB" -s "$SERIAL" shell -n "input keyevent KEYCODE_WAKEUP" </dev/null >/dev/null 2>&1 || true
"$ADB" -s "$SERIAL" shell -n "wm dismiss-keyguard" </dev/null >/dev/null 2>&1 || true
am_out="$("$ADB" -s "$SERIAL" shell -n "am start -W -n ${PKG}/me.rerere.rikkahub.RouteActivity --es debug_provider_id ${PROV_ID}" </dev/null 2>&1 | tr -d '\000\r')"
if printf '%s\n' "$am_out" | grep -Eq '^Error[: ]'; then
  printf 'ERR\t打开 App 设置页失败\n'
  exit 0
fi

if [[ "$VERIFY_UI" != "1" ]]; then
  printf 'SKIPPED\t\n'
  exit 0
fi

size_out="$("$ADB" -s "$SERIAL" shell -n "wm size" </dev/null 2>/dev/null | tr -d '\000\r')"
dims="$(printf '%s\n' "$size_out" | awk -F': ' '/Override size:/{d=$2} /Physical size:/{if(!d)d=$2} END{print d}')"
sw="${dims%x*}"
sh="${dims#*x}"
[[ "$sw" =~ ^[0-9]+$ && "$sh" =~ ^[0-9]+$ ]] || { sw=1080; sh=2400; }
cx=$(( sw / 2 ))
y_from=$(( sh * 75 / 100 ))
y_to=$(( sh * 20 / 100 ))

swipes=0
for attempt in 1 2 3 4 5; do
  sleep 1.5
  ui_xml="$("$ADB" -s "$SERIAL" shell -n "uiautomator dump --compressed /sdcard/hermes_login_ui.xml >/dev/null 2>&1 && cat /sdcard/hermes_login_ui.xml && rm -f /sdcard/hermes_login_ui.xml" </dev/null 2>/dev/null | tr -d '\000\r' || true)"
  if [[ -n "$ui_xml" ]]; then
    res="$(
      printf '%s' "$ui_xml" | python3 -c '
import sys, xml.etree.ElementTree as ET
expected_user = sys.argv[1]
raw = sys.stdin.read()
start = raw.find("<")
if start < 0:
    print("WAITING")
    sys.exit(0)
try:
    root = ET.fromstring(raw[start:])
except Exception:
    print("WAITING")
    sys.exit(0)
texts = [(n.get("text") or "").strip() for n in root.iter("node")]
texts = [t for t in texts if t]
logged_in_line = next((t for t in texts if "已登录" in t), "")
has_logged_out = any(t == "未登录" for t in texts)
if logged_in_line and not has_logged_out:
    if expected_user and expected_user not in logged_in_line:
        print("STALE\t" + logged_in_line)
    else:
        print("OK\t" + logged_in_line)
elif has_logged_out:
    print("LOGGED_OUT")
else:
    print("NEED_SCROLL")
' "$EXPECTED_USER"
    )"
    case "$res" in
      OK$'\t'*)
        printf '%s\n' "$res"
        exit 0
        ;;
      LOGGED_OUT)
        printf 'ERR\tApp 设置页仍显示「未登录」，请检查加密存储或重试\n'
        exit 0
        ;;
      STALE$'\t'*)
        # 页面刚切账号尚未重绘完成，稍等再读一次
        ;;
      NEED_SCROLL)
        if (( swipes < 2 )); then
          "$ADB" -s "$SERIAL" shell -n "input swipe ${cx} ${y_from} ${cx} ${y_to} 300" </dev/null >/dev/null 2>&1 || true
          swipes=$(( swipes + 1 ))
        fi
        ;;
    esac
  fi
done
printf 'ERR\t已写入加密凭据，但未能在 App 设置页 UI 中确认「已登录」文字（请查看模拟器屏幕）\n'
EOS
)"

  if [[ "$ADB_HOST" == "local" ]]; then
    bash -s -- "$adb_bin" "$serial" "$pkg" "$prov_id" "$verify_ui" "$expected_user" <<< "$remote_script"
  else
    printf 'bash -s -- %q %q %q %q %q %q <<'\''__RK_UI_EOF__'\''\n%s\n__RK_UI_EOF__\n' \
      "$adb_bin" "$serial" "$pkg" "$prov_id" "$verify_ui" "$expected_user" "$remote_script" | \
      ssh -o BatchMode=yes -o ConnectTimeout=20 "$ADB_HOST" "wsl -e bash -s" 2>/dev/null | tr -d '\000\r'
  fi
}

ui_adb_bin="$REMOTE_ADB"
if [[ "$ADB_HOST" == "local" ]]; then
  ui_adb_bin="$LOCAL_ADB"
fi

ui_result="$(run_ui_open_and_verify "$ui_adb_bin" "$SERIAL" "$PACKAGE" "$SAVED_PROVIDER_ID" "$VERIFY_UI" "$SAVED_USER_ID" || true)"
case "$ui_result" in
  OK$'\t'*)
    ui_seen_title="${ui_result#OK$'\t'}"
    printf '  ✓ 设置页 UI 验证通过：%s\n' "$ui_seen_title" >&2
    ;;
  SKIPPED$'\t'*)
    printf '  ✓ 已打开设置页（已跳过 uiautomator 校验）\n' >&2
    ;;
  ERR$'\t'*)
    die "${ui_result#ERR$'\t'}"
    ;;
  *)
    die "打开设置页或执行 UI 校验时发生异常"
    ;;
esac

printf '完成：Hermes 已登录（用户：%s，Android Keystore 加密存储，支持 30 天自动续期）。\n' "${SAVED_USER_ID:-unknown}"
