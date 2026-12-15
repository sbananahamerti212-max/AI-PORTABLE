# Contexto consolidado — segunda sessão do Codex (Mihon Local)

Importada em 2026-12-15 de `codex-session-01a27a79-a031-79d1-9035-0160e72c823b.md`
(36.576 linhas, 1.843.451 bytes, SHA-256
1284695289211b61ac4ede8fdbf51ed6a0df626c7a0a658475cb8ddf41a95188), lida
integralmente por 5 agentes (relatórios parte2-1.md a parte2-5.md).
Esta sessão rodou em paralelo ao Muse no mesmo celular.

## Linha do tempo

1. Kobra colou o documento mestre duas vezes (continuidade + orquestração).
   O prompt recolado reintroduz Regex e capa só `capa.*`, mas prevalecem as
   correções posteriores dele: Regex removido, `cover.*` aceito.
2. Codex criou os 6 documentos de controle que faltavam e fez 3 auditorias.
3. Build 0.1.1 (retry3 do Muse) concluiu: BUILD SUCCESSFUL 16m14s, APK
   em Download às 13:33, 53.301.386 bytes, SHA-256 e9831641…c249b0,
   app.mihon.local 0.1.1. Kobra testou.
4. Pós-0.1.1, com subagentes: SMB via SMBJ (URL única, cofre, seekable,
   SmbSource, UI), contrato RemoteArchiveAccess, capa remota FTP/SMB,
   refinos FTP, loader genérico RemoteArchivePageLoader, backup sempre
   completo p/ fontes personalizadas, downloads bloqueados p/ FTP/SMB.
   Versão alvo subiu para 0.1.2. Nada disso compilado nessa etapa.
5. Teste do Kobra: índice FTP monta, leitura falha, capa personalizada não
   salva no FTP. Requisitos dele: leitura rede local URL única completa
   (espaços/acentos); download (inclusive extensão) p/ destino FTP
   configurável downloads/extensão/mangá/capítulos; cover.jpg automático
   usando arquivo local; índices complementares online/offline.
6. Novo requisito: confiar em todas as extensões / remover exigência.
7. Causa do leitor: resposta ao ABOR (426 seguido de 200, leitor exigia
   226). Corrigido e provado no servidor real (361 KB de CBZ de 58,8 MB),
   teste FtpAbortHandlingTest.
8. Destino FTP de downloads, envio atômico, upload cover.jpg, credenciais
   só no cofre (vazamento em preferências corrigido). Confiar em todas:
   aceite automático p/ assinadas; não assinadas bloqueadas (divergência
   parcial do pedido de remover tudo).
9. `./gradlew check` rodou 34m42s e foi interrompido pelo próprio Codex.
   Sem compilação final, sem testes executados, sem APK 0.1.2.

## Ponto exato de parada

Fim da transcrição (L36562–36576): meio da integração, investigando
`removeChapter(s)`/`DownloadCache` para remoção de capítulos remotos,
agente `audit_ftp_download_sink` ativo. Sem mensagem final ao Kobra.

## Divergências a reconciliar com o Kobra

1. Renomeador Regex em lote reimplementado por completo, apesar da remoção
   pedida antes (prompt mestre recolado o reintroduz).
2. Capítulo ausente vira marca "Indisponível na origem" em vez de remoção
   automática do índice exigida antes.
3. Extensões não assinadas seguem bloqueadas, apesar do pedido de remover
   completamente a exigência de confiar.

## Próximos passos

Fechar remoção/cache remoto → decidir divergências → compilar 0.1.2 sem
limites, sem LD_PRELOAD, Java 21, avisando falha/conclusão na hora →
testes novos com evidência (incl. migrar FtpUrlParserTest p/ Jupiter) →
APK validado em Download → teste aparelho/servidores reais → commit local
em branch própria (nada commitado até aqui).
