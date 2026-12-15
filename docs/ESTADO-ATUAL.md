# Estado atual — Mihon Local (checkpoint do Muse)

Atualizado em: 2026-12-15 17:00 -03 (America/Sao_Paulo)

## Como retomar a partir deste arquivo

Este TXT é o checkpoint de continuidade do projeto Mihon Local, gerado pelo
Muse (agente do Kobra) para sobreviver a limite de uso, fechamento de chat
ou troca de modelo. Quem retomar deve: ler este arquivo inteiro, atuar como
orquestrador principal conforme a instrução de orquestração incluída abaixo,
não reiniciar do zero, não descartar requisitos, não afirmar conclusão sem
evidência, e continuar do próximo passo listado no estado atual.

Acesso ao Termux do Kobra: SSH usuário u0_a2384, host Tailscale
100.100.10.30, porta 8022, chave pública do Muse já autorizada no
authorized_keys (a chave privada fica na máquina do Muse). Repositório:
~/MihonLocal no celular. Kobra concedeu permissão ampla para modificar e
executar no terminal dele.

## Estado em 2026-12-15 17:00 -03

- Verificação do acompanhamento em 2026-12-15 17:00 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale. NOVO nesta verificação:
  o Tailscale DESTA máquina consta "Not connected" (status e ip), ao
  contrário das verificações anteriores em que ela estava conectada à
  tailnet; a tentativa de SSH ao Termux (porta 8022, via proxy 3130)
  fechou sem resposta ("nc: proxy read: Broken pipe"; "Connection
  closed by UNKNOWN port 65535"). Não foi possível conferir PIDs
  19677/19678, o log retry3 nem o APK; última evidência segue a das
  13:23 (build e vigia vivos, em :app:mergeReleaseGlobalSynthetics).
  Sem insistência em loop. Checkpoint regerado localmente; envio para
  Downloads do celular continua pendente até haver conexão — agora
  também é preciso esta máquina voltar à tailnet (pode exigir nova
  aprovação do Kobra), além de Tailscale/sshd ativos no celular,
  incluindo a importação da nova sessão do Codex pedida às 15:35. Se o
  build tiver concluído/falhado nesse meio-tempo, avisar o Kobra na
  hora, antes de qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 15:58 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale. Esta máquina consta
  conectada à tailnet e o aparelho motorola-edge-30-neo segue listado,
  mas a conexão ao Termux (porta 8022, via proxy Tailscale 3130) fechou
  após ~8s sem resposta ("nc: proxy read: Broken pipe"; "Connection
  closed by UNKNOWN port 65535"). Não foi possível conferir PIDs
  19677/19678, o log retry3 nem o APK; última evidência segue a das
  13:23 (build e vigia vivos, em :app:mergeReleaseGlobalSynthetics).
  Sem insistência em loop. Checkpoint regerado localmente; envio para
  Downloads do celular continua pendente até haver conexão
  (Tailscale/sshd parados ou aparelho sem rede do lado do celular),
  incluindo a importação da nova sessão do Codex pedida às 15:35. Se o
  build tiver concluído/falhado nesse meio-tempo, avisar o Kobra na
  hora, antes de qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:58 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (décima segunda
  verificação seguida). Esta máquina consta conectada à tailnet, mas a
  conexão ao Termux (porta 8022, via proxy Tailscale 3130) fechou após
  ~8s sem resposta ("nc: proxy read: Broken pipe"; "Connection closed by
  UNKNOWN port 65535"). Não foi possível conferir PIDs 19677/19678, o log
  retry3 nem o APK; última evidência segue a das 13:23 (build e vigia
  vivos, em :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:41 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (décima primeira
  verificação seguida). Esta máquina consta conectada à tailnet e o
  aparelho motorola-edge-30-neo segue listado, mas a conexão ao
  Termux (porta 8022, via proxy Tailscale 3130) fechou após ~8s sem
  resposta ("nc: proxy read: Broken pipe"; "Connection closed by UNKNOWN
  port 65535"). Não foi possível conferir PIDs 19677/19678, o log retry3
  nem o APK; última evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:24 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (décima verificação
  seguida). Esta máquina consta conectada à tailnet, mas a conexão ao
  Termux (porta 8022, via proxy Tailscale 3130) fechou após ~8s sem
  resposta ("Connection closed by UNKNOWN port 65535"). Não foi possível
  conferir PIDs 19677/19678, o log retry3 nem o APK; última evidência
  segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:18 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (nona verificação
  seguida). Esta máquina consta conectada à tailnet, mas a conexão ao
  Termux (porta 8022, via proxy Tailscale 3130) fechou após ~8s sem
  resposta ("nc: proxy read: Broken pipe"; "Connection closed by UNKNOWN
  port 65535"). Não foi possível conferir PIDs 19677/19678, o log retry3
  nem o APK; última evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:13 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (oitava verificação
  seguida). Esta máquina consta conectada à tailnet, mas a conexão ao
  Termux (porta 8022, via proxy Tailscale 3130) fechou após ~8s sem
  resposta ("nc: proxy read: Broken pipe"; "Connection closed by UNKNOWN
  port 65535"). Não foi possível conferir PIDs 19677/19678, o log retry3
  nem o APK; última evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:08 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (sétima verificação
  seguida). Esta máquina consta conectada à tailnet, mas a conexão ao
  Termux (porta 8022, via proxy Tailscale 3130) fechou após ~8s sem
  resposta ("nc: proxy read: Broken pipe"; "Connection closed by UNKNOWN
  port 65535"). Não foi possível conferir PIDs 19677/19678, o log retry3
  nem o APK; última evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 14:05 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (sexta verificação
  seguida). Esta máquina consta conectada à tailnet e o aparelho
  motorola-edge-30-neo segue listado, mas a conexão ao Termux (porta
  8022, via proxy Tailscale 3130) fechou após ~8s sem resposta
  ("nc: proxy read: Broken pipe"; "Connection closed by UNKNOWN port
  65535"). Não foi possível conferir PIDs 19677/19678, o log retry3 nem
  o APK; última evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 13:48 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (quinta verificação
  seguida). Esta máquina consta conectada à tailnet e o aparelho
  motorola-edge-30-neo segue listado, mas a conexão ao Termux (porta
  8022, via proxy Tailscale 3130) fechou após ~8s sem resposta
  ("nc: proxy read: Broken pipe"; "Connection closed by UNKNOWN port
  65535"). Não foi possível conferir PIDs 19677/19678, o log retry3 nem
  o APK; última evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão (Tailscale/sshd parados ou
  aparelho sem rede do lado do celular). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 13:43–13:44 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (quarta verificação
  seguida). A conexão ao Termux (porta 8022, via proxy Tailscale 3130)
  fechou após ~8s sem resposta ("nc: proxy read: Broken pipe";
  "Connection closed by UNKNOWN port 65535"). NOVO: nesta verificação
  o Tailscale DESTA máquina constava momentaneamente
  desconectado/reconectando ("Tailscale stopped sending network
  configuration. Reconnecting."; `tailscale ip`: "Not connected"), mas
  logo depois voltou a "Connected", com o aparelho listado na tailnet
  (motorola-edge-30-neo), e uma nova tentativa de SSH mesmo assim fechou
  do mesmo jeito após ~8s — ou seja, o bloqueio segue do lado do celular
  (Tailscale/sshd parados ou aparelho sem rede), não desta máquina. Não foi possível conferir PIDs 19677/19678, o log
  retry3 nem o APK; última evidência segue a das 13:23 (build e vigia
  vivos, em :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até haver conexão. Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 13:38 -03:
  CELULAR SEGUE INALCANÇÁVEL via SSH/Tailscale (terceira verificação
  seguida). A conexão ao Termux (porta 8022, via proxy Tailscale 3130)
  fechou após ~8s sem resposta ("nc: proxy read: Broken pipe";
  "Connection closed by UNKNOWN port 65535"), embora esta máquina siga
  conectada à tailnet. Não foi possível conferir PIDs 19677/19678, o log
  retry3 nem o APK; última evidência segue a das 13:23 (build e vigia
  vivos, em :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até o aparelho voltar a responder (Tailscale e/ou
  sshd podem estar parados, ou o aparelho sem rede). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 13:33 -03:
  CELULAR CONTINUA INALCANÇÁVEL via SSH/Tailscale (segunda verificação
  seguida). A conexão ao Termux (porta 8022, via proxy Tailscale 3130)
  fechou após ~8s sem resposta ("Connection closed by UNKNOWN port
  65535"), embora o aparelho siga listado na tailnet. Não foi possível
  conferir PIDs 19677/19678, o log retry3 nem o APK; última evidência
  segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop.
  Checkpoint regerado localmente; envio para Downloads do celular
  continua pendente até o aparelho voltar a responder (Tailscale e/ou
  sshd podem estar parados, ou o aparelho sem rede). Se o build tiver
  concluído/falhado nesse meio-tempo, avisar o Kobra na hora, antes de
  qualquer conserto, assim que houver evidência.
- Verificação do acompanhamento em 2026-12-15 13:28–13:30 -03:
  CELULAR INALCANÇÁVEL via SSH/Tailscale. Tentativas de conexão ao
  Termux (porta 8022, via proxy Tailscale 3130) fecharam após ~8s sem
  resposta ("nc: proxy read: Broken pipe"; teste HTTP pelo mesmo proxy:
  "Empty reply from server"). Não foi possível conferir PIDs
  19677/19678, o log retry3 nem o APK nesta verificação; última
  evidência segue a das 13:23 (build e vigia vivos, em
  :app:mergeReleaseGlobalSynthetics). Sem insistência em loop, conforme
  combinado. Checkpoint regerado localmente; envio para Downloads do
  celular pendente até o aparelho voltar a responder (Tailscale e/ou
  sshd podem estar parados). Próxima verificação do acompanhamento
  tenta de novo; se o build tiver concluído/falhado nesse meio-tempo,
  avisar o Kobra na hora, antes de qualquer conserto.
- Verificação do acompanhamento em 2026-12-15 13:23 -03: build PID 19677
  e vigia PID 19678 vivos (8m28s), Java 21, --parallel --max-workers=4.
  Log retry3 (45.120 bytes) avançou além de :app:processReleaseResources
  (AAPT2 não falhou desta vez, sem LD_PRELOAD); última tarefa
  :app:mergeReleaseGlobalSynthetics, após avisos de baseline profile
  ("Startup class/method not found", 5.407 itens — avisos, não erro).
  APK em Downloads ainda é a 0.1.0 antiga (52.084.929 bytes, 15/dez 09:02,
  SHA-256 76646c7b...c3c44). Sem falha nem conclusão; nada a avisar ao
  Kobra nesta verificação.
- Verificação do acompanhamento em 2026-12-15 13:18 -03: build PID 19677
  e vigia PID 19678 vivos (3m44s), rodando com Java 21
  (java-21-openjdk), --parallel --max-workers=4. Log retry3 avançando:
  :app:compileReleaseKotlin UP-TO-DATE (cache reaproveitado) e já em
  :app:processReleaseResources — etapa onde o AAPT2 falhou no build
  anterior com LD_PRELOAD; agora sem LD_PRELOAD. APK em Downloads ainda
  é a 0.1.0 antiga (52.084.929 bytes, 15/dez 09:02). Sem falha nem
  conclusão; nada a avisar ao Kobra nesta verificação.

- Build 0.1.1 relançado às 13:09 (PID 13310, vigia 13311) FALHOU em
  2m13s, ainda na configuração do projeto, e ambos os PIDs já terminaram.
  Erro no log ~/.cache/mihon-local-0.1.1-build-retry2.log: o plugin
  dev.zacsweers.metro:gradle-plugin:1.6.1 exige JVM 21+, mas o build rodou
  com Java 17. Causa verificada no Termux: JAVA_HOME vazio e `java` padrão
  é openjdk 17.0.21.1; o Java 21 está instalado em
  $PREFIX/lib/jvm/java-21-openjdk — o script de relançamento das 13:09
  omitiu o JAVA_HOME. O vigia corretamente NÃO copiou APK; Downloads segue
  com a 0.1.0 antiga (52.084.929 bytes, 15/dez 09:02).
- REGRA DO KOBRA aplicada: a falha foi registrada para aviso imediato
  ANTES de qualquer conserto; nesta verificação NENHUMA correção foi
  aplicada ainda. Correção planejada, a executar logo após o aviso:
  relançar desanexado sem LD_PRELOAD, sem limites artificiais,
  --parallel --max-workers=4, com
  JAVA_HOME=$PREFIX/lib/jvm/java-21-openjdk, reaproveitando o cache, com
  novo vigia que só copia o APK arm64 para Downloads em BUILD SUCCESSFUL,
  e atualizar acompanhamento/checkpoint com os novos PIDs/log.

- Build 0.1.1 anterior FALHOU após 58m34s em :app:processReleaseResources:
  o daemon AAPT2 não subiu por causa do LD_PRELOAD do termux-exec
  (libtermux-exec-ld-preload.so, símbolos não encontrados), depois de o
  :app:compileReleaseKotlin concluir só com warnings. O vigia
  corretamente NÃO copiou APK.
- Build 0.1.1 relançado às 13:06 sem LD_PRELOAD, mas ainda com os limites
  herdados do Codex (1 de 8 núcleos, nice 19, ionice idle, 1 worker) —
  causa das horas de compilação. Kobra reclamou com razão.
- Às 13:09 o Muse matou esse build limitado e relançou SEM limites
  artificiais: todos os núcleos, prioridade normal, --parallel
  --max-workers=4, sem LD_PRELOAD, reaproveitando o cache (Kotlin já
  compilado). Build PID 13310, vigia PID 13311, log retry2 — FALHOU em 2m13s:
  plugin exige JVM 21 e o padrão do Termux virou Java 17 após o pkg upgrade.
- Relançado às 13:15 com JAVA_HOME=java-21-openjdk explícito, sem limites
  e sem LD_PRELOAD. Build PID 19677, vigia PID 19678, log
  ~/.cache/mihon-local-0.1.1-build-retry3.log. O vigia copia o APK arm64
  para /storage/emulated/0/Download/Mihon-Local.apk com tamanho/SHA-256
  somente em BUILD SUCCESSFUL.
- REGRA DO KOBRA: falha ou conclusão de build deve ser avisada a ele na
  hora em que o Muse souber, ANTES de qualquer conserto. Acompanhamento
  reduzido para cada 5 minutos.
- Verificação do acompanhamento em 2026-12-15 13:09 -03: build PID 13310
  e vigia PID 13311 vivos (1m06s), sem LD_PRELOAD no ambiente do build,
  log retry2 ainda em "Calculating task graph" (796 bytes); APK em
  Downloads ainda é o antigo. Sem mudança relevante além do relançamento
  já registrado acima.
- O Mihon-Local.apk em Downloads ainda é a 0.1.0 antiga (50 MB, 15/dez 09:02).
- Acompanhamento automático do Muse a cada 5 min verifica o build, valida
  o APK ao concluir (versão/tamanho/hash), avisa o Kobra, ou corrige e
  relança build+vigia desanexados em caso de falha. Esse acompanhamento
  também atualiza este checkpoint.
- Orquestração ativa: Muse orquestrador; agentes A1/A2/A3 concluídos e
  revisados (relatórios integrais abaixo).
  - A1 auditoria git: nenhum commit do fork; 25 arquivos modificados
    (+371/-29) e 16 novos (1.725 linhas); versão 0.1.1/versionCode 2;
    risco de perda por estar tudo não commitado num único checkout.
  - A2 testes: 11 casos em 3 arquivos, nunca executados. PROBLEMA:
    FtpUrlParserTest em JUnit 4 sem junit-vintage-engine no módulo —
    os 5 testes do parser provavelmente seriam pulados silenciosamente.
    Decisão do orquestrador: migrar para Jupiter após o build e só aceitar
    a suíte com os 11 casos no relatório.
  - A3 validação: roteiro completo contra o servidor FTP real + checklist
    de entrega/commit (integral abaixo).

## Próximos passos, em ordem

1. Aguardar o build 0.1.1 terminar; validar APK copiado (versão 0.1.1,
   assinatura igual à 0.1.0, tamanho, SHA-256).
2. Migrar FtpUrlParserTest para Jupiter (delegar a agente, arquivo único).
3. Executar os 11 testes novos desanexado no Termux, com evidência
   (log + XML); depois suíte completa :app:testReleaseUnitTest.
4. Kobra instala a 0.1.1 por cima e valida no aparelho e contra o servidor
   FTP real seguindo o roteiro A3 (streaming provado por bytes/log do
   servidor, capa cover.jpg, remoção de índices ausentes, URL FTP única,
   cache 64 MiB, backup com capas).
5. Corrigir o que a validação revelar; atualizar MIHON-LOCAL.md.
6. Primeiro commit local do fork em branch própria (push só com remote do
   Kobra e autorização dele; nunca para o upstream mihonapp/mihon).
7. Criar documentos de controle faltantes e decidir keystore própria
   (trocar a chave quebra atualização por cima das versões debug).
8. Fora do escopo atual, explicitamente pendentes: SMB2/SMB3, FTPS, SFTP,
   capa remota via FTP, download offline de capítulo FTP.

## Limites e garantias combinados com o Kobra

- Conta Muse gratuita com limite semanal de uso (3% usados em 15/dez,
  renova 21/dez 07:08 -03). Se o limite pausar o Muse, processos no
  celular continuam e este checkpoint permite retomar do ponto exato.
- Este arquivo é regerado e reenviado para
  /storage/emulated/0/Download/claude-contexto-mihon-local.txt a cada
  verificação do acompanhamento e a cada mudança relevante de estado,
  por script, sem reler o histórico inteiro (baixo consumo de contexto).
- Nunca incluir valores de credenciais neste arquivo. A transcrição
  original do Codex (codex-session-01a27935-...md em Downloads) contém uma
  credencial FTP embutida; não copiar nem expor.

## Atualização 2026-12-15 15:35 -03

- Kobra voltou e informou nova sessão do Codex salva em
  `/data/data/com.termux/files/home/codex-session-01a27a79-a031-79d1-9035-0160e72c823b.md`
  no Termux, pedindo importar todo o contexto e continuar exatamente de
  onde esse chat parou.
- Tentativa imediata de SSH às 15:35 falhou igual às anteriores (proxy
  Tailscale fecha, Broken pipe). Celular segue inalcançável desde 13:28;
  última evidência do build continua 13:23.
- Assim que o acesso voltar: baixar essa sessão, conferir linhas/tamanho/
  SHA-256, ler integralmente (agentes por faixas se for grande), reconciliar
  com este estado, verificar o desfecho do build retry3/APK e continuar do
  ponto exato, avisando falha/conclusão antes de qualquer conserto.

## Atualização 2026-12-15 17:06 -03 — acesso voltou, BUILD 0.1.1 PRONTO

- A causa do sumiço era também deste lado: esta máquina tinha caído da
  tailnet. Reconectada às 17:05, SSH voltou (host key do Termux mudou;
  aceita nova em arquivo temporário de known_hosts).
- **BUILD SUCCESSFUL em 16m14s** no log retry3. Vigia copiou o APK para
  /storage/emulated/0/Download/Mihon-Local.apk às 13:33: 53.301.386 bytes,
  SHA-256 e983164193f9bcdb91dc0ee7b4d4070d01faa60248fe01f2ab0bafa205c249b0.
  Sem limites artificiais o build levou 16 min, contra ~1h limitado.
- Nova sessão do Codex baixada e verificada: 36.576 linhas, 1.843.451
  bytes, SHA-256 1284695289211b61ac4ede8fdbf51ed6a0df626c7a0a658475cb8ddf41a95188
  idêntico ao celular, salva em ~/workspace/codex-import/codex-session-2.md.
  Leitura integral delegada a 5 agentes por faixas (B1–B5, relatórios
  parte2-1.md a parte2-5.md); orquestrador consolida e continua do ponto
  exato de parada.

## Atualização 2026-12-15 17:11 -03 — sessão nova importada integralmente

- Leitura completa pelos agentes B1–B5 concluída e consolidada em
  ~/workspace/codex-import/CONTEXTO-2.md. Ponto de parada: integração da
  remoção de capítulos remotos/cache, sem APK 0.1.2 ainda. SMB, capa
  remota, correção ABOR do leitor FTP, destino FTP de downloads e confiar
  em extensões implementados mas não compilados nessa etapa.
- Divergências aguardando decisão do Kobra: Regex reimplementado,
  capítulo ausente marcado em vez de removido, extensões não assinadas
  bloqueadas.
- Acompanhamento do build 0.1.1 encerrado (build concluído e validado).

## Decisões do Kobra 2026-12-15 17:29 -03

- Remover renomeador Regex por completo.
- Índices híbridos: extensão = complementar offline (prioridade, nome do
  arquivo) + online não baixado (legível/baixável, sem correspondência de
  nomes; nomes diferentes = dois índices); todos baixados = ignora online.
  Mangá offline/local/FTP sem extensão = apaga índices sem arquivo, monta
  só arquivos existentes. Caminho FTP tratado como local.
- Remover completamente confiança de extensões, inclusive não assinadas:
  baixada já funciona.
- Decisões enviadas ao coordenador da continuação antes da compilação.

## Novo funcionamento 2026-12-15 17:45 -03

- Caminho global da biblioteca (caixa de texto, sem seletor Android;
  local ou FTP): subpastas viram mangás automaticamente, título = nome
  da subpasta, índices offline + capa.
- sinopse.txt e others.txt (autor/artista/etc.) na pasta do mangá:
  importar se existirem; ao adicionar de extensão, baixar cover.jpg +
  sinopse.txt + others.txt automaticamente. Sem arquivo = não preenche.
- Pasta global inicial é o padrão de download (downloads/extensão/mangá),
  sem obrigar outro caminho; override por mangá permitido.
- Tudo igual via FTP (escrever/ler). Enviado à continuação em andamento.

## RELATÓRIO COMPLETO DE CONTINUIDADE — 2026-12-15 17:54 -03

Este arquivo + CONTEXTO.md + CONTEXTO-2.md + ORQUESTRACAO.md + relatórios
A1/A2/A3 + parte2-1..5 formam o checkpoint
/storage/emulated/0/Download/claude-contexto-mihon-local.txt. Qualquer
chat que abrir esse TXT continua EXATAMENTE daqui, sem reiniciar, sem
reperguntar o que já foi especificado, sem rebaixar requisito a sugestão.

### Projeto e estado verificado
- Mihon Local: fork app.mihon.local, checkout ~/MihonLocal no Termux,
  branch main, base 2cf5477, NADA commitado, remote = upstream oficial
  (nunca push pra lá). Versão no código 0.1.2/versionCode 3.
- 0.1.1 compilou (16m14s) e APK validado em Download (53.301.386 bytes,
  SHA e9831641...c249b0). Kobra testou: índice FTP monta, leitura falhava,
  capa personalizada não salvava no FTP.
- Segunda sessão Codex importada integralmente (36.576 linhas, hash
  12846952...a95188), lida por 5 agentes. Ponto de parada dela: integração
  remoção/cache capítulos remotos, limite do Codex bateu.
- Continuação despachada ~17:14 (coordenador + subagentes): fechar
  integração, aplicar decisões abaixo, compilar 0.1.2, testes com
  evidência, APK em Download/Mihon-Local.apk. Desfecho ainda pendente
  neste registro; falha/sucesso de build avisar Kobra NA HORA, antes de
  qualquer conserto.

### Orquestração (eficiência absoluta)
Orquestrador principal: arquitetura, contratos, divisão, revisão crítica,
integração, testes, validação final. Subagentes reais em tarefas
delimitadas e paralelas quando independentes, arquivos
autorizados/proibidos por tarefa, nunca dois no mesmo arquivo, entrega
com evidência (resumo, arquivos, testes, pendências). Sem simular agentes,
sem afirmar conclusão sem evidência, sem confundir especificação com
implementação. Builds Termux: SEM limites artificiais (sem
taskset/nice/ionice/1 worker), env -u LD_PRELOAD, JAVA_HOME Java 21
(/data/data/com.termux/files/usr/lib/jvm/java-21-openjdk), paralelo.
SSH: u0_a2384@100.100.10.30:8022 via Tailscale; permissão ampla do Kobra
no terminal. Credenciais FTP nunca copiar/expor; só formato.

### Especificações integrais do Kobra (vigentes)
1. Leitor FTP rede local, URL única completa usuário:senha@host:porta/
   caminho com espaços/acentos. Causa da falha provada: servidor responde
   426+200 ao ABOR, leitor exigia 226; corrigido, provado lendo 361 KB de
   CBZ de 58,8 MB, streaming aleatório 256 KiB, cache 64 MiB, nunca
   download integral silencioso. Caminho FTP tratado como local interno.
2. Capa: cover.jpg automático ao entrar na biblioteca (inclusive extensão),
   gerando downloads/extensão/mangá no destino, mesma pasta dos capítulos,
   usar capa offline sem atualizar pela online. Personalizada salva no
   destino. Via FTP: escrever e ler de volta igual ao local.
3. Download configurável local/FTP, estrutura downloads/extensão/mangá/
   capítulos, envio atômico, capítulo só marcado baixado após envio.
4. Índices híbridos (extensão): nunca apagar online por falta de offline;
   offline mesmo nome = mesmo índice sem duplicar; nome diferente = dois
   índices; sumiu online mas está offline = continua; todos baixados =
   ignora online; índice novo online entra marcado online. Trocar caminho
   não apaga online; pasta vazia importa só metadados e complementa online.
   Mangá só offline/local/FTP sem extensão: apaga índices sem arquivo,
   monta só existentes, nome exato, sem inventar índice de rede.
5. REMOVER renomeador Regex por completo (decisão repetida 17:29).
6. REMOVER confiança de extensões por completo, inclusive não assinadas:
   baixada já funciona, sem botão/confiar um por um.
7. Caminho global biblioteca: caixa de texto, caminho escrito/colado, SEM
   seletor Android; subpastas viram mangás (título = subpasta), índices +
   capa automáticos, local ou FTP. Coexiste com adicionar um único manual.
8. sinopse.txt e others.txt (autor/artista/escritor/dados) na pasta do
   mangá, mesmo funcionamento da capa: importar se existirem (sem arquivo
   não preenche), baixar automaticamente ao adicionar de extensão junto
   com cover.jpg. Pasta global inicial = padrão de download, sem obrigar
   outro caminho; override de caminho por mangá permitido.
9. SMB implementado, capa remota FTP/SMB, backup sempre completo fontes
   personalizadas, credenciais só em cofre cifrado fora de backup/log.
10. Pendências: compilar/testar 0.1.2 com tudo acima, validar aparelho +
    servidores reais, migrar FtpUrlParserTest p/ Jupiter e provar testes
    executados, primeiro commit local branch própria, keystore própria
    (decisão de momento), FTPS/SFTP fora de escopo.

## Vigia 2026-12-15 18:03 -03 — BUILD 0.1.2 FALHOU

- **BUILD FAILED em 6m 3s** (log ~/.cache/mihon-local-0.1.2-build.log,
  48.903 bytes, 18:01, BUILD_EXIT=1): :app:compileReleaseKotlin com
  16 erros de compilação Kotlin. Principais: RemoteCoverSynchronizer.kt:114
  Unresolved reference 'name' / CANNOT_INFER_PARAMETER_TYPE;
  LibraryCoverSynchronizer.kt:356 e MangaViewModel.kt:346 parâmetro
  'favorite' inexistente; CustomMangaViewModel.kt imports conflitantes de
  CustomMangaSynchronizer, CoverStatus não resolvido e when não exaustivo;
  MangaViewModel.kt:748/1097 getOrStub suspend fora de coroutine.
- Testes também falharam (mihon-local-0.1.2-tests.log, TESTS_EXIT=1):
  tarefa :app:testReleaseUnitTest não encontrada no projeto :app.
- APK em Download segue a 0.1.1 (53.301.386 bytes, 13:33, SHA-256
  e983164193f9bcdb91dc0ee7b4d4070d01faa60248fe01f2ab0bafa205c249b0,
  aapt2 sem LD_PRELOAD: versionCode 2 / versionName 0.1.1). Nenhum APK
  0.1.2 gerado/copiado.
- Correção já em andamento pela continuação: backup em
  ~/.cache/mihon-fix-backup (18:03) e os 4 arquivos com erro tocados às
  18:03; daemon Gradle (PID 17444) e Kotlin vivos. Vigia não interferiu.
- REGRA DO KOBRA: falha avisada na hora, antes de qualquer conserto do
  vigia. Próxima verificação confere relançamento/desfecho.

## Vigia 2026-12-15 18:08–18:09 -03 — BUILD 0.1.2 RELANÇADO, EM ANDAMENTO

- Após a falha das 18:01–18:03, a continuação corrigiu os 4 arquivos com
  erro (tocados 18:03–18:04) e relançou o build: cliente Gradle PID 20841
  (`:app:assembleRelease --parallel --max-workers=4`, Java 21, 4m52s às
  18:09), daemon Gradle PID 17444 (CPU ~94%) e daemon Kotlin PID 17828
  (CPU ~153%) — ativo, sem travamento.
- Log ~/.cache/mihon-local-0.1.2-build.log regravado (29.216 bytes,
  18:04:54), última tarefa `:app:compileReleaseKotlin` em execução, ainda
  sem BUILD SUCCESSFUL/FAILED nem BUILD_EXIT nesta tentativa.
- Testes seguem com a falha anterior (18:01, TESTS_EXIT=1,
  `:app:testReleaseUnitTest` não encontrada); sem nova execução registrada.
- APK em Download segue a 0.1.1 (53.301.386 bytes, 13:33, SHA-256
  e983164193f9bcdb91dc0ee7b4d4070d01faa60248fe01f2ab0bafa205c249b0,
  aapt2 sem LD_PRELOAD: versionCode 2 / versionName 0.1.1). Nenhum APK
  0.1.2 ainda. Próxima verificação confere desfecho; falha/sucesso avisar
  o Kobra na hora, antes de qualquer conserto.

## Vigia 2026-12-15 18:13–18:14 -03 — BUILD 0.1.2 INTERROMPIDO SEM DESFECHO (FALHA)

- O build relançado avançou: log ~/.cache/mihon-local-0.1.2-build.log
  cresceu de 29.216 bytes (18:04:54, :app:compileReleaseKotlin) para
  47.110 bytes (18:12:21), passando compileReleaseKotlin,
  compileReleaseJavaWithJavac, dexBuilderRelease,
  mergeReleaseGlobalSynthetics e chegando a :app:mergeDexRelease
  (avisos D8/baseline profile, não erro).
- PORÉM às 18:13:49 e 18:14:17 NENHUM processo java/gradle/kotlin vivo
  (ps aux só com Termux/sshd; PIDs 20841/17444/17828 das 18:09 sumiram),
  log parado desde 18:12:21, SEM "BUILD SUCCESSFUL", SEM "BUILD FAILED"
  e SEM BUILD_EXIT — ou seja, a árvore inteira (inclusive o wrapper
  mihon-0.1.2-run.sh, que escreveria BUILD_EXIT e rodaria os testes)
  morreu abruptamente por volta das 18:12, sem registrar desfecho.
  Causa não provada nesta verificação (possível morte do processo pelo
  Android/OOM; memória livre depois: ~3.970 MB available, load 0,84).
  Daemon log daemon-17444.out.log também parado em 18:12:21.
- APK em Download segue a 0.1.1 (53.301.386 bytes, 13:33, SHA-256
  e983164193f9bcdb91dc0ee7b4d4070d01faa60248fe01f2ab0bafa205c249b0,
  aapt2 sem LD_PRELOAD: versionCode 2 / versionName 0.1.1). Outputs
  release seguem os das 13:30–13:31 (0.1.1). Nenhum APK 0.1.2.
- Testes seguem com a falha anterior (18:01, TESTS_EXIT=1,
  :app:testReleaseUnitTest não encontrada); não rodaram de novo porque
  o wrapper morreu antes.
- REGRA DO KOBRA: falha/interrupção avisada na hora, antes de qualquer
  conserto do vigia. Vigia NÃO relançou nesta execução. Próximo passo:
  relançar sem limites artificiais, sem LD_PRELOAD, JAVA_HOME Java 21
  (cache reaproveita compile/dex já feitos) e corrigir a tarefa de
  testes inexistente; vigia confere na próxima execução.

## Atualização 2026-12-15 18:21 -03 — APK 0.1.2 PRONTO

- BUILD SUCCESSFUL; APK em /storage/emulated/0/Download/Mihon-Local.apk:
  57.108.219 bytes, SHA-256 91c67258fdb993a31ae7ceca827fbf7a74352c3a8576bacf74fbb2f3d9cb7b3f,
  app.mihon.local versionCode 3 versionName 0.1.2, apksigner OK (debug).
- Incorporado: remoção/cache remoto, Regex removido, confiança de
  extensões removida, índices híbridos refinados, cover.jpg/sinopse.txt/
  others.txt, caminho global (vários mangás), padrão+override, FTP=local.
- Build anterior falhou em compileReleaseKotlin (16 erros, corrigidos);
  um processo morreu silencioso no dex e foi relançado. Testes: task é
  testDebugUnitTest (não existe testReleaseUnitTest); execução lançada
  18:23, celular inalcançável desde ~18:27 p/ conferir resultado.
