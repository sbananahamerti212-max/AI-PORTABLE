# Mihon Local 2 — correções futuras anotadas

Registro vivo dos problemas relatados por Kobra. Ao gerar nova versão, aplicar TODOS os itens não marcados como entregues e provados.

## 2026-12-16 — relatados testando a v1.0.0

1. Pasta com nome de extensão instalada/confiada deve adicionar como se fosse online da scan: capa, sinopse, autores, capítulos novos online + índices offline com prioridade (nome exato); salvar cover.jpg/sinopse.txt/others.txt/sync.txt/category.txt na pasta ao adicionar, sem sobrescrever existentes. Sem extensão: monta local; ao confiar/instalar e atualizar, religa online e completa.
2. Editar em tempo real, sem tirar da biblioteca: caminho do mangá (mudar/apagar/restaurar global), título, sinopse.
3. Índice apagado na biblioteca (local/FTP) remonta ao atualizar o mangá. Nunca apagar arquivo/pasta.
4. Atualizar mangá/categoria/biblioteca inteira remonta índices e gera capa/sinopse/sync/category em massa (fluxo importar backup de outro Mihon).
5. Importação global não pode travar/parar no meio; progresso e retomada sem duplicar.
6. Caminho global: caixa de texto livre (local ou URL FTP única), sem seletor Android na entrada; apagar/trocar/restaurar sempre possível.
7. Central clara: caminho global padrão exato; por mangá, caminho exato de download visível/editável; ao adicionar, mostrar onde salvou capa/sinopse/sync/category; trocou destino e baixou em local novo, gera os arquivos lá em tempo real.
8. Cadastro manual só com caminho: título vazio extraído da subpasta final do caminho.
9. Download preso em destino FTP antigo nunca selecionado (100.100.10.12:2222): trocar caminho global limpa destino legado; fila pendente usa destino atual na hora, sem force-stop; nenhum host fora do caminho configurado atual.
10. Caminho antigo não removível e global normal não selecionável: central do caminho global sempre acessível, apagar de verdade (vazio confirmado = sem global, padrão local), nenhum destino fantasma retido.

## Estado
- v1.0.0 entregue e na release mihon-local2-1.0.0 (repo sbananahamerti212-max/Mihon-Local), intacta.
- v1.0.1: código com correções em andamento/compilação; só marcar item como entregue com APK provado (aapt/hash) e teste de Kobra.
