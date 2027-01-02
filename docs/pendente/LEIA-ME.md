# Trabalho pendente (partículas, luz e profundidade)

Estado salvo em `claude/pensive-euler-4v520j`. Tudo o que está no código foi testado:
524 testes passaram e a demo ponta a ponta também.

Uma revisão independente confirmou três problemas. As correções começaram, mas
**ainda não foram conferidas**, por isso estão aqui como patches, fora do código:

1. `tamanho-copias-do-mesmo-video.patch`: correção commitada, falta conferir.
   - Problema: quando o mesmo vídeo aparece duas vezes na linha do tempo, o tamanho
     do efeito preso na mão podia ser medido na cópia errada.
   - Correção: usa só o clipe clicado e as partes dele.
2. `profundidade-carga-em-segundo-plano.patch`: correção commitada, falta conferir.
   - Problema: a leitura antecipada do mapa antigo de 8 bits podia travar em caso
     raro, e no Android rodava com prioridade baixa.
   - Correção: ela passa a ser só melhor esforço.
3. `luz-ceu-com-profundidade-INCOMPLETO.patch`: **incompleto**, foi interrompido no meio.
   - Problema 1: com mapa de profundidade, um efeito solto sobre o céu acende o céu.
   - Problema 2: a luz na parede dá um pulo quando o efeito cruza a borda do dedo.

Para retomar: aplicar cada patch (`git am` nos dois primeiros), terminar o terceiro,
rodar os testes completos e a demo ponta a ponta.

Limites conhecidos, anteriores a este trabalho:
- A reprodução da prévia roda a 2-4 fps.
- A exportação leva cerca de 0,8 s por quadro.
- O rastreamento e a luz 3D das partículas existem só no desktop.
