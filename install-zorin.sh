#!/usr/bin/env bash
set -euo pipefail

# Instalador automático em 1 comando do EdiPRO Studio para Zorin OS 17 e 18 (amd64)
echo "=== Instalando EdiPRO Studio no Zorin OS ==="

# 1. Garante Java 17/21, FFmpeg, Zenity e driver Intel VA-API
echo "[1/4] Verificando dependências do sistema (Java, FFmpeg, Zenity, Intel VA-API)..."
sudo apt-get update -y
if apt-cache show openjdk-21-jre >/dev/null 2>&1; then
  JAVA_PKG="openjdk-21-jdk"
else
  JAVA_PKG="openjdk-17-jdk"
fi
sudo apt-get install -y "$JAVA_PKG" ffmpeg zenity git
sudo apt-get install -y intel-media-va-driver || true

# 2. Usa pasta local do repo ou clona do GitHub
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd || echo "")"
if [[ -n "$SCRIPT_DIR" && -f "$SCRIPT_DIR/settings.gradle.kts" && -d "$SCRIPT_DIR/desktopApp" ]]; then
  REPO_DIR="$SCRIPT_DIR"
else
  REPO_DIR="$HOME/.cache/edipro-src"
  if [[ -d "$REPO_DIR/.git" ]]; then
    echo "[2/4] Atualizando código do EdiPRO..."
    git -C "$REPO_DIR" pull --ff-only
  else
    echo "[2/4] Baixando código do EdiPRO do GitHub..."
    git clone --depth 1 https://github.com/gustavofss1/edi-PRO.git "$REPO_DIR"
  fi
fi

# 3. Compila Uber-JAR Linux x64 e empacota .deb
echo "[3/4] Compilando EdiPRO Studio Desktop e gerando pacote .deb (leva ~1-2 min)..."
cd "$REPO_DIR"
chmod +x ./gradlew ./desktopApp/packaging/zorin/build-deb.sh
./gradlew :desktopApp:packageUberJar --no-daemon
./desktopApp/packaging/zorin/build-deb.sh 1.0.0

# 4. Instala o .deb no sistema
DEB_FILE="$REPO_DIR/desktopApp/build/distributions/edipro-desktop_1.0.0_amd64.deb"
echo "[4/4] Instalando $DEB_FILE no Zorin OS..."
sudo apt-get install -y "$DEB_FILE"

echo ""
echo "✅ EdiPRO Studio instalado com sucesso!"
echo "👉 Abra pelo menu de aplicativos do Zorin OS (EdiPRO Studio) ou digite 'edipro' no terminal."
