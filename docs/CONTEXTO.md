# Mihon Local — contexto importado da sessão do Codex (continuidade)

> Briefing consolidado a partir da transcrição completa da sessão do Codex no
> Termux do Kobra, importada para continuar exatamente de onde ela parou.
>
> - Arquivo-fonte no celular: `/storage/emulated/0/Download/codex-session-01a27935-b2a6-7aa3-b925-a8b14d3d7ecc.md`
> - Cópia local analisada: `~/workspace/codex-import/codex-session.md`
> - **31.240 linhas, 1.862.219 bytes, SHA-256 `d8483d4b0a45dbaaf320f77de3cbdc77d79459442eda1c6d09ec000d27ac41cf`** (hash conferido com o original).
> - A transcrição foi lida integralmente em 5 faixas; anotações detalhadas por faixa em `parte-1.md` … `parte-5.md` nesta mesma pasta.
> - Credenciais: a sessão contém credencial de um servidor FTP da rede local do usuário, embutida numa URL na mensagem dele (por volta da linha 7177 da transcrição). **Os valores não foram copiados para este documento** — só o formato exigido e o mecanismo de armazenamento. Também há referências a variáveis de assinatura de keystore (só nomes, sem valores).

## 1. O que é o projeto Mihon Local

Um **aplicativo Android independente**, fork do código-fonte aberto do Mihon
(https://github.com/mihonapp/mihon), com identidade própria:

- Nome: **Mihon Local**; APK esperado: `Mihon-Local.apk`, entregue em `/storage/emulated/0/Download/`.
- `applicationId = "app.mihon.local"` (namespace continua `eu.kanade.tachiyomi`), banco de dados, preferências, histórico, biblioteca e cache próprios; **coexiste com o Mihon original**, não o substitui, não usa seus dados privados e não exige que ele esteja instalado.
- Checkout de trabalho no Termux do celular: `/data/data/com.termux/files/home/MihonLocal` (ou seja, `~/MihonLocal`), branch `main` rastreando `origin/main`, baseado no commit `2cf5477dd03632af1ba30b5a1a5da0dfaedb8637` do `mihonapp/mihon`. **Nada foi commitado até o fim da sessão** — todo o trabalho está como modificações não commitadas na working tree.

### O que o usuário quer, exatamente

Preservar ao máximo o Mihon original — principalmente o **leitor original**
(gestos, zoom, modos/direção de leitura, orientação, ajustes de imagem),
biblioteca, interface/navegação, tela de detalhes, histórico, progresso,
lido/não lido, categorias, filtros, ordenação, pesquisa, sinopses/metadados,
preferências e temas — e acrescentar uma biblioteca pessoal de mangás em CBZ,
sem depender de extensões/fontes online. Explicitamente: **não** quer
demonstração, protótipo, imitação visual nem outro leitor do zero; **não**
quer só análise/plano — quer o trabalho feito no repositório, compilado,
validado e o APK na pasta Download.

### Especificações/requisitos definidos pelo usuário

1. **Cadastro manual de mangás sem extensões**: nome, sinopse (opcional) e localização (pasta), integrado à biblioteca original.
2. **Capítulos CBZ** em armazenamento **local, FTP e SMB** (FTPS/SFTP também citados como pendentes em um ponto).
3. **Sincronização automática de índices** ("Sincronizar índices"): percorrer a pasta, identificar os CBZ, extrair número/título, detectar novos/alterados/ausentes/duplicados, preservar progresso e títulos personalizados, relatar o resultado.
4. **Capas — requisito fundamental (correção explícita dele)**: o usuário informa **somente a pasta dos capítulos**; não existe caminho separado para a capa. Na sincronização, o app procura automaticamente na mesma pasta um arquivo reservado de nome-base `capa` (`capa.jpg`, `capa.jpeg`, `capa.png`, `capa.webp`, `capa.cbz`), importa para o armazenamento persistente interno e exibe na biblioteca. Se ele substituir fisicamente a imagem mantendo nome/caminho, a sincronização seguinte atualiza a capa. **Não usar UUID/hash como identidade da capa** — o arquivo físico reservado é a origem. Mesmo comportamento para local, FTP e SMB; em falha temporária, preservar a última capa válida.
5. **Edição de capítulos e índices**: alterar número, título, índice e estado; adicionar/remover registros; reordenar; separar exclusão do índice de exclusão física do arquivo.
6. **Renomeador em massa por Regex** (especificação original): regex, substituição, grupos capturados, numeração sequencial (inicial/incremento/zeros), pré-visualização, conflitos, lote e desfazer; por padrão só registros internos, sem renomear os CBZ fisicamente. **⚠️ Correção posterior do usuário (linha 7177): REMOVER a opção de renomear índices em lote por Regex** — ele não quer essa função; quer os índices exatamente com o nome dos arquivos. A correção mais recente prevalece (e a remoção foi executada, ver §3).
7. **Leitura remota por acesso aleatório ZIP/CBZ**: sem download integral obrigatório — diretório central do ZIP, leitura por offsets/intervalos; FTP com `REST`/`SIZE` e reuso de conexões; SMB2/SMB3 com leitura parcial; cache temporário de blocos/páginas com limites, descarte, cancelamento e pré-carregamento controlado.
8. **Backup e restauração completos** (`.tachibk`), incluindo os **bytes reais das capas**, restauração em instalação limpa e compatibilidade com backups antigos.

### Correções do usuário após testar a v0.1.0 no aparelho (linha 7177 — mensagem-chave)

Ele instalou a 0.1.0 e relatou, em resumo fiel:

- O app monta automaticamente a estrutura e todos os índices de capítulos exatamente como nomeados na pasta — "perfeito demais" nesse ponto.
- **Capa**: ao modificar a pasta do mangá, o app salva como `cover.jpg` e não `capa.jpg`; ele tinha de renomear manualmente para a capa atualizar. → Reconhecer `cover.*` além de `capa.*`, sem renomeação manual.
- **Erro de "caminho absoluto"**: o app pedia caminho absoluto mesmo com o caminho já colocado (funcionava para pasta local, mas quebrava para URL FTP).
- **Índices antigos não removíveis**: ao renomear pastas/arquivos (e voltar ao original), mesmo removendo/readicionando/atualizando, os índices antigos permaneciam e ele não conseguia removê-los. Exigência: continuar remontando os índices em tempo real **apenas dos arquivos que existem na pasta, com o nome exatamente como está o arquivo**, e **apagar automaticamente todos os índices vazios/ausentes** ao atualizar; poder adicionar um a um os índices novos nomeados.
- **Remover o renomeador em lote por Regex** (ver item 6 acima).
- **FTP na rede local é o requisito central**: ele tem um servidor FTP na LAN com a pasta de um mangá (host, porta, caminho e credenciais informados na mensagem — valores não copiados aqui). Ele já tinha pedido: montar os índices a partir dessa pasta remota e **ler por streaming pela rede local**, como um gerenciador de arquivos. "O mais importante de tudo é fazer esse leitor funcionar pelo servidor."
- **URL FTP única com usuário e senha**: aceitar `ftp://<usuário>:<senha>@<host>:<porta>/<caminho da pasta>` — tudo num único texto; hoje esse formato dava o erro de "caminho absoluto".
- **Streaming sem baixar tudo**: carregar os capítulos da pasta remota como índice e ler por streaming, sem baixar capítulo a capítulo para os dados do app; se precisar de cache, taxa mínima/decente e **apagamento automático do cache**.
- E não esquecer o modelo orquestrador de agentes (recolou o prompt de orquestração integral).

### Regras de orquestração impostas pelo usuário

Ele preparou (em outro chat) e colou repetidas vezes um prompt de
"Arquitetura de Orquestração Multiagente" que deve ser seguido à risca:

- O modelo mais capaz é o **orquestrador principal**: controla arquitetura, divide o trabalho, define contratos/interfaces, coordena, revisa criticamente, integra, coordena testes e valida o APK final. Não executa pessoalmente tudo, nem delega decisões arquiteturais fundamentais sem requisitos/limites prévios. Delegar não transfere a responsabilidade final.
- Três níveis: (1) orquestrador; (2) agentes especializados em tarefas delimitadas, em paralelo quando independentes — 15 funções possíveis (auditoria do Mihon, banco de dados, cadastro manual, sincronização, capas, leitor/CBZ, leitura aleatória ZIP, FTP, SMB, cache, edição de capítulos, Regex, backup, interface, testes), combináveis para reduzir custo; (3) agentes de apoio menores para tarefas mecânicas.
- Delegação inteligente por complexidade/custo: modelos menores só com instruções, arquivos e critérios de aceitação explícitos; paralelização por grafo de dependências (investigação → contratos → implementação independente → integração → testes → entrega); não começar implementação paralela sem contratos.
- Controle de conflitos: definir arquivos que cada agente pode/não pode tocar; nunca dois agentes no mesmo arquivo; cada entrega traz resumo, arquivos alterados, decisões, dependências, testes executados e resultados, problemas, pendências e instruções de integração. **Ninguém afirma conclusão sem evidência verificável**; "não aceite código apenas porque compila".
- Comunicação padronizada por tarefa (id, objetivo, contexto mínimo, requisitos, arquivos autorizados/proibidos, interfaces, dependências, critérios de aceitação, testes exigidos, formato de entrega); bloqueios comunicados de imediato; agentes não resolvem conflitos arquiteturais sozinhos.
- Economia de contexto/custo: não mandar o histórico inteiro a todos; documento central de arquitetura, contratos, quadro de tarefas; reutilizar descobertas.
- **Descobrir as ferramentas reais de delegação do ambiente antes de delegar**; não inventar agentes/modelos/capacidades; se não houver delegação nativa, explicar e usar a melhor alternativa real, **sem simular agentes**.
- Documentos centrais de controle no projeto (`ARCHITECTURE.md`, `AGENTS.md`, `TASKS.md`, `MODULE_CONTRACTS.md`, `INTEGRATION_LOG.md`, `TEST_REPORT.md`, `DECISIONS.md`, adaptados a equivalentes existentes). Na prática, até o fim da sessão só existia o `MIHON-LOCAL.md` (o `AGENTS.md` presente é o do Mihon upstream).
- Não sacrificar a preservação do Mihon original; **não reduzir funcionalidades sem autorização**; não declarar concluído sem requisitos implementados ou limitações explicitamente documentadas.

### Regras de continuidade (também impostas por ele)

Não reiniciar do zero; não descartar requisitos; não transformar requisito
implementado em sugestão opcional; **não confundir especificação com
implementação concluída**; não declarar testes sem evidência; não repedir
informação que já está no histórico; não alterar decisões explícitas sem
necessidade técnica real e explicação. Em contradições, prevalece a correção
explícita mais recente do usuário. Se não tiver acesso a um arquivo, não
fingir que leu. O objetivo ao importar contexto não é resumir: é recuperar o
contexto operacional completo para continuar exatamente de onde parou.

## 2. Arquitetura e decisões tomadas

- **Fork direto do Mihon**, reaproveitando módulos existentes (`app`, `domain`, `data`, `source-local`, `i18n`, `core/*`, `presentation-*`, `source-api` etc.), em vez de app novo. O leitor, a biblioteca e o progresso são os originais.
- **Pasta local manual** = mangá com `source = LocalSource.ID` (0L) e `url` = caminho absoluto da pasta (é esse par que distingue "pasta manual direta" de mangá local convencional). Cadastro pelo menu da biblioteca ("Add local manga"): nome, sinopse opcional, caminho absoluto **digitado em texto** (sem seletor SAF), com permissão de acesso total a arquivos no Android 11+ (`MANAGE_EXTERNAL_STORAGE`; o app oferece link para a tela do sistema; fork pensado para instalação direta, pois o Google Play restringe essa permissão).
- **Sincronização própria** (`CustomMangaSynchronizer` + `LocalChapterScanner`, pacote `app/src/main/java/eu/kanade/tachiyomi/data/custom/`): scanner só de `.cbz` no nível superior da pasta (excluindo capa reservada), ordem natural case-insensitive decrescente, nome do capítulo = nome do arquivo sem extensão, número/volume via `ChapterRecognition`. Diff por caminho: novos entram, modificados (tamanho/mtime no `memo`) atualizam preservando nome/número, **renomeados casam unicamente por (tamanho, mtime) e mantêm id/progresso**, ausentes sem casamento são **removidos do índice** (nunca apaga o arquivo físico). Excluir capítulo do índice marca `EXCLUDED_FROM_INDEX_KEY` no `memo` (arquivo permanece; se o arquivo sumir e voltar, a exclusão se perde). Editar a pasta do mangá reescreve as URLs dos capítulos preservando IDs/progresso. Persistência via SQLDelight (`chapter.sq`/`manga.sq`) + `CustomMangaRepository` (domain) / `CustomMangaRepositoryImpl` (data).
- **Capas**: reservadas `capa.*` **e** `cover.*` (JPEG/PNG/WebP/CBZ; num CBZ de capa, primeira imagem suportada). Havendo várias válidas, vale a **modificada mais recentemente** (regra final; strings de conflito atualizadas em en e pt-BR). Importação com fingerprint SHA-256 + caminho de origem guardados no `memo` (identidade continua sendo o arquivo físico reservado; o fingerprint é só para detectar mudança/não reimportar à toa). Capa importada vai para o `CoverCache` (escrita atômica `.tmp` + `Os.rename`); capa inválida/ausente mantém a última salva. Causa-raiz do bug relatado: o scanner só aceitava `capa`, enquanto o `LocalCoverManager` do `source-local` procura/cria `cover.jpg`.
- **FTP como fonte própria** (`FtpSource`, pacote `data/remoteftp/`, ID fixo `0x4654504d49484fL`, nome "FTP", sem navegação/busca — cadastro manual pelo mesmo diálogo da biblioteca, detectando prefixo `ftp://`):
  - Parser próprio estrito (`FtpUrl`): só `ftp://`, host/porta validados (padrão 21), caminho absoluto com espaços/Unicode crus ou percent-encoding (UTF-8 estrito, `+` literal), rejeita query/fragmento e caracteres de controle. A **URL canônica gravada no banco não contém usuário/senha**.
  - Credenciais separadas em cofre cifrado (`FtpCredentialStore`): AES/GCM, chave no AndroidKeyStore, arquivo `ftp_credentials.bin` em `noBackupFilesDir` (fora de backup), gravação atômica, busca por prefixo de caminho mais longo; sem credencial, login anônimo. FTP puro não criptografa tráfego/credenciais em trânsito (limitação documentada).
  - `getMangaUpdate` lista a pasta, filtra `.cbz`, exclui `capa.cbz`/`cover.cbz`, ordena naturalmente e usa o **nome exato do arquivo** como nome do capítulo (sem `ChapterSanitizer` — correção desta sessão). Pasta FTP vazia/esvaziada **não** lança `NoChaptersException`: sincroniza e remove os capítulos do índice.
  - **Leitura por streaming/range**: `getPageList` lança `UnsupportedOperationException` de propósito; o capítulo é aberto como arquivo remoto. `FtpRemoteAccess` (Apache Commons Net) expõe um `SeekableByteChannel` somente-leitura: tamanho via `SIZE` (obrigatório), versão via `MDTM` (opcional), leitura em **blocos de 256 KiB** com `REST`+`RETR`, encerrando cada bloco parcial com `ABOR` (aceita 225/226 e a sequência 426→226); **nunca baixa o capítulo inteiro silenciosamente** — sem `SIZE`/`REST` ou com bloco incompleto, falha explícita. Cache de blocos em disco em `noBackupFilesDir/ftp_blocks`, teto de **64 MiB** com poda LRU, chave = SHA-256 de URL canônica + tamanho + MDTM + usuário (sem senha; sem MDTM, token aleatório por abertura, ou seja, sem reuso entre aberturas), no máximo 3 buscas simultâneas. O `FtpArchivePageLoader` monta um `ZipFile` do Commons Compress sobre esse canal (índice central do ZIP), lista as imagens em ordem natural e entrega páginas ao leitor original.
  - Dependências novas só no módulo `app`: `commons-compress:1.28.0` e `commons-net:3.13.0`.
  - **Não implementado**: FTPS, SFTP, SMB; capa remota `capa.*`/`cover.*` via FTP (o filtro só exclui `capa.cbz`/`cover.cbz` da lista; não há importação de capa remota); download offline de capítulo FTP.
- **Backup**: `.tachibk` do Mihon + campo ProtoBuf opcional **128** por mangá com os bytes da capa personalizada importada; backups antigos sem o campo decodificam com `null`. Conteúdo dos CBZ e credenciais FTP não entram no backup.
- **Build/assinatura**: `./gradlew :app:assembleRelease`; SDK platform `37.2`, Build Tools `36.0.0`, Gradle 9.9.4, Java 21 do Termux, Kotlin 2.5.0. **Minificação e shrink de recursos desligados** no release (o R8 estourava a memória do celular). Assinatura de release cai na configuração **debug** enquanto não houver `keystore.properties` local — instalável direto, mas atualizações futuras precisam da mesma chave debug ou o Android rejeita por assinatura diferente.
- **Documentação do fork**: `MIHON-LOCAL.md` na raiz do checkout (identidade, pastas locais, FTP, backup, build e limites) e entradas no `CHANGELOG.md`. O `AGENTS.md` do repositório é o do Mihon upstream (rodar `./gradlew check` antes de commitar; mudança de UI só pronta após rodar em aparelho/emulador; não falar pelo usuário com terceiros nem abrir PRs; regras de atribuição de commits).

## 3. Estado do código e o que já foi implementado

Linha do tempo dentro da sessão importada (ela já retoma trabalho de uma
sessão anterior, cujo histórico estava aninhado):

1. **Estado herdado ao abrir a sessão**: implementação local já feita e não commitada (cadastro por caminho, sincronização CBZ + `capa.*`, leitor original, edição de mangá, edição em massa com regex, backup com capa), validações leves OK (Spotless, geração SQLDelight, parse de manifesto/XML, `git diff --check`), mas **nenhum APK** — build bloqueado por licenças do SDK não aceitas. FTP/SMB/leitura remota **não** existiam.
2. **Destravar o build e gerar a 0.1.0** (detalhes em §4): licenças aceitas, SDK instalado, contornos de arquitetura, correções de nulabilidade, R8 morto por memória, minificação desligada. Resultado: **APK 0.1.0 entregue** em `/storage/emulated/0/Download/Mihon-Local.apk` — ARM64, **52.084.929 bytes**, pacote `app.mihon.local`, `versionCode 1`, assinatura v2 verificada, SHA-256 `76646c7ba9441b486383f79082fb9f0045d0829c58dd014a69c3d74dcb6c3c44`, gerado em 15/dez 09:02 (-03). Também foram gerados APKs das outras ABIs em `app/build/outputs/apk/release/` (universal 115.840.098 bytes etc.).
3. **Correções pós-teste do usuário (rumo à 0.1.1)**, coordenadas com subagentes reais de donos de arquivos distintos (auditoria capa/reconciliação, pesquisa FTP, arquitetura ZIP-range, remoção do regex, parser de URL FTP, núcleo/leitor/UI FTP, revisão FTP):
   - Reconhecimento de `cover.*` além de `capa.*`, com regra "mais recente válida vence".
   - Sincronização removendo índices ausentes/vazios automaticamente (local e FTP), preservando progresso em renomeação identificável.
   - **Remoção completa do editor em massa por Regex** (código, diálogo, strings e teste; sem resquícios, confirmado por busca — só resta a linha do `CHANGELOG.md` registrando a remoção).
   - **Fonte FTP completa no código**: parser de URL única com credenciais, cofre cifrado, listagem/sincronização de capítulos com nome exato, streaming de CBZ por intervalos com cache limitado, loader ZIP no leitor original, cadastro pelo diálogo da biblioteca, strings en/pt-BR.
   - Revisão final com correções: exclusão de `capa.cbz`/`cover.cbz` dos capítulos FTP, nome FTP sem sanitização, pasta FTP vazia sem exceção, versão de cache com SIZE/MDTM, overflow em leitura, gravação atômica de credenciais, rejeição de caracteres de controle, remoção de código morto, timeouts FTP de 15 s.
   - **Versão bumpada para 0.1.1 / `versionCode 2`** em `app/build.gradle.kts`; `CHANGELOG.md` e `MIHON-LOCAL.md` atualizados (inclusive a nota de que o APK em Downloads ainda era a 0.1.0 e a 0.1.1 estava compilando).
   - Última correção de código da sessão: em `FtpCredentialStore.kt:26`, remover o `suspend` de `save()` (o `@Synchronized` em função suspensa quebrava a compilação; o corpo não suspendia e o chamador não precisou mudar).
4. **Arquivos**: ao fim, ~25 arquivos modificados (manifesto, toolbars/diálogos de biblioteca e mangá, backup, `CoverCache`, `AndroidSourceManager`, `LibraryTab`, `ChapterLoader`, `UpdateMangaFromRemote`, `SyncChaptersWithSource`, SQLDelight `chapter.sq`/`manga.sq`, `gradle/libs.versions.toml`, strings base/pt-BR, `LocalSource`/`LocalSourceFileSystem`, `app/build.gradle.kts`, `CHANGELOG.md`) e novos não rastreados (`MIHON-LOCAL.md`, pacotes `data/custom/` e `data/remoteftp/`, `AddLocalMangaDialog.kt`, `CustomMangaViewModel.kt`, `EditLocalMangaDialog.kt`, `FtpArchivePageLoader.kt`, testes em `app/src/test/.../data/{backup/models,custom,remoteftp}/`, `CustomMangaRepositoryImpl.kt`, `CustomMangaRepository.kt`). Lista completa no `git status` registrado na transcrição (linhas ~20039 e ~30470) e em `parte-5.md`.
5. **Testes**: existem testes unitários escritos (scanner/sincronizador, capas, backup, parser de URL FTP com 5 casos), mas **nenhum teste unitário foi executado** em toda a sessão, nem `./gradlew check`, nem validação em emulador. A única validação em aparelho foi o teste manual do próprio usuário com a 0.1.0 (relato da linha 7177). O FTP nunca foi testado contra o servidor real dele.

## 4. Problemas encontrados e como foram resolvidos/contornados

O ambiente de build é o próprio celular (Termux, ARM64, ~7,5 GB de RAM,
8 núcleos, disco 90% usado com ~25 GB livres). Quase todos os problemas
foram de build nesse ambiente:

1. **Licenças do SDK não aceitas** (8 de 8) e plataforma/Build Tools errados instalados: aceitas com `yes | sdkmanager --licenses` (interpretando a autorização ampla do usuário para entregar o APK) e instalados `platforms;android-37.2` + `build-tools;36.0.0`.
2. **Binários x86-64 do SDK em aparelho ARM64**: o `aidl` baixado não executava. Contorno: `qemu-user-x86-64` + rootfs x86-64 mínimo em `~/.tmp/mihon-x86root` e **wrappers** para os executáveis do Build Tools (`aapt`, `aapt2`, `aidl`, `bcc_compat`, `dexdump`, `llvm-rs-cc`, `split-select`, `zipalign`) que executam via qemu, preservando os originais como `*.x86_64-original`. Só o SDK local foi alterado. ⚠️ Reinstalar o SDK desfaz esse contorno.
3. **AAPT2 herdando o preload do Termux** (`libtermux-exec-ld-preload.so`, símbolos incompatíveis): rodar o Gradle com `env -u LD_PRELOAD`.
4. **Erros Kotlin de nulabilidade** (`UniFile?`) em `LocalSource.kt`, `LocalSourceFileSystem.kt` e `CustomMangaSynchronizer.kt`, e chamada `suspend` fora de coroutine: corrigidos pontualmente.
5. **R8 morto por sinal 9 (memória)**: o build release com minificação chegou a ~3,1–4,0 GB de RSS, >4 núcleos, celular travou/desligou na cara do usuário e o Termux fechou. Contorno: **desativar minificação e shrink de recursos do release** (APK maior, funções iguais) e, depois, builds fortemente limitados (ver item 7). O usuário cobrou explicação e o assistente assumiu a culpa: rodar a compilação completa do Mihon no próprio celular sem limite.
6. **Interrupções de sessão matando o build**: chamadas interrompidas durante o R8 e o terminal fechando. Contorno adotado: build desacoplado do terminal com log persistente. Contraponto aprendido: desacoplar manteve carga pesada ativa quando a sessão sumiu e travou o celular — daí os limites do item 7 e a preocupação final do usuário (§5).
7. **Builds da 0.1.1 limitados**: 1 núcleo (`taskset -c 0`), 1 worker, `--no-daemon --no-parallel`, `nice -n 19`, `ionice -c 3`, heap de 1280 MB, GC serial, Kotlin in-process, log em `~/.cache/`. Como `cpulimit` não existe no aparelho, usaram-se `SCHED_IDLE` (`chrt -i`) e um processo "freio" alternando `pkill -STOP/-CONT` no grupo do Gradle (ciclos 1s/1s ≈ 50%, depois 1s/3s ≈ 75%, removido quando a cota apertou). Mesmo assim cada tentativa levou de ~30 min a ~1h30.
8. **OutOfMemoryError: Metaspace** no primeiro build da 0.1.1 (`-XX:MaxMetaspaceSize=384m` insuficiente; daemon desapareceu após ~28 min, em `:i18n:compileAndroidMain`): elevado para **768 MB**, reaproveitando o cache de configuração. Não foi erro do código novo nem sinal 9.
9. **`/tmp` não existe no Termux**: logs de build vão para `~/.cache/`.
10. **`@Synchronized` em função `suspend`** (`FtpCredentialStore.save`): só apareceu após 1h29m34s de build, em `:app:compileReleaseKotlin` (229 tarefas). Corrigido removendo o `suspend` — foi a última edição de código da sessão, e motivou a recompilação final descrita em §5.
11. **Bugs de produto** (relatados pelo usuário e corrigidos no código, sem validação em aparelho ainda): capa `cover.jpg` vs `capa.jpg`; erro de "caminho absoluto" para URL FTP; índices antigos não removíveis; nome de capítulo FTP sanitizado; pasta FTP vazia lançando exceção.

## 5. Ponto EXATO da interrupção

A sessão termina por **fim do limite mensal do Codex**, no meio da
recompilação final da 0.1.1, com o usuário avisando a contagem regressiva da
cota (4% → 2% → 1%) e exigindo que a transferência do APK para Downloads
acontecesse automaticamente ao fim da compilação, independentemente de
intervenção.

Sequência final:

- O build "retry" da 0.1.1 (PIDs 22208/22258, log `~/.cache/mihon-local-0.1.1-build-retry.log`) compilou todos os módulos, mas **falhou em `:app:compileReleaseKotlin`** após 1h29m34s pelo erro `@Synchronized`/`suspend` acima. O primeiro vigia de cópia funcionou no caminho de falha e **não copiou nada**; Downloads manteve a 0.1.0 antiga.
- Aplicada a correção de uma linha, foi lançada a **recompilação incremental "final"**:
  - Log: `/data/data/com.termux/files/home/.cache/mihon-local-0.1.1-build-final.log` (`~/.cache/mihon-local-0.1.1-build-final.log`).
  - Wrapper `./gradlew assembleRelease --no-daemon --no-parallel --max-workers=1 -Dorg.gradle.parallel=false -Dkotlin.compiler.execution.strategy=in-process --console=plain --configuration-cache`: **PID 7341**. Daemon Gradle 9.9.4 single-use: **PID 7412** (Java 21 do Termux; subiu com `-Xmx4g` vindo do `gradle.properties`, apesar do limite menor passado ao wrapper; afinidade no núcleo 0; escalonamento `SCHED_IDLE`, elevado para `SCHED_BATCH` via `chrt -b -p 0 7412` quando o usuário avisou 2% de cota).
  - A fase de configuração/grafo de tarefas levou ~10 min; depois as tarefas de release passaram quase todas como `UP-TO-DATE` (cache do build anterior) e o build chegou de novo a **`:app:compileReleaseKotlin`** (agora com a correção).
- **Última verificação registrada** (linhas 31209–31231 da transcrição), imediatamente antes da última mensagem do usuário:
  - Log final termina em `> Task :app:compileReleaseKotlin` — **sem resultado ainda**: nem sucesso, nem erro novo, nem `BUILD SUCCESSFUL/FAILED`. A compilação Kotlin do módulo `app` estava em andamento havia ~2,5 min; faltavam ainda empacotamento/assinatura do APK (dex, package, assemble por ABI) — nenhuma dessas tarefas havia começado.
  - PID 7341 (wrapper): `SNsl`, elapsed 14:16, RSS 94.604 KB, %CPU 2,1. PID 7412 (daemon): `SNl`, elapsed 14:05, RSS 854.308 KB, %CPU 65,3 (média acumulada).
  - Memória na medição anterior: MemAvailable ~1,9 GB, SwapFree ~4,2 GB — sem pressão de memória.
  - **Vigia de cópia ativo: PID 12805** (`sh -c`): espera o PID 7341 terminar (poll a cada 10 s); se o log final não contiver `BUILD SUCCESSFUL`, anota no próprio log que o APK não foi copiado e sai com erro; se contiver, escolhe o APK em `app/build/outputs/apk/release/` conforme a ABI do aparelho (`app-arm64-v8a-release.apk` etc., fallback universal — caminhos relativos, pressupõe cwd `~/MihonLocal`), copia para **`/storage/emulated/0/Download/Mihon-Local.apk`** e imprime tamanho + SHA-256.
  - Downloads ainda continha a **0.1.0 antiga** (52.084.929 bytes, 15/dez 09:02); a substituição pela 0.1.1 **não** havia acontecido.
- **Última mensagem do usuário** (linha 31238, sem resposta na transcrição): quando o limite acaba, tudo daquele chat é fechado/interrompido por completo, e ele quer um script ou mecanismo equivalente que faça a transferência acontecer mesmo assim.
- **Incerteza crítica em aberto**: a transcrição não mostra PPID, sessão nem desanexação (`nohup`/`setsid`/wake-lock) do vigia 12805 nem do Gradle 7341/7412. Portanto **não está comprovado** que build e vigia sobreviveriam ao encerramento da sessão do Codex — exatamente o que a última mensagem pede para garantir.

## 6. Próximos passos pendentes, em ordem

1. **Verificar no celular se os processos sobreviveram**: PIDs 7341 (wrapper), 7412 (daemon) e 12805 (vigia), e o fim de `~/.cache/mihon-local-0.1.1-build-final.log`. Se o build terminou com `BUILD SUCCESSFUL`, conferir se o vigia copiou: tamanho/data de `/storage/emulated/0/Download/Mihon-Local.apk` diferentes dos 52.084.929 bytes de 15/dez 09:02; validar pacote/versão/assinatura (`aapt dump badging` esperando 0.1.1, `apksigner verify`) e SHA-256.
2. **Se build/vigia morreram com a sessão** (risco apontado pelo usuário): relançar de forma **desanexada da sessão** — nova sessão, imune a SIGHUP, idealmente com wake-lock do Termux — tanto o `assembleRelease` (reaproveitando o cache; quase tudo já está `UP-TO-DATE`, o custo é refazer `app:compileReleaseKotlin` e o empacotamento) quanto um vigia equivalente que copie o APK da ABI certa para Downloads só em caso de sucesso, registrando tamanho e SHA-256 em arquivo. Isso responde diretamente ao último pedido dele: um mecanismo que continue mesmo se o chat/limite fechar tudo.
3. **Se `app:compileReleaseKotlin` falhar de novo** com outro erro pontual nos arquivos novos (FTP/leitor/cadastro/sincronização), corrigir e recompilar incrementalmente do mesmo jeito limitado; o log final é a fonte do diagnóstico. Manter metaspace ≥ 768 MB e os limites de CPU/memória — **nunca** build pesado sem limite no celular.
4. **Validar de verdade**: rodar os testes unitários novos (`data/custom`, `data/remoteftp`, `data/backup/models`), instalar/abrir o APK 0.1.1 no aparelho e testar cadastro local, capa `cover.*`, remoção de índices ausentes e — o mais importante para ele — **o FTP contra o servidor real da rede local** (URL única com credenciais, listagem, streaming/range `SIZE`/`REST`/`ABOR`, cache). Nada disso foi validado ainda.
5. **Commitar** o trabalho (tudo segue não commitado, incluindo `MIHON-LOCAL.md` e os diretórios novos) e atualizar `CHANGELOG.md`/`MIHON-LOCAL.md` com o resultado do build (tamanho, SHA-256, versão em Downloads), substituindo a nota de que o APK em Downloads ainda era a 0.1.0.
6. **Pendências funcionais restantes** (especificadas, não implementadas): SMB2/SMB3, FTPS/SFTP, capa remota via FTP, download offline de capítulo FTP; documentos centrais de controle do prompt de orquestração além do `MIHON-LOCAL.md`; keystore própria para assinatura (hoje chave debug).

## 7. Preferências e estilo do usuário

- Escreve em **português**, mensagens curtas e diretas; quando frustrado, usa palavrões e cobrança dura, mas o conteúdo do pedido continua preciso (caminhos exatos, formato exato da URL, comportamento exato esperado). Não levar para o lado pessoal; responder com resultado e explicação direta da causa quando algo quebra (ele exigiu explicação antes de continuar quando o celular travou).
- Quer **resultado utilizável** (APK em `/storage/emulated/0/Download`), não planos nem explicações longas; impaciência com bloqueios burocráticos — autorizou "absolutamente o que for preciso" para entregar o aplicativo.
- Prepara **prompts mestres longos e estruturados** em outro chat e os cola; espera que sejam seguidos à risca e **recola o mesmo prompt** quando sente que o modelo desviou ou quando o processo é interrompido. A forma de execução (orquestrador + agentes menores) é uma exigência recorrente, não um detalhe.
- Valoriza **continuidade**: não repetir perguntas, não reiniciar, não rebaixar requisito a sugestão, evidência antes de afirmar conclusão, correção mais recente dele prevalece.
- Correções dele são pontuais e definitivas (capa descoberta na pasta sem caminho separado; depois `cover.*` reconhecido; índices exatamente com o nome dos arquivos e remoção automática dos ausentes; **remover** o renomeador Regex em lote; URL FTP única com credenciais; streaming sem baixar tudo, cache mínimo com apagamento automático).
- Quer **economia de modelo/custo** via delegação a agentes menores, mas com o modelo principal responsável por arquitetura, revisão e integração — e sem simulação de agentes inexistentes.
- **Não quer o celular travando**: builds no aparelho só com limites fortes de CPU/memória e prioridade baixa; ele acompanha cota de uso e cobra garantia de que o processo termine e o APK seja transferido mesmo se o chat acabar — daí o pedido final de um script/mecanismo autônomo de conclusão e cópia.
- Autonomia esperada: alta para executar o trabalho técnico no repositório/terminal e destravar bloqueios; baixa tolerância a complicação desnecessária ("só te pedi pra modificar um app de código aberto, um leitor de mangá") e a interrupções sem explicação.
