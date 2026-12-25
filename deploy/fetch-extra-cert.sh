#!/usr/bin/env bash
# 拉取 frp 隧道的自签 HTTPS 证书并放入 deploy/certs，然后重启 backend 让其生效。
# 用法: ./fetch-extra-cert.sh [host] [port] [文件名(不含 .pem)]
set -euo pipefail
HOST="${1:-frp-tip.com}"
PORT="${2:-65325}"
NAME="${3:-$HOST}"
BASE_DIR="$(cd "$(dirname "$0")" && pwd)"
CERT_DIR="$BASE_DIR/certs"
mkdir -p "$CERT_DIR"
TMP="$(mktemp)"
trap 'rm -f "$TMP"' EXIT
openssl s_client -connect "$HOST:$PORT" -servername "$HOST" </dev/null 2>/dev/null | openssl x509 -outform PEM > "$TMP"
if ! grep -q 'BEGIN CERTIFICATE' "$TMP"; then
  echo "未能从 $HOST:$PORT 获取证书" >&2
  exit 1
fi
mv "$TMP" "$CERT_DIR/$NAME.pem"
chmod 644 "$CERT_DIR/$NAME.pem"
openssl x509 -in "$CERT_DIR/$NAME.pem" -noout -subject -dates -fingerprint -sha256
echo "已写入 $CERT_DIR/$NAME.pem，重启 backend 使证书生效..."
cd "$BASE_DIR"
docker compose restart backend
echo "完成。"
