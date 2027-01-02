#!/usr/bin/env bash
set -euo pipefail

# Builds a clean, Zorin OS 17 & 18 compatible .deb installer (amd64) for EdiPRO Studio Desktop.
# Avoids bundling glibc-locked JREs and avoids Debian/Ubuntu's `default-jre` (Java 11 on Zorin 17).

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/../../.." && pwd)"
VERSION="${1:-1.0.0}"
PKG_NAME="edipro-desktop"
ARCH="amd64"

JAR_SRC="$ROOT_DIR/desktopApp/build/libs/edipro-desktop-${VERSION}-linux-x64.jar"
if [[ ! -f "$JAR_SRC" && -f "$ROOT_DIR/desktopApp/build/libs/edipro-desktop-1.0.0-linux-x64.jar" ]]; then
  JAR_SRC="$ROOT_DIR/desktopApp/build/libs/edipro-desktop-1.0.0-linux-x64.jar"
fi
if [[ ! -f "$JAR_SRC" ]]; then
  echo "Uber-JAR não encontrado. Compilando :desktopApp:packageUberJar..."
  (cd "$ROOT_DIR" && ./gradlew :desktopApp:packageUberJar --no-daemon)
  if [[ -f "$ROOT_DIR/desktopApp/build/libs/edipro-desktop-${VERSION}-linux-x64.jar" ]]; then
    JAR_SRC="$ROOT_DIR/desktopApp/build/libs/edipro-desktop-${VERSION}-linux-x64.jar"
  else
    JAR_SRC="$ROOT_DIR/desktopApp/build/libs/edipro-desktop-1.0.0-linux-x64.jar"
  fi
fi

STAGE_DIR="$ROOT_DIR/desktopApp/build/deb-stage/${PKG_NAME}_${VERSION}_${ARCH}"
OUT_DEB="$ROOT_DIR/desktopApp/build/distributions/${PKG_NAME}_${VERSION}_${ARCH}.deb"

rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/DEBIAN"
mkdir -p "$STAGE_DIR/opt/edipro"
mkdir -p "$STAGE_DIR/usr/bin"
mkdir -p "$STAGE_DIR/usr/share/applications"
mkdir -p "$STAGE_DIR/usr/share/icons/hicolor/scalable/apps"
mkdir -p "$STAGE_DIR/usr/share/icons/hicolor/256x256/apps"
mkdir -p "$(dirname "$OUT_DEB")"

cp "$JAR_SRC" "$STAGE_DIR/opt/edipro/edipro-desktop.jar"
cp "$SCRIPT_DIR/edipro.svg" "$STAGE_DIR/usr/share/icons/hicolor/scalable/apps/edipro.svg"
if [[ -f "$ROOT_DIR/desktopApp/src/main/resources/edipro_icon.png" ]]; then
  cp "$ROOT_DIR/desktopApp/src/main/resources/edipro_icon.png" "$STAGE_DIR/usr/share/icons/hicolor/256x256/apps/edipro.png"
fi

# Smart launcher tuned for Intel Core i3 + 8 GB RAM + Intel UHD Graphics on Zorin OS 17/18
cat <<'EOF' > "$STAGE_DIR/usr/bin/edipro"
#!/usr/bin/env bash
set -euo pipefail

# Pick Java 17+ explicitly even if system default points to an older JRE
JAVA_BIN=""
for candidate in \
  /usr/lib/jvm/java-21-openjdk-amd64/bin/java \
  /usr/lib/jvm/java-17-openjdk-amd64/bin/java \
  "$(command -v java || true)"; do
  if [[ -n "$candidate" && -x "$candidate" ]]; then
    RAW_VER="$("$candidate" -version 2>&1 || true)"
    VER="$(printf '%s\n' "$RAW_VER" | sed -n -E '1s/.*"([0-9]+).*/\1/p')"
    if [[ "$VER" =~ ^[0-9]+$ ]] && (( VER >= 17 )); then
      JAVA_BIN="$candidate"
      break
    fi
  fi
done

if [[ -z "$JAVA_BIN" ]]; then
  echo "EdiPRO requer Java 17 ou 21 (openjdk-21-jre ou openjdk-17-jre)." >&2
  if command -v zenity >/dev/null 2>&1; then
    zenity --error --title="EdiPRO Studio" --text="Java 17 ou 21 não encontrado.\nInstale no terminal: sudo apt install openjdk-21-jre"
  fi
  exit 1
fi

export MALLOC_ARENA_MAX=2

# Java names files in the locale's charset: under C/POSIX, or a locale that is not installed, "Vídeos" would become
# "V?deos" and files with accents could not be opened. Keep the user's language but read and write names as UTF-8.
if [[ "$(locale charmap 2>/dev/null || true)" != "UTF-8" ]]; then
  if [[ -n "${LC_ALL:-}" ]]; then export LANG="$LC_ALL"; unset LC_ALL; fi
  export LC_CTYPE=C.UTF-8
fi
# A locale that is not installed makes the whole setting fail (Java then falls back to ASCII names): use C.UTF-8.
if [[ -n "$(locale 2>&1 >/dev/null || true)" ]]; then export LC_ALL=C.UTF-8; fi

# Pass through worker / self-check flags directly without GPU probing
for arg in "$@"; do
  if [[ "$arg" == "--ai-worker" || "$arg" == "--self-check" ]]; then
    exec "$JAVA_BIN" -Xmx2048m -Djava.awt.headless=true -jar /opt/edipro/edipro-desktop.jar "$@"
  fi
done

# Respect user override; default to Skiko OpenGL with automatic software fallback if GPU init crashes
RENDER_OPT=()
if [[ "${EDIPRO_SOFTWARE_RENDER:-0}" == "1" ]]; then
  RENDER_OPT+=("-Dskiko.renderApi=SOFTWARE_FAST")
fi

set +e
"$JAVA_BIN" -Xmx1024m ${RENDER_OPT[@]+"${RENDER_OPT[@]}"} -jar /opt/edipro/edipro-desktop.jar "$@"
EXIT_CODE=$?
set -e

if [[ $EXIT_CODE -ne 0 && "${EDIPRO_SOFTWARE_RENDER:-0}" != "1" ]]; then
  # Retry once in fast software rendering mode if OpenGL driver had a snag on Wayland/Intel Mesa
  exec "$JAVA_BIN" -Xmx1024m -Dskiko.renderApi=SOFTWARE_FAST -jar /opt/edipro/edipro-desktop.jar "$@"
fi
exit $EXIT_CODE
EOF
chmod 0755 "$STAGE_DIR/usr/bin/edipro"

# Desktop entry integrated with Zorin OS GNOME Applications Menu & File Associations
cat <<'EOF' > "$STAGE_DIR/usr/share/applications/edipro.desktop"
[Desktop Entry]
Type=Application
Name=EdiPRO Studio
GenericName=Editor de Vídeo com IA
Comment=Editor de vídeo estilo CapCut com 9 motores de IA offline (Hugging Face ONNX)
Exec=/usr/bin/edipro %F
Icon=edipro
Terminal=false
Categories=AudioVideo;Video;AudioVideoEditing;
MimeType=video/mp4;video/x-matroska;video/quicktime;video/webm;application/zip;
StartupWMClass=com-edipro-desktop-MainKt
StartupNotify=true
Keywords=video;editor;capcut;ai;onnx;edipro;
EOF

INSTALLED_SIZE_KB="$(du -sk "$STAGE_DIR" | awk '{print $1}')"

cat <<EOF > "$STAGE_DIR/DEBIAN/control"
Package: ${PKG_NAME}
Version: ${VERSION}
Section: video
Priority: optional
Architecture: ${ARCH}
Installed-Size: ${INSTALLED_SIZE_KB}
Maintainer: EdiPRO <edipro@local>
Depends: openjdk-21-jre | openjdk-17-jre, ffmpeg, zenity
Recommends: intel-media-va-driver
Description: EdiPRO Studio — Editor de Video com 9 Motores de IA Offline para Zorin OS
 Editor de video estilo CapCut com linha do tempo multi-faixa, 90 fontes Google,
 transferencia portatil de projetos (.edipro.zip) com o EdiPRO Android, exportacao
 MP4 com Intel Quick Sync VA-API / libx264 e 9 modelos de IA Hugging Face ONNX offline
 (MossFormer2, SCNet, RMBG/BiRefNet, RIFE 120fps, Depth Anything V2 3D Relight,
 Whisper Legendas PT-BR, Silero VAD, Real-ESRGAN/Swin2SR e YuNet Auto-Enquadramento).
EOF

cat <<'EOF' > "$STAGE_DIR/DEBIAN/postinst"
#!/usr/bin/env bash
set -e
if command -v update-desktop-database >/dev/null 2>&1; then
  update-desktop-database -q /usr/share/applications || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
  gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
fi
EOF
chmod 0755 "$STAGE_DIR/DEBIAN/postinst"

dpkg-deb --root-owner-group --build "$STAGE_DIR" "$OUT_DEB"
echo "Pacote Zorin OS gerado com sucesso: $OUT_DEB"
ls -lh "$OUT_DEB"
