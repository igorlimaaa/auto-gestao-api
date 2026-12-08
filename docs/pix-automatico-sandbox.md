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

## Produção — escrita só com o apto 1203 (2026-12-08, ~17:53 UTC)

Autorizado pelo dono, só para a unidade 1203 (devedora: titular do 1203). **Nenhuma cobrança
(`/pix/v2/cobr`) foi criada** — sem cobrança não há débito, mesmo com a recorrência aprovada.
Teste: `InterPixAutomaticoProducao1203SmokeTest` (opt-in `INTER_PIX_1203_DIR`; só aceita token,
`POST locrec`, `POST rec`, `GET rec/{id}` e `PATCH rec/{id}` com `CANCELADA`; o CPF do devedor tem
de bater com o hash em `credenciais-inter/<id>/devedor-1203.sha256`, fora do Git; nada de CPF/nome
impresso).

| Chamada | HTTP | Observação |
|---|---|---|
| `POST /pix/v2/locrec` (corpo vazio) | 201 | `{id, location, criacao}`; `location` = `spi-qrcode.bancointer.com.br/spi/pj/v2/rec/<uuid>` |
| `POST /pix/v2/rec` (1ª tentativa) | 400 | `violacoes[].propriedade = recPost.body.vinculo.objeto`: **máximo 35 caracteres** |
| `POST /pix/v2/rec` (reaproveitando a mesma `loc`) | 201 | `status=CRIADA`, `ativacao.tipoJornada=AGUARDANDO_DEFINICAO`, `idRec=RR...`, `loc{id,location,criacao,idRec}`, `recebedor{cnpj,nome,convenio}` |
| `GET /pix/v2/rec/{idRec}` | 200 | igual + `politicaRetentativa`, `solicitacao[]`, **`dadosQR{jornada: JORNADA_2, pixCopiaECola}`** |

Corpo usado: `vinculo{objeto, contrato: "1203-TESTE", devedor{cpf, nome}}`,
`calendario{dataInicial: "2027-01-10", periodicidade: "MENSAL"}`, `valor{valorRec: "1000.00"}`,
`politicaRetentativa: "PERMITE_3R_7D"`, `loc: <id da locrec>`.

Observações:

- **`vinculo.objeto` ≤ 35 caracteres.**
- Na criação o Inter responde `tipoJornada = AGUARDANDO_DEFINICAO`; a jornada (`JORNADA_2`) só
  aparece em `dadosQR` no `GET`. O copia-e-cola só vem no `GET`, não no `POST`.
- O copia-e-cola tem o valor (campo 54 = `1000.00`) e a URL da location (campo 80), sem chave Pix:
  não é pagável como Pix comum.
- **No app do pagador**, o copia-e-cola abriu a tela de autorização de Pix Automático corretamente.
  A recorrência **não foi aprovada**; depois disso o `GET` seguia com `status=CRIADA` e
  `solicitacao=[]`.
- Recorrência de teste: `idRec = RR0041696820261208RKB0alIJaT7` (loc 197492), **cancelada** às
  17:57 UTC: `PATCH /pix/v2/rec/{idRec}` com `{"status":"CANCELADA"}` → 200, `status=CANCELADA`.
  O `GET` seguinte traz `encerramento.cancelamento{solicitante: USUARIO_RECEBEDOR, descricao}` e o
  histórico em `atualizacao[]` (o PATCH devolve em ordem cronológica; o GET, do mais recente para o
  mais antigo). O `dadosQR` continua vindo após o cancelamento.

## Teste ponta a ponta pela tela (1203, produção, 2026-12-08)

Rodando local (`dev,pix-producao-local`, job da cobrança mensal desligado), logado como a moradora da
1203 com um usuário de teste só do banco local: "Ativar Pix Automático" criou a recorrência
`RR0041696820261208HCthpN7eCv0` (CRIADA, mínimo R$ 1.000,00, primeiro débito 10/01/2027) e a tela mostrou
QR e copia-e-cola. O dono leu o QR no app do banco sem aprovar. "Cancelar Pix Automático" pela tela
cancelou no Inter: `GET /pix/v2/rec` devolveu `CANCELADA`, solicitante `USUARIO_RECEBEDOR`. Nenhuma cobr
criada, nenhum boleto cancelado. Depois do teste, o valor mínimo passou a vir da taxa do condomínio.

### Adesão aprovada de verdade (1203, 2026-12-08)

Com autorização explícita do dono, nova adesão pela tela: recorrência `RR00416968202612083rooItvkgOu`,
mínimo R$ 850,00 (taxa do condomínio), `dataInicial` 10/01/2027. O dono aprovou no app do banco às
18:55 UTC; o `GET /pix/v2/rec` passou a `APROVADA` com `ativacao.tipoJornada=JORNADA_2`, e o
`AcompanhamentoPixAutomaticoJob` atualizou o registro local para `APROVADA` às 16:00 (BRT). O job da
cobrança mensal ficou desligado (`cron-cobranca=-`): nenhuma cobr criada, nenhum boleto cancelado. A
autorização continua ativa para o teste da troca do boleto de janeiro, que depende de nova autorização.

**Cancelada em 2026-12-08, 22:18 UTC**, com autorização do dono: ela só existia no banco local (condomínio 1),
não no de produção (condomínio 3). `PATCH /pix/v2/rec/{idRec}` `CANCELADA` → 200 pelo smoke test da 1203.
O `GET` logo em seguida ainda trouxe `status=APROVADA` no topo, com `CANCELADA` já em `atualizacao` e
`encerramento.cancelamento{solicitante: USUARIO_RECEBEDOR}`; segundos depois, o `GET` já devolvia
`CANCELADA`. Nenhuma cobr foi criada. O registro local foi marcado `CANCELADA`. A adesão real deve ser
refeita pela tela de produção.
