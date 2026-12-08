-- Pix Automático, cobrança do mês: retentativa de débito recusado e taxas extras somadas à cobr.
-- nr_retentativas: quantas retentativas o sistema já pediu (POST /cobr/{txid}/retentativa/{data}); no
-- máximo 3, em datas distintas, até 7 dias corridos depois do vencimento original.
-- dt_ultima_retentativa: data de liquidação pedida na última; a próxima tem que ser posterior.
-- vl_taxas_extras: parte do valor da cobr que veio das parcelas de taxas extras da competência.
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN nr_retentativas_pix_automatico INTEGER NOT NULL DEFAULT 0;
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN dt_ultima_retentativa_pix_automatico DATE;
ALTER TABLE tb_cobranca_ordinaria ADD COLUMN vl_taxas_extras_pix_automatico DOUBLE PRECISION;
