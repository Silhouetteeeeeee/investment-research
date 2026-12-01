#!/usr/bin/env bash
# 生成仅供本机试用的自签证书。浏览器会提示不受信任，生产环境请换成正式证书。
set -euo pipefail
root="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$root/certs"
openssl req -x509 -newkey rsa:2048 -sha256 -days 825 -nodes \
  -keyout "$root/certs/server.key" \
  -out "$root/certs/server.crt" \
  -subj "/CN=localhost" \
  -addext "subjectAltName=DNS:localhost,IP:127.0.0.1"
echo "wrote $root/certs/server.crt (gitignored)"
