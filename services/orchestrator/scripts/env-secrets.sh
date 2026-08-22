#!/usr/bin/env bash
# env-secrets.sh — AI Dev OS 统一 secrets 加载器（PROVIDER-ENV-BOOTSTRAP-V1）
#
# Secret 文件在 git 仓库之外，默认位置：
#   ${HOME}/.config/ai-dev-os/secrets.env
# 可用环境变量 AI_DEV_OS_SECRETS_FILE 覆盖。
#
# 文件格式（每行一条，注释/空行忽略，export 前缀可选）：
#   export DEEPSEEK_API_KEY='sk-...'
#   AI_DEV_OS_POSTGRES_PASSWORD='...'
#
# 语义：
#   - 只加载「尚未设置」的变量（显式环境变量优先，不覆盖）
#   - 不回显任何值（错误信息只含变量名）
#
# 用法（在启动脚本中）：
#   script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
#   # shellcheck source=scripts/env-secrets.sh
#   source "${script_dir}/env-secrets.sh"
#   aidevos_load_secrets || echo "WARNING: secrets file not found" >&2
#   aidevos_require_provider_key || exit 1

if [[ -z "${AI_DEV_OS_SECRETS_FILE:-}" ]]; then
  AI_DEV_OS_SECRETS_FILE="${HOME}/.config/ai-dev-os/secrets.env"
fi

# 加载仓库外 secrets 文件到当前 shell 环境。
# 返回 0 = 已加载（文件存在）；1 = 文件不存在或不可读。
aidevos_load_secrets() {
  if [[ ! -r "${AI_DEV_OS_SECRETS_FILE}" ]]; then
    echo "env-secrets: secrets file not found or unreadable: ${AI_DEV_OS_SECRETS_FILE}" >&2
    return 1
  fi
  local line key value
  while IFS= read -r line || [[ -n "${line}" ]]; do
    # 去行首空白
    line="${line#"${line%%[![:space:]]*}"}"
    # 去行尾 CR（兼容 CRLF 文件）
    line="${line%$'\r'}"
    [[ -z "${line}" || "${line}" == \#* ]] && continue
    # 去掉可选 export 前缀
    line="${line#export }"
    [[ "${line}" == *=* ]] || continue
    key="${line%%=*}"
    [[ "${key}" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]] || continue
    value="${line#*=}"
    # 去掉合法的首尾单引号或双引号（仅当成对出现时；内部字符不动）
    if [[ "${value}" == \'*\' ]]; then
      value="${value#\'}"
      value="${value%\'}"
    elif [[ "${value}" == \"*\" ]]; then
      value="${value#\"}"
      value="${value%\"}"
    fi
    if [[ -z "${!key:-}" ]]; then
      # 安全导出：key 已经过白名单校验，value 为普通字符串，不执行任何 shell 代码
      export "${key}=${value}"
    fi
  done < "${AI_DEV_OS_SECRETS_FILE}"
  return 0
}

# 检查 provider 凭据（DEEPSEEK_API_KEY）是否可用。
# 缺失时输出明确错误（只含变量名与位置，不含任何值）。
# 返回 0 = 可用；1 = 缺失（调用方决定 exit 或继续）。
aidevos_require_provider_key() {
  if [[ -n "${DEEPSEEK_API_KEY:-}" ]]; then
    return 0
  fi
  echo "ERROR: DEEPSEEK_API_KEY is not set." >&2
  echo "  Codex/DeepSeek execution requires this credential; without it the provider call" >&2
  echo "  fails with an opaque Codex 400 error instead of a meaningful startup message." >&2
  echo "  Expected location (outside the git repository): ${AI_DEV_OS_SECRETS_FILE}" >&2
  echo "  Template: services/orchestrator/scripts/secrets.env.example" >&2
  if [[ -n "${AI_DEV_OS_ALLOW_MISSING_PROVIDER_KEY:-}" ]]; then
    echo "  AI_DEV_OS_ALLOW_MISSING_PROVIDER_KEY is set — continuing without the provider key." >&2
  fi
  return 1
}
