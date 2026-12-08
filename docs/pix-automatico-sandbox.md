# Pix Automático (Jornada 2) — sondagem no sandbox do Inter

Ambiente: **somente homologação** — `https://cdpj-sandbox.partners.uatinter.co`. Nenhuma chamada
a produção. Credenciais HML locais em `credenciais-inter-hml/1/` (fora do Git).

## Como rodar

```
INTER_PIX_SANDBOX_DIR=./credenciais-inter-hml ./mvnw test -Dtest=InterPixAutomaticoSandboxSmokeTest
```

O teste (`src/test/.../banking/InterPixAutomaticoSandboxSmokeTest.java`) primeiro roda a
`GuardaDeAmbienteInter` sobre a pasta (só certificados da CA "UAT Partners CDPJ") e confere o host
antes de **cada** requisição. Imprime status e corpo de cada resposta, com `access_token` /
`client_secret` mascarados. Roteiro:

| # | Chamada | Objetivo |
|---|---|---|
| a | `POST /oauth/v2/token` | todos os escopos candidatos de uma vez; se recusado, um a um (`rec.*`, `cobr.*`, `payloadlocationrec.*`, `solicrec.*`, `webhook.*`) |
| b | `GET /pix/v2/rec?inicio&fim` | listar recorrências |
| c | `POST /pix/v2/locrec` | location de recorrência |
| d | `POST /pix/v2/rec` | recorrência com `loc`, contrato `TESTE-HML-UN101`, CPF de teste, `MENSAL`, `valorMinimoRecebedor`, `PERMITE_3R_7D` |
| e | `GET /pix/v2/rec/{idRec}` | copia-e-cola / `dadosQR` |
| f | `PATCH /pix/v2/rec/{idRec}` `{"status":"CANCELADA"}` | cancelar (e reler) |
| g | `GET /pix/v2/cobr?inicio&fim` | só ver se responde (+ `solicrec`, `webhookrec` para registro) |

## Resultado — 2026-12-08 (17:20 UTC)

**Bloqueado antes do TLS: o sandbox não aceita conexão TCP na porta 443 a partir desta máquina.**

- DNS resolve: `54.89.26.207`, `18.235.28.240`, `34.234.48.112`.
- `nc -z <ip> 443` falha nos três IPs; `curl` dá `Failed to connect ... port 443` (timeout ~5–6 s).
  A porta 80 também não responde.
- Saída para a internet funciona normalmente (example.com e api.github.com respondem 200), então
  não é rede local nem proxy: o bloqueio é do lado do Inter.
- IP público de saída desta máquina no teste: `191.10.175.144`.

Hipótese mais provável: o sandbox CDPJ do Inter só aceita IPs liberados (allowlist) ou exige
liberação da aplicação de homologação. Até isso ser resolvido, nenhuma das etapas (a)–(g) rodou —
portanto **ainda não se sabe** quais escopos a aplicação HML aceita, nem o formato real das
respostas ou o que o sandbox simula (ex.: aprovação pelo pagador).

### Próximo passo

1. Confirmar com o Inter (portal do desenvolvedor / suporte de integração) se o sandbox exige
   cadastro de IP e, se sim, liberar o IP acima (ou o da máquina que for rodar a sondagem).
2. Rodar o comando acima de novo e preencher esta seção com status/formatos de cada etapa.

## Produção — sondagem SOMENTE LEITURA (2026-12-08, ~17:50 UTC)

Com o sandbox inacessível, o dono autorizou testar em produção **apenas com os dados do apartamento
1203**. Antes de qualquer escrita, rodei só token + `GET` (nenhum dado de pagador impresso):

```
INTER_PIX_PRODUCAO_LEITURA_DIR=./credenciais-inter ./mvnw test -Dtest=InterPixAutomaticoProducaoLeituraSmokeTest
```

| Chamada | HTTP | Observação |
|---|---|---|
| `POST /oauth/v2/token` com os 10 escopos | 200 | **todos concedidos**: `rec.*`, `cobr.*`, `payloadlocationrec.*`, `solicrec.*`, `webhook.*` |
| `GET /pix/v2/rec?inicio&fim` | 200 | lista vazia; campos `parametros{inicio,fim,paginacao{paginaAtual,itensPorPagina,quantidadeDePaginas,quantidadeTotalDeItens}}`, `recs[]` |
| `GET /pix/v2/cobr?inicio&fim` | 200 | lista vazia; `cobsr[]`, `parametros`, `recebedor` |
| `GET /pix/v2/locrec?inicio&fim` | 200 | lista vazia; `loc[]`, `parametros` |
| `GET /pix/v2/solicrec?inicio&fim` | 405 | listagem de solicitações não existe (só por id, presumivelmente) |
| `GET /pix/v2/webhookrec` | 401 | escopo/rota de webhook de recorrência a confirmar |

Conclusão: a aplicação de produção do Inter já tem os escopos de escrita do Pix Automático e os
endpoints `/pix/v2/rec`, `/pix/v2/cobr` e `/pix/v2/locrec` respondem no padrão Bacen. Nenhuma
escrita foi feita em produção.
