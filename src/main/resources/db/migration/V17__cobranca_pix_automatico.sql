-- Pix Automático (Jornada 2), fase de cobrança: a cobrança do mês de uma unidade com autorização
-- aprovada passa do boleto para uma cobrança recorrente (cobr) no Inter. O registro continua sendo o
-- MESMO da competência (um por unidade e mês): o que muda é a origem, e o boleto é cancelado no banco
-- só depois que a cobr é aceita. As colunas abaixo guardam o passo em que a troca está, para que uma
-- falha no meio seja retomada na rodada seguinte sem duplicar nada.
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_origem_cobranca VARCHAR(20) NOT NULL DEFAULT 'BOLETO';
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_etapa_pix_automatico VARCHAR(30);
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_txid_pix_automatico VARCHAR(35);
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_situacao_cobr VARCHAR(20);
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN nr_tentativas_pix_automatico INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN ds_falha_pix_automatico VARCHAR(200);
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN id_autorizacao_pix_automatico BIGINT;
-- Trava otimista: o job de sincronização dos boletos e o do Pix Automático gravam a mesma linha.
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN nr_versao BIGINT NOT NULL DEFAULT 0;

ALTER TABLE tb_cobranca_ordinaria
    ADD CONSTRAINT fk_cobranca_autorizacao_pix FOREIGN KEY (id_autorizacao_pix_automatico)
        REFERENCES tb_autorizacao_pix_automatico (id_autorizacao_pix_automatico);
ALTER TABLE tb_cobranca_ordinaria ADD CONSTRAINT uk_cobranca_txid_pix_automatico UNIQUE (ds_txid_pix_automatico);

CREATE INDEX ix_cobranca_etapa_pix_automatico ON tb_cobranca_ordinaria (ds_etapa_pix_automatico);
