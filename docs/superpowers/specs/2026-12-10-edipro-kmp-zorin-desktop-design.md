# EdiPRO — Arquitetura Multiplataforma (KMP + Compose Multiplatform) e Versão Desktop para Zorin OS

**Data:** 2026-12-10
**Autor:** Planejamento conjunto com o usuário
**Alvo imediato:** Versão Desktop completa e instalável (`.deb`) para **Zorin OS** + troca de projetos portáveis `.edipro.zip` entre Android e PC (uso hoje)
**Alvo estratégico:** Base compartilhada pronta para **Android**, **Linux (Zorin OS)**, **macOS** e **iOS**

---

## 1. Intenção e Motivação

O **EdiPRO** já possui um editor de vídeo completo para Android (14 ferramentas + 9 motores reais de IA em ONNX do Hugging Face, 60 testes unitários). O usuário deseja **usar o EdiPRO no PC com Zorin OS hoje**, com interface verdadeiramente adaptada para desktop (mouse, teclado, arrastar-e-soltar, 3 painéis e ícone no menu do Zorin), **conseguir continuar a mesma edição entre celular Android e Zorin OS** (levando o projeto + mídias juntos), e já estruturar o código em uma arquitetura multiplataforma pronta para **macOS e iOS** no futuro sem duplicar o editor.

---

## 2. Restrições de Hardware e Ambiente (Zorin OS do Usuário)

Especificações reais fornecidas pelo usuário:
- **CPU:** Intel Core i3-1005G1 @ 1.20 GHz (10ª geração Ice Lake, 2 núcleos / 4 threads, AVX-512)
- **RAM:** **8,00 GB** (2667 MT/s)
- **GPU:** Intel UHD Graphics integrada (128 MB dedicados / memória compartilhada, sem CUDA NVIDIA)
- **Armazenamento:** 477 GB SSD (~342 GB livres)
- **Sistema:** Zorin OS 17 (Ubuntu 22.04 LTS, glibc 2.35) ou Zorin OS 18 (Ubuntu 24.04 LTS, glibc 2.39), ambiente GNOME (Wayland / X11)

### Decisões técnicas para rodar liso nos 8 GB RAM + i3 (escolhas de engenharia)
1. **Proteção contra travamento de RAM (Processo Worker Isolado para IAs ONNX):** *(escolha técnica)*
   - A interface do editor roda em uma JVM enxuta (`-Xmx1024m`).
   - Trabalhos pesados de IA ONNX (`SCNet`, `BiRefNet/RMBG`, `RIFE`, `Whisper`, `Real-ESRGAN/Swin2SR`, `Depth Anything V2`, `MossFormer2`) rodam em um **processo filho isolado** disparado do mesmo JAR (`--ai-worker <job.json>`), comunicando progresso via stdout e aceitando cancelamento imediato.
   - Benefícios: quando a IA termina, o Linux devolve **100% da memória nativa (glibc/ONNX)** ao sistema; e se um modelo pesado como `SCNet-Large` estourar RAM em 8 GB, apenas o worker encerra com aviso amigável — **o editor nunca fecha nem perde o projeto**. Além disso, checamos `/proc/meminfo` antes de iniciar `SCNet-Large` para avisar caso haja pouca RAM livre.
2. **Aceleração Intel Quick Sync (VA-API) com fallback automático:** *(escolha técnica)*
   - Detectar `/dev/dri/renderD128` + suporte `h264_vaapi` no `ffmpeg` do sistema.
   - Se funcionar, usar `h264_vaapi` na exportação MP4; caso contrário, cair automaticamente para `libx264 -preset veryfast -crf 20` sem erro.
3. **Preview fluido compatível com 2 núcleos (Paridade Android + Proxy 540p):** *(escolha técnica)*
   - Toggle `Proxy 540p` ativado por padrão: fluxo único leve de decodificação de vídeo via FFmpeg (máx. 540px com cache LRU em memória), exibindo ao vivo sequências já processadas por IA (Fundo IA, RIFE, Luz 3D, Upscale), matriz de cor 4×5 (`ColorMatrix`), luzes 3D arrastáveis, camadas/textos e Auto-Enquadramento, mais áudio multi-faixa via Java Sound.
   - Detalhes pesados por pixel (nitidez 3×3 *Unsharp Mask*, sobreposição de vídeo PIP sem pré-processamento e velocidade com rampa exata) são renderizados quadro a quadro com precisão máxima na exportação MP4.
4. **Compatibilidade garantida no Zorin OS 17 e Zorin OS 18 (zero erro de `GLIBC` e zero conflito com Java 11):** *(escolha técnica)*
   - O `.deb` empacota o Uber-JAR (`edipro-desktop.jar` com Compose Desktop + Skiko Linux x64 + ONNX Runtime Linux x64) em `/opt/edipro/` e declara **`Depends: openjdk-21-jre | openjdk-17-jre, ffmpeg`** (evitando `default-jre`, que no Zorin 17/Ubuntu 22.04 apontaria para Java 11 e conflitaria com `jvmTarget = 17`).

---

## 3. Abordagens Avaliadas e Decisão

| Abordagem | Trade-offs | Decisão |
|---|---|---|
| **1. Kotlin Multiplatform + Compose Multiplatform (`KMP + CMP`)** | Reaproveita 100% dos modelos, matemática DSP, 60 testes e a mesma API JVM do ONNX Runtime entre Android e Desktop; prepara `:shared-core` para futuro iOS/macOS; leve em RAM; gera `.deb` nativo. Exige extrair o código puro do `:app` Android para `:shared-core`. | **Escolhida pelo usuário** |
| **2. App Desktop separado em Python/Qt ou Tauri** | Duplica todo o código do editor e das 9 IAs; não atende iOS de forma unificada. | Descartada |
| **3. Reescrita completa em Flutter (Dart)** | Descarta toda a base Kotlin/Compose já validada e dificulta integração de 9 motores ONNX + vídeo nativo. | Descartada |

---

## 4. Arquitetura Multiplataforma (Módulos Gradle)

```text
edi-PRO/
├── shared-core/          # Kotlin Multiplatform (commonMain + jvmMain; pronto para iosMain)
│   ├── commonMain/       # 100% puro Kotlin (sem android.*, sem javax.*)
│   │   ├── model/        # EditorModels, SpeedAutomation, VolumeAutomation, ClipSplitHelper,
│   │   │                 # RelightModels, AutoCaptionModels, SmartCutModels, EnhanceModels, AutoReframeModels
│   │   ├── dsp/          # AudioDsp, WhisperAudioMath, WhisperBpeTokenizer, SmartCutAudioMath,
│   │   │                 # Relight3DMath, EnhanceImageMath, AutoReframeMath
│   │   └── storage/      # ProjectSerializer (JSON multiplataforma com exatamente as mesmas chaves atuais)
│   ├── jvmMain/          # Compartilhado entre Android e Desktop (Linux/macOS/Windows)
│   │   ├── io/           # Downloader HTTP atômico de modelos Hugging Face + empacotador portátil .edipro.zip
│   │   └── ort/          # Helpers comuns do ONNX Runtime JVM (opções seguras de RAM)
│   └── commonTest/       # Testes unitários compartilhados
│
├── app/                  # App Android existente (depende de :shared-core)
│                         # Mantém Media3 ExoPlayer/Transformer + ganha botão Exportar/Importar .edipro.zip!
│
└── desktopApp/           # App Desktop Compose Multiplatform (hoje: Zorin OS Linux x64; pronto p/ macOS)
    ├── ui/               # Estúdio Desktop 3 painéis + Tela Inicial de Projetos + Tema Zorin Dark
    ├── media/            # DesktopMediaEngine (FFmpeg/FFprobe proxy 540p, audio mix Java Sound, export VA-API/x264)
    ├── ai/               # Todos os 9 motores ONNX + modo --ai-worker isolado
    ├── state/            # DesktopEditorController (Estado reativo, Undo/Redo, Auto-Save em ~/.local/share/EdiPRO/)
    └── packaging/zorin/  # Gerador do pacote edipro-desktop_1.0.0_amd64.deb (ícone SVG/PNG + .desktop)
```

---

## 5. Intercâmbio Portável de Projetos (`.edipro.zip`) — Android ↔ Zorin OS

Decisão confirmada pelo usuário: **funcionar nos dois (Android e Zorin OS) já hoje**.

- **Formato `.edipro.zip` (implementado em `:shared-core` `jvmMain`):**
  - Contém `project.json` (com todas as faixas, cortes, velocidade, keyframes, legendas, cores, luz 3D, auto-enquadramento e marcadores de batidas) + pasta `media/` com cópia de todos os arquivos de vídeo, foto, áudio e cenários usados no projeto, referenciados por caminho relativo (`media/clip_001.mp4`, `media/audio_001.m4a`, etc.).
  - Ao **exportar** `.edipro.zip`, caches locais temporários de IA específicos do aparelho (como pastas de frames RIFE/cutout/depth ou WAVs temporários em `filesDir`) são omitidos de forma limpa para manter o pacote leve e sem caminhos quebrados.
  - Ao **importar** `.edipro.zip` (no Zorin OS ou no Android), o app extrai as mídias para a pasta do projeto local (`~/.local/share/EdiPRO/projects/<id>/media/` no PC ou `filesDir/projects/<id>/media/` no Android), reescreve automaticamente as URIs/caminhos para o local extraído e abre o projeto pronto para continuar editando (ou re-aplicar passes de IA pesados no destino).
- **UI nos dois apps:**
  - **Android (`ProjectsHomeScreen`):** botões **Importar `.edipro.zip`** no topo e ícone **Compartilhar/Exportar `.edipro.zip`** em cada card de projeto (usando SAF / `FileProvider`).
  - **Zorin OS (`DesktopProjectsHome`):** botões **Importar `.edipro.zip`** e **Exportar `.edipro.zip`** em cada card de projeto usando diálogo nativo do sistema.

---

## 6. Experiência e Interface Adaptada para Zorin OS (Desktop Studio)

### Visual e Integração com Zorin OS
- **Estética Zorin Dark:** superfícies escuras suaves (`#0F1117` fundo, `#171A22` painéis, `#202430` cards, bordas `#2D3342`, cantos `10dp`, destaques ciano/teal/âmbar/roxo).
- **Menu Iniciar do Zorin OS:** `/usr/share/applications/edipro.desktop` em **Som e Vídeo**, ícone vetorial limpo, `StartupWMClass=EdiPRO`.
- **Padrão XDG Linux:**
  - Projetos salvos automaticamente em `~/.local/share/EdiPRO/projects/`.
  - Modelos Hugging Face em `~/.local/share/EdiPRO/models/`.
  - Vídeos exportados por padrão em `~/Vídeos/EdiPRO/` (ou `~/Videos/EdiPRO/`).
- **Drag & Drop nativo do gerenciador de arquivos do Zorin (Nautilus):** arrastar `.mp4`, `.mkv`, `.mov`, `.webm`, `.jpg`, `.png`, `.mp3`, `.wav`, `.m4a` ou `.edipro.zip` direto na janela.

### Layout de Estúdio em 3 Painéis + Timeline Inferior
1. **Barra Superior (`48dp`):** `[← Projetos]` | Nome editável | Proporção (`9:16`, `16:9`, `1:1`, `4:5`) | Resolução (`720p`, `1080p`, `4K`) | Toggle `Proxy 540p` | Indicador de Auto-Save | Botão **`Exportar MP4`**.
2. **Painel Esquerdo (`230dp` — Biblioteca & Ferramentas):**
   - Botões rápidos (`+ Vídeo/Foto`, `+ Áudio`, `+ Texto`, `+ Camada`) + zona de Drag & Drop.
   - Menu vertical agrupado com todas as 14 ferramentas (sem rolagem horizontal apertada).
3. **Painel Central (Preview Interativo + Transporte):**
   - Canvas proporcional com luzes 3D arrastáveis, camadas/textos arrastáveis, `Antes/Depois`, barra de transporte desktop, **Sistema Universal de Chaves (`◆`)**, Desfazer/Refazer e Tela Cheia.
4. **Painel Direito (`330dp` — Inspetor da Ferramenta Ativa):**
   - Altura inteira disponível para sliders precisos no mouse, presets, progresso de download/IA e cancelamento.
5. **Painel Inferior (`235dp` — Timeline Multi-Faixa):**
   - Régua clicável com marcadores dourados de batidas (BPM), scroll horizontal + `Ctrl+Scroll` zoom, agulha arrastável, Faixa Principal, Faixa de Áudio (waveform) e Camadas Dinâmicas (incluindo `Legendas IA`).

### Atalhos de Teclado PC
`Espaço` (Play/Pause) · `S` / `Ctrl+B` (Dividir) · `F` (Congelar quadro) · `Delete` (Excluir) · `Ctrl+Z` / `Ctrl+Shift+Z` (Desfazer/Refazer) · `K` (Chave Universal `◆`) · `←` / `→` (`±100ms`, `Shift` `±1s`) · `Home`/`End` · `Ctrl+S` (Salvar) · `Ctrl+E` (Exportar MP4) · `+`/`-` (Zoom).

---

## 7. Escopo de Entrega e Publicação (Hoje)

### Metas
- **Módulo `:shared-core` (KMP)** com 100% dos modelos, matemática DSP/IA, serialização JSON e empacotamento `.edipro.zip`, consumido por `:app` (Android) e `:desktopApp` (Zorin OS), pronto para futuros targets macOS/iOS.
- **App Android (`:app`)** migrado para `:shared-core` + suporte a Exportar/Importar `.edipro.zip`, mantendo todos os 60+ testes passando.
- **App Desktop Zorin OS (`:desktopApp`)** completo com todas as ferramentas de edição, motor FFmpeg (Intel VA-API + fallback `libx264`), Java Sound multi-faixa, **todos os 9 motores de IA ONNX** em worker isolado, Drag-and-Drop, atalhos PC e auto-save.
- **Testes automatizados** rodando para `:shared-core`, `:app` e `:desktopApp` + workflow CI atualizado em `.github/workflows/`.
- **Publicação na GitHub Release `v1.0.0` (Latest):**
  - `edipro-desktop_1.0.0_amd64.deb` (instalador duplo-clique para Zorin OS 17 e 18)
  - `EdiPRO-android-debug.apk` (APK atualizado com as 5 novas IAs + troca `.edipro.zip` com o PC)

### Não-metas (para depois)
- Geração efetiva de `.dmg` (macOS) e `.ipa` (iOS) — requerem ambiente macOS, mas `:shared-core` já ficará estruturado para eles.
- Aceleração CUDA/ROCm (o PC alvo usa Intel UHD integrada).

### Anti-metas (inaceitáveis)
- Quebrar qualquer funcionalidade ou teste existente do Android.
- Travamento do Zorin OS por estouro dos 8 GB de RAM durante inferência ONNX.
- Erro de dependência Java 11 ou `GLIBC` ao instalar o `.deb` no Zorin OS 17 ou 18.
