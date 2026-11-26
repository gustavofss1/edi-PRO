# EdiPRO — Editor de Vídeo Profissional para Android

Editor de vídeo nativo Android (Kotlin + Jetpack Compose + Media3 Transformer + ONNX Runtime) com interface inspirada no CapCut: simples de entender e equipado com ferramentas profissionais.

## Recursos

- **Tela Inicial de Projetos Salvos:** lista todos os seus projetos salvos automaticamente com miniatura, duração, proporção, resolução e opções de **Novo Projeto**, **Abrir**, **Renomear**, **Duplicar** e **Excluir**.
- **Faixa Principal (topo da timeline):** adicione vídeos e fotos em sequência com miniaturas em strip e botão `+` direto na faixa.
- **Faixa de Áudio:** importe trilhas sonoras ou narrações com visualização de forma de onda e posicionamento livre na timeline.
- **Camadas Dinâmicas (`Nova Camada`):** cada camada criada adiciona sua própria linha na timeline com um botão `+` dedicado para inserir **Vídeo**, **Foto** ou **Texto** sobreposto ao vídeo principal, com suporte a arrastar, pinça (escala), rotação, opacidade, reordenação e visibilidade.
- **Recortar & Editar (`Dividir`, `Congelar`, `Duplicar`, `Excluir`):** divisão exata na agulha branca (preservando chaves de volume em ambas as metades), **Congelar** (captura a foto do momento exato em que o vídeo está parado e insere direto na faixa atual — Principal ou Camada), duplicar e excluir.
- **Texto com 90 Fontes Públicas e Gratuitas:** 90 fontes Google Fonts (SIL OFL / Apache-2.0) embutidas 100% offline, busca por nome, filtro por 7 categorias, seletor completo de cores (texto, contorno e fundo com paleta + matiz/opacidade), tamanho, alinhamento, negrito, itálico e sombra.
- **Sistema Universal de Chaves (`◆` ao lado de Desfazer/Refazer):**
  - Um único botão universal de chave (`◆+` / `◆−`, com setas `‹ ›` de navegação e toque longo para limpar) posicionado fora dos menus, ao lado de **Desfazer** e **Refazer**, que funciona automaticamente com todas as ferramentas compatíveis (**Volume Geral/Faixa/Objeto**, **Velocidade Geral/Clipe** e cada faixa do **Separador em 4 Faixas SCNet**).
- **Controle de Volume em 3 Níveis (`Geral`, `Faixa`, `Objeto`):** gráfico de curva interativo e interpolação automática suave entre chaves, tanto na pré-visualização quanto na exportação MP4.
- **IA de Voz do Hugging Face (`MossFormer2-SE-48K ONNX INT8`):**
  - Modelo neural full-band **48 kHz** (Alibaba ClearerVoice-Studio, Apache-2.0) hospedado em `ipsilondev/MossFormer2-SE-48K-ONNX` (~94 MB).
  - Baixa uma única vez do Hugging Face com barra de progresso e roda **100% offline** no celular via ONNX Runtime Android.
  - Inclui front-end DSP completo (Kaldi 60-mel fbank + deltas + STFT/ISTFT 1920 pontos), controle de intensidade Dry/Wet, realce de fala e comparação instantânea **Original vs Com IA**.
- **Efeitos de Voz (`Voz FX`):**
  - **Esquilo (fininho)** e **Gigante (grosso)** com mudança de pitch via WSOLA preservando a duração exata do vídeo (zero dessincronização), além de **Robô** (modulação em anel + ressonador metálico) e **Eco** (multi-tap hall), com controle de intensidade e prévia.
- **Separação em 4 Faixas com IA SCNet (`starrytong` — `4 Faixas`):**
  - Escolha entre **SCNet Celular 2.75s** (`t4t2k1m/yt-precount-scnet-tran-onnx`, 45 MB, ~560 MB de RAM — **recomendado para celulares como Galaxy S23**), **SCNet 11s** (`audiojs/scnet`, 12.9 MB, ~1.2 GB RAM) ou **SCNet-Large 11s** (`audiojs/scnet-large`, 45.1 MB, ~3.3 GB RAM, 12 GB+ RAM), todos rodando offline via ONNX Runtime.
  - Pipeline de **streaming direto em disco + leitura zero-copy de tensores + Modo Seguro Celular** (1 núcleo em baixa prioridade + pausas curtas entre blocos + botão Cancelar) para processar com segurança sem travar nem fechar o aplicativo.
  - Separa o arquivo selecionado em **Vocal, Bateria, Baixo e Outros**, permitindo escolher entre **substituir o áudio do arquivo pelas 4 faixas** ou **manter o áudio original + as 4 faixas**.
  - Mixer individual com volume (`0%–200%`), Mute/Solo e o **mesmo sistema de chaves (keyframes)** para automatizar o volume de cada uma das 4 faixas ao longo do vídeo (no preview e na exportação MP4).
- **Recorte Automático de Fundo com IA (`Fundo IA` — Chroma Key / Cenários até 30 fps):**
  - Escolha entre **BRIA RMBG-1.4** (`briaai/RMBG-1.4`, 42.3 MB) ou **BiRefNet-Lite** (`shozebDev/birefnet-lite-512-onnx`, 93.9 MB, MIT), rodando 100% offline via ONNX Runtime.
  - **Remove totalmente o plano de fundo** (estilo Chroma Key, sem fundo desfocado), mantendo a pessoa inteira e objetos segurados nas mãos, com suporte a vídeo em **12, 20, 24 ou 30 fps**.
  - Coloque a pessoa em outros cenários escolhendo **Transparente**, **Cenário (Foto)**, **Chroma / Cor** (Verde Chroma, Azul Chroma, etc.) ou toque em **Enviar para Camada** para posicionar a pessoa recortada por cima de qualquer outro vídeo de cenário na Faixa Principal.
- **Controle de Velocidade (`Velocidade`) & Aumentar FPS com IA (`FPS IA` — 30 / 60 / 120 fps):**
  - Ajuste de `0.1x` até `4.0x` (Geral ou Clipe) com curvas usando o botão universal de chaves `◆`, mais câmera lenta suave via **RIFE ONNX**.
  - **Botão dedicado `FPS IA` (sem precisar de câmera lenta):** eleva qualquer vídeo em velocidade normal para **30 fps**, **60 fps** ou **120 fps** gerando quadros intermediários por fluxo óptico (`RIFE v4.17 Lite` 11 MB / `RIFE v4.26 Full` 23 MB), com exportação real em 30 / 60 / 120 fps no MP4.
- **Exportação Real em MP4:** renderização acelerada por hardware via AndroidX Media3 Transformer em `720p`, `1080p` ou `4K` (`9:16`, `16:9`, `1:1`), salvando em `Movies/EdiPRO/`.

## Como compilar o APK

```bash
./gradlew testDebugUnitTest assembleDebug
```

O APK gerado fica em `app/build/outputs/apk/debug/app-debug.apk` (e também é gerado automaticamente via GitHub Actions a cada push).
