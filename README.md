# EdiPRO Studio — Editor de Vídeo com 9 Motores de IA Offline (Android + Zorin OS Desktop)

Editor de vídeo multiplataforma construído em **Kotlin Multiplatform + Compose Multiplatform (`:shared-core` + `:app` Android + `:desktopApp` Zorin OS Linux)**, pronto para futuras versões **macOS** e **iOS**, com interface intuitiva estilo CapCut e **9 modelos reais de Inteligência Artificial do Hugging Face (ONNX Runtime)** rodando **100% offline**.

## Arquitetura Multiplataforma (KMP + CMP)

- **`:shared-core`**: código único compartilhado entre Android, Zorin OS Linux (e futuros macOS / iOS) — modelos da timeline, curvas de velocidade/volume, sistema universal de chaves (`◆`), matemática pura de IA (Relight 3D, Whisper, Silero VAD, Super-Resolução, YuNet Auto-Reframe), catálogo de 90 Google Fonts, serializador JSON e empacotador portátil `.edipro.zip`.
- **`:app` (Android)**: Jetpack Compose + Media3 Transformer + ONNX Runtime Android.
- **`:desktopApp` (Zorin OS / Linux PC)**: Compose Desktop em layout profissional de **3 painéis** (Barra de Ferramentas + Preview WYSIWYG + Inspetor + Timeline Multi-faixa horizontal), atalhos de teclado, arrastar e soltar arquivos direto do Gerenciador de Arquivos (Nautilus), diálogos nativos GTK (`zenity`), aceleração **Intel Quick Sync VA-API** (com fallback automático para `libx264`) e **worker isolado de IA (`--ai-worker`)** para máxima segurança em PCs com **8 GB de RAM**.

## Transferência Portátil de Projetos (Celular ↔ PC)

- Use **Enviar p/ PC / Celular (`.edipro.zip`)** para empacotar automaticamente `project.json` + vídeos, fotos e áudios originais num único arquivo portátil.
- Abra o `.edipro.zip` no **EdiPRO Android** ou no **EdiPRO Studio no Zorin OS** (ou arraste o arquivo diretamente para a janela do programa no PC) para continuar a edição exatamente de onde parou.

## 9 Motores de IA Offline (Hugging Face ONNX)

1. **IA Voz (`MossFormer2-SE-48K INT8`)**: remoção de ruído de fundo, vento e eco em 48 kHz + Dry/Wet e realce vocal.
2. **Efeitos de Voz (`Voz FX` WSOLA)**: Esquilo, Gigante, Robô e Eco mantendo 100% de sincronia com o vídeo.
3. **Separar em 4 Faixas (`SCNet`)**: separa Vocal, Bateria, Baixo e Outros com mixer individual (Mute/Solo/Volume/Chaves) e proteção automática de RAM (`/proc/meminfo` no Linux).
4. **Recortar Fundo (`BRIA RMBG-1.4` / `BiRefNet-Lite`)**: recorte transparente (Chroma Key / Cenário / Desfocar) mantendo a pessoa e objetos nas mãos em até 30 fps.
5. **Velocidade + Câmera Lenta & Aumentar FPS (`RIFE v4.17 / v4.26`)**: velocidade `0.1x–4.0x` com curvas (`◆`) + interpolação óptica de câmera lenta e modo dedicado **FPS IA (30 / 60 / 120 fps)**.
6. **Iluminação Artificial 3D (`Depth Anything V2 Small`)**: mapa de profundidade 3D + até 4 luzes virtuais arrastáveis ao vivo sobre o vídeo com presets de estúdio, cores, alcance e chaves.
7. **Legendas Automáticas PT-BR (`Whisper Tiny / Base INT8`)**: transcrição offline com detecção de idioma e 6 estilos virais (CapCut / Reels / Shorts).
8. **Corte Inteligente & Ritmo (`Silero VAD v5` + `Auto-Batidas BPM`)**: remove silêncios automaticamente em 1 clique e marca batidas douradas na timeline para cortar no ritmo da música.
9. **Qualidade, Cor & Auto-Enquadramento (`Real-ESRGAN x4v3`, `Swin2SR x2`, `OpenCV YuNet`)**: estúdio de cor com 8 presets + nitidez Unsharp Mask + super-resolução 2×/4× + rastreamento facial com gimbal suave para converter vídeos `16:9` em `9:16`.

## Como instalar no Zorin OS (PC)

### Opção rápida (1 comando no Terminal do Zorin OS — instala automaticamente no menu)

```bash
curl -fsSL https://raw.githubusercontent.com/gustavofss1/edi-PRO/main/install-zorin.sh | bash
```

### Ou via pacote `.deb`

Baixe `edipro-desktop_1.0.0_amd64.deb` (ou gere com `./desktopApp/packaging/zorin/build-deb.sh 1.0.0`) e instale com dois cliques ou no terminal:

```bash
sudo apt install ./edipro-desktop_1.0.0_amd64.deb
```

Depois abra **EdiPRO Studio** pelo menu de aplicativos do Zorin OS (ou rodando `edipro` no terminal). Compatível com **Zorin OS 17 e Zorin OS 18**.

## Como compilar do código-fonte

```bash
# Testar módulo compartilhado + Android + Desktop
./gradlew :shared-core:jvmTest :app:testDebugUnitTest :desktopApp:test --no-daemon

# Gerar APK Android
./gradlew :app:assembleDebug --no-daemon

# Gerar instalador .deb para Zorin OS
./gradlew :desktopApp:packageUberJar --no-daemon
./desktopApp/packaging/zorin/build-deb.sh 1.0.0
```
