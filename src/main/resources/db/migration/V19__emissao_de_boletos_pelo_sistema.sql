-- O sistema passa a EMITIR os boletos do mês (o internet banking deixou de emitir, por causa do limite de
-- boletos do Inter): D-15 para quem não tem Pix Automático, e no vencimento (depois das 16h) para quem tem e
-- não pagou pela cobr.
-- Estado da emissão, gravado ANTES do POST (que não é idempotente): EMITINDO, EMITIDO, FALHOU.
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_etapa_boleto VARCHAR(20);
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_falha_boleto VARCHAR(200);
CREATE INDEX ix_cobranca_etapa_boleto ON tb_cobranca_ordinaria (ds_etapa_boleto);

-- A retentativa pós-vencimento do Pix Automático deixou de existir: sem pagamento até o vencimento, sai o
-- boleto. As colunas da V18 não chegaram a ser usadas em nenhum ambiente.
ALTER TABLE tb_cobranca_ordinaria DROP COLUMN nr_retentativas_pix_automatico;
ALTER TABLE tb_cobranca_ordinaria DROP COLUMN dt_ultima_retentativa_pix_automatico;

-- O pagador do boleto precisa de cidade e UF (exigência do Inter); bairro é opcional.
ALTER TABLE tb_endereco ADD COLUMN ds_bairro VARCHAR(100);
ALTER TABLE tb_endereco ADD COLUMN ds_cidade VARCHAR(100);
ALTER TABLE tb_endereco ADD COLUMN sg_uf VARCHAR(2);

-- A parte das taxas extras vale para a cobr do Pix e para o boleto: coluna com nome geral (a da V18 também
-- não chegou a ser usada).
ALTER TABLE tb_cobranca_ordinaria DROP COLUMN vl_taxas_extras_pix_automatico;
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN vl_taxas_extras DOUBLE PRECISION;
