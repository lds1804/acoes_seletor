# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `60` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`21.07 s`** total (DuckDB load: `5.95 s` | JVM batch + JSON: `13.87 s` | Motor Kotlin puro somado em todas as 80 execuções: `2684.7 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.050 | **0.044** | 20.8% | **25.3%** | 17.9% | 15.3% | **21.2%** |
| **BR** | Holdout 21–25 | 0.145 | **0.170** | 10.4% | **10.0%** | 9.8% | 26.3% | **27.0%** |
| **BR** | Total 16–25 | 0.048 | **0.107** | 15.5% | **17.4%** | 13.8% | 20.8% | **24.1%** |
| **US** | Diagnóstico 16–20 | 0.023 | **-0.023** | 21.7% | **17.8%** | 15.4% | 41.0% | **22.0%** |
| **US** | Holdout 21–25 | 0.038 | **0.051** | 22.8% | **21.7%** | 11.9% | 43.0% | **25.5%** |
| **US** | Total 16–25 | 0.030 | **0.014** | 22.3% | **19.7%** | 13.6% | 42.0% | **23.7%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 31.1% | 41.8% | 39.1% | 18.0% | 19.6% | -11.5% | NÃO (2/4 degraus +, spread -11.5%) | -0.050 | 60.0% | 0.529 |
| **Candidato v7 (12m)** | 25.6% | 50.9% | 20.7% | 26.7% | 26.5% | +0.8% | NÃO (2/4 degraus +, spread +0.8%) | 0.044 | 80.0% | 0.208 |
| Baseline v6 (24m) | 52.2% | 102.5% | 62.9% | 36.1% | 34.6% | -17.6% | NÃO (1/4 degraus +, spread -17.6%) | -0.033 | 40.0% | 0.731 |
| **Candidato v7 (24m)** | 38.9% | 90.3% | 41.3% | 40.8% | 46.7% | +7.8% | NÃO (2/4 degraus +, spread +7.8%) | 0.028 | 80.0% | 0.234 |

#### BR — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | -2.4% | 4.6% | 6.2% | 11.3% | 11.5% | +13.9% | SIM (estrita) | 0.145 | 100.0% | 0.003 |
| **Candidato v7 (12m)** | -9.3% | 6.4% | 4.6% | 11.5% | 11.4% | +20.7% | NÃO (2/4 degraus +, spread +20.7%) | 0.170 | 100.0% | 0.004 |
| Baseline v6 (24m) | 14.5% | 10.5% | 8.5% | 21.4% | 22.2% | +7.7% | NÃO (2/4 degraus +, spread +7.7%) | 0.117 | 75.0% | 0.092 |
| **Candidato v7 (24m)** | 0.9% | 15.1% | 9.8% | 20.9% | 20.7% | +19.8% | NÃO (2/4 degraus +, spread +19.8%) | 0.132 | 100.0% | 0.008 |

#### BR — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 14.3% | 23.2% | 22.7% | 14.6% | 15.5% | +1.2% | NÃO (2/4 degraus +, spread +1.2%) | 0.048 | 80.0% | 0.350 |
| **Candidato v7 (12m)** | 8.2% | 28.6% | 12.7% | 19.1% | 18.9% | +10.7% | NÃO (2/4 degraus +, spread +10.7%) | 0.107 | 90.0% | 0.005 |
| Baseline v6 (24m) | 35.5% | 61.6% | 38.7% | 29.6% | 29.1% | -6.4% | NÃO (1/4 degraus +, spread -6.4%) | 0.034 | 55.6% | 0.578 |
| **Candidato v7 (24m)** | 22.0% | 56.9% | 27.3% | 32.0% | 35.1% | +13.1% | PARCIAL (3/4 degraus +, spread +13.1%) | 0.075 | 88.9% | 0.012 |

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 12.0% | 16.9% | 10.2% | 36.2% | 21.2% | 24.2% | 10.1% | 19.0% | 14.2% | 16.9% | +4.8% |
| **Candidato v7** | 10.6% | 5.6% | 34.9% | 21.8% | 12.4% | 13.0% | 19.5% | 18.5% | 20.6% | 17.4% | +6.8% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.6% | 24.5% | 21.7% | 20.3% | 25.4% | +5.8% | NÃO (2/4 degraus +, spread +5.8%) | 0.023 | 40.0% | 0.649 |
| **Candidato v7 (12m)** | 26.9% | 24.6% | 21.1% | 25.6% | 21.6% | -5.3% | NÃO (1/4 degraus +, spread -5.3%) | -0.023 | 60.0% | 0.486 |
| Baseline v6 (24m) | 38.6% | 42.9% | 41.7% | 39.9% | 42.5% | +4.0% | NÃO (2/4 degraus +, spread +4.0%) | 0.031 | 40.0% | 0.496 |
| **Candidato v7 (24m)** | 49.8% | 41.9% | 38.5% | 45.6% | 42.9% | -6.9% | NÃO (1/4 degraus +, spread -6.9%) | 0.009 | 40.0% | 0.815 |

#### US — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 16.4% | 15.7% | 10.5% | 11.7% | 17.4% | +1.1% | NÃO (2/4 degraus +, spread +1.1%) | 0.038 | 60.0% | 0.403 |
| **Candidato v7 (12m)** | 23.1% | 13.4% | 12.4% | 13.0% | 19.0% | -4.1% | NÃO (2/4 degraus +, spread -4.1%) | 0.051 | 100.0% | 0.039 |
| Baseline v6 (24m) | 29.4% | 21.4% | 27.2% | 26.8% | 30.6% | +1.2% | NÃO (2/4 degraus +, spread +1.2%) | 0.068 | 50.0% | 0.354 |
| **Candidato v7 (24m)** | 50.9% | 32.3% | 20.1% | 24.9% | 34.0% | -17.0% | NÃO (2/4 degraus +, spread -17.0%) | 0.042 | 75.0% | 0.148 |

#### US — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 18.0% | 20.1% | 16.1% | 16.0% | 21.4% | +3.4% | NÃO (2/4 degraus +, spread +3.4%) | 0.030 | 50.0% | 0.328 |
| **Candidato v7 (12m)** | 25.0% | 19.0% | 16.7% | 19.3% | 20.3% | -4.7% | NÃO (2/4 degraus +, spread -4.7%) | 0.014 | 80.0% | 0.525 |
| Baseline v6 (24m) | 34.5% | 33.3% | 35.3% | 34.1% | 37.2% | +2.8% | NÃO (2/4 degraus +, spread +2.8%) | 0.047 | 44.4% | 0.201 |
| **Candidato v7 (24m)** | 50.3% | 37.6% | 30.3% | 36.4% | 39.0% | -11.4% | NÃO (2/4 degraus +, spread -11.4%) | 0.024 | 55.6% | 0.296 |

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 20.1% | 15.9% | 20.3% | 19.9% | 14.6% | 17.6% | 14.4% | 17.6% | 19.7% | 23.1% | +3.0% |
| **Candidato v7** | 27.7% | 22.3% | 20.3% | 17.8% | 16.9% | 16.5% | 20.2% | 18.3% | 19.9% | 20.7% | -7.0% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 15.5% | 322.1% | 16.1% | -4.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 15.5% | 321.9% | 16.1% | -4.9% |
| **Candidato v7 Top 20 (completo)** | 17.4% | 397.4% | 19.2% | -11.3% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 17.9% | 417.7% | 19.7% | -11.3% |
| Universo Equal-Weight (elegíveis) | 15.6% | 325.4% | 17.6% | n/d |
| Benchmark (`^BVSP`) | 13.8% | 263.0% | 15.4% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 22.3% | 646.6% | 25.2% | -3.7% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 20.3% | 534.6% | 22.9% | -3.7% |
| **Candidato v7 Top 20 (completo)** | 19.7% | 504.6% | 21.6% | 0.5% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 17.8% | 415.1% | 19.1% | 1.4% |
| Universo Equal-Weight (elegíveis) | 18.8% | 461.3% | 20.1% | n/d |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 20.0% | 21.8% | 9.9% | 0.096 | 26.0% |
| 4 anos | Top 20 | 15.2% | 16.5% | 6.9% | 0.096 | 24.5% |
| 4 anos | Top 30 | 18.5% | 20.0% | 11.2% | 0.096 | 24.1% |
| 5 anos | Top 10 | 16.3% | 17.9% | 6.1% | 0.089 | 24.0% |
| 5 anos | Top 20 | 14.7% | 16.0% | 7.1% | 0.089 | 23.6% |
| 5 anos | Top 30 | 18.1% | 19.3% | 10.6% | 0.089 | 24.1% |
| 6 anos | Top 10 | 16.3% | 17.8% | 7.6% | 0.097 | 24.0% |
| 6 anos | Top 20 | 16.7% | 18.0% | 10.3% | 0.097 | 24.6% |
| 6 anos | Top 30 | 17.1% | 18.5% | 9.5% | 0.097 | 23.7% |
| 7 anos | Top 10 | 17.1% | 18.6% | 6.9% | 0.107 | 24.2% |
| 7 anos | Top 20 | 17.4% | 19.2% | 10.0% | 0.107 | 24.1% |
| 7 anos | Top 30 | 17.6% | 19.0% | 10.5% | 0.107 | 23.4% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 17.2% | 18.6% | 17.4% | 0.011 | 27.6% |
| 4 anos | Top 20 | 18.0% | 19.5% | 18.5% | 0.011 | 24.9% |
| 4 anos | Top 30 | 18.8% | 20.1% | 19.4% | 0.011 | 20.9% |
| 5 anos | Top 10 | 22.4% | 25.0% | 26.9% | 0.018 | 28.6% |
| 5 anos | Top 20 | 19.7% | 21.3% | 23.1% | 0.018 | 23.4% |
| 5 anos | Top 30 | 17.8% | 19.5% | 20.5% | 0.018 | 22.2% |
| 6 anos | Top 10 | 21.7% | 24.5% | 25.1% | 0.015 | 27.6% |
| 6 anos | Top 20 | 19.7% | 21.5% | 22.7% | 0.015 | 24.7% |
| 6 anos | Top 30 | 17.4% | 19.0% | 18.4% | 0.015 | 21.5% |
| 7 anos | Top 10 | 18.1% | 21.0% | 20.4% | 0.014 | 26.3% |
| 7 anos | Top 20 | 19.7% | 21.6% | 21.7% | 0.014 | 23.7% |
| 7 anos | Top 30 | 18.2% | 19.9% | 19.3% | 0.014 | 22.2% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 35.3% (n=1253) | 15.3% (n=98) | **21.2%** (n=99) | +5.9% | 4.0% | **3.0%** |
| **BR** | Holdout 21–25 | 32.8% (n=1526) | 26.3% (n=99) | **27.0%** (n=100) | +0.7% | 12.0% | **14.0%** |
| **BR** | Total 16–25 | 33.9% (n=2779) | 20.8% (n=197) | **24.1%** (n=199) | +3.3% | 8.0% | **8.5%** |
| **US** | Diagnóstico 16–20 | 21.5% (n=2103) | 41.0% (n=100) | **22.0%** (n=100) | -19.0% | 4.0% | **3.0%** |
| **US** | Holdout 21–25 | 18.7% (n=2228) | 43.0% (n=100) | **25.5%** (n=98) | -17.5% | 6.0% | **3.0%** |
| **US** | Total 16–25 | 20.1% (n=4331) | 42.0% (n=200) | **23.7%** (n=198) | -18.3% | 5.0% | **3.0%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2019-04-30` | DIAGNOSTIC_2016_2020 | -2.2% | 7.5% | -9.7% | -13.7% |
| `2021-04-30` | HOLDOUT_2021_2025 | -11.3% | -1.0% | -10.4% | -9.3% |
| `2022-04-30` | HOLDOUT_2021_2025 | -8.7% | -4.9% | -3.8% | -3.2% |
| `2024-04-30` | HOLDOUT_2021_2025 | 11.8% | 16.3% | -4.5% | 7.3% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2021-04-30` | **TEND3** | NON_FINANCIAL | 73 | Fast Grower | 8.9 | 17.4% | 52.4% | **-77.4%** | -134.2% | -195.6% | Colapso operacional em T+1 (EBIT -134%, LL -196%); Conversão FCF/Lucro moderada/baixa (52%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,DECELERATING_MOMENTUM) |
| `2019-04-30` | **IRBR3** | FINANCIAL | 67 | Stalwart | n/d | n/d | n/d | **-67.1%** | n/d | -0.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |
| `2022-04-30` | **ALLD3** | NON_FINANCIAL | 75 | Fast Grower | 2.4 | 29.3% | 10.9% | **-63.3%** | -49.1% | -73.6% | Colapso operacional em T+1 (EBIT -49%, LL -74%); Conversão FCF/Lucro moderada/baixa (11%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION) |
| `2022-04-30` | **AZEV4** | NON_FINANCIAL | 66 | Value Trap | 0.7 | 178.2% | -67.6% | **-61.0%** | -157.0% | -142.1% | Colapso operacional em T+1 (EBIT -157%, LL -142%); Conversão FCF/Lucro moderada/baixa (-68%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,LOSS_IN_SERIES) |
| `2022-04-30` | **LJQQ3** | NON_FINANCIAL | 70 | Fast Grower | 9.2 | 29.7% | 108.5% | **-52.2%** | -46.6% | -127.4% | Colapso operacional em T+1 (EBIT -47%, LL -127%) |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 14.6% | 23.4% | -8.8% | 15.4% |
| `2018-04-30` | DIAGNOSTIC_2016_2020 | 1.4% | 13.4% | -11.9% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 68.6% | 80.9% | -12.3% | 43.6% |
| `2022-04-30` | HOLDOUT_2021_2025 | 2.7% | 6.1% | -3.4% | 0.9% |
| `2023-04-30` | HOLDOUT_2021_2025 | 40.8% | 61.7% | -21.0% | 22.7% |
| `2025-04-30` | HOLDOUT_2021_2025 | 52.1% | 55.9% | -3.7% | 29.4% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2019-04-30` | **OXY** | CYCLICAL | 82 | Cyclical | 10.0 | 58.9% | 78.0% | **-69.0%** | -79.1% | -123.8% | Colapso operacional em T+1 (EBIT -79%, LL -124%); Ativo cíclico possivelmente pontuado próximo ao topo de ciclo/margem; Entrou com alerta WARNING (NEGATIVE_OR_TINY_EQUITY,LOSS_IN_SERIES) |
| `2023-04-30` | **HUM** | NON_FINANCIAL | 85 | Fast Grower | 15.2 | 17.6% | 91.8% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 84 | Stalwart | 20.2 | 58.7% | 110.0% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **FIX** | NON_FINANCIAL | 88 | Fast Grower | 12.9 | 22.8% | 109.2% | **-33.1%** | +8.9% | +1.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **HST** | REIT | 87 | Stalwart | 25.0 | 6.4% | 134.6% | **-31.0%** | +50.8% | -15.4% | Entrou com alerta WARNING (DECELERATING_MOMENTUM) |

### 5.3 Auditoria Explícita de Viés de Sobrevivência (*Survivorship Bias*) e Lacunas de Dados

> **Transparência obrigatória:**
> 1. **B3 (CVM):** A ingestão usa `cad_cia_aberta.csv` + `fca_cia_aberta_2015..2025.zip` (incluindo empresas **canceladas/deslistadas**). A tabela abaixo contabiliza exatamente quantas empresas com balanços arquivados na CVM em cada ano ficaram **sem série de preço** no Yahoo Finance (ex.: deslistagens, OPAs, fusões, falências) ou desapareceram durante a janela de 12 meses.
> 2. **EUA (S&P 500 / SEC EDGAR):** O universo US parte de `app/src/main/assets/sp500_universe.json` (composição **atual** do S&P 500, deduplicada por CIK). **Isso introduz viés de sobrevivência estrutural nos retornos históricos do S&P 500** (empresas removidas do índice ou falidas entre 2016 e 2025, como SVB/SIVB, Signature Bank, First Republic, Bed Bath & Beyond, etc., não estão na lista de constituintes atuais). Portanto, retornos absolutos do universo US contra o `^GSPC` devem ser lidos com forte desconto; a comparação mais limpa contra o viés de sobrevivência no US é o **ranking relativo interno** (IC de Spearman, spread Q5−Q1 e diferença **Candidato v7 vs. Baseline v6** sobre exatamente o mesmo pool de ativos).
> 3. **Quarentena (`DataQualityGate`) e Lacuna `composicao_capital` pré-2020 na CVM:** Observações colocadas em quarentena (`QUARANTINED`) foram rigorosamente excluídas dos percentis e de todas as carteiras simuladas do Candidato v7 (B3: `2274`/`3833` obs; US: `813`/`4687` obs). Na B3, quando o CSV `composicao_capital` está ausente em ZIPs históricos da CVM anteriores a 2020, o parser recorre ao número de ações implícito da linha DRE `3.99` (Lucro por Ação); emissores sem ambos permanecem corretamente em quarentena `MISSING_SHARES_OR_MARKET_CAP` (`n = 99` obs auditáveis no Top 20 B3 Diagnóstico vs. `n = 100` no Holdout `2021–2025`).

| Mercado | Data Corte | Emissores c/ Balanço <= T | Com Preço em T | **Sem Preço em T (Viés)** | Com Retorno 12m | **Sumiram em T→T+12m** | Auditáveis via Balanço T+1 |
|---|---|---:|---:|---:|---:|---:|---:|
| BR | `2016-04-30` | 323 | 177 | **146** | 177 | **0** | 235 |
| BR | `2017-04-30` | 328 | 180 | **148** | 180 | **0** | 239 |
| BR | `2018-04-30` | 339 | 186 | **153** | 185 | **1** | 254 |
| BR | `2019-04-30` | 348 | 186 | **162** | 186 | **0** | 260 |
| BR | `2020-04-30` | 350 | 194 | **156** | 194 | **0** | 265 |
| BR | `2021-04-30` | 394 | 233 | **161** | 233 | **0** | 293 |
| BR | `2022-04-30` | 401 | 252 | **149** | 251 | **1** | 319 |
| BR | `2023-04-30` | 391 | 251 | **140** | 251 | **0** | 312 |
| BR | `2024-04-30` | 386 | 253 | **133** | 253 | **0** | 307 |
| BR | `2025-04-30` | 386 | 260 | **126** | 260 | **0** | 295 |
| US | `2016-04-30` | 439 | 437 | **2** | 437 | **0** | 404 |
| US | `2017-04-30` | 443 | 442 | **1** | 442 | **0** | 408 |
| US | `2018-04-30` | 451 | 450 | **1** | 450 | **0** | 421 |
| US | `2019-04-30` | 457 | 456 | **1** | 456 | **0** | 428 |
| US | `2020-04-30` | 467 | 466 | **1** | 466 | **0** | 442 |
| US | `2021-04-30` | 474 | 474 | **0** | 474 | **0** | 415 |
| US | `2022-04-30` | 480 | 480 | **0** | 480 | **0** | 443 |
| US | `2023-04-30` | 481 | 481 | **0** | 481 | **0** | 443 |
| US | `2024-04-30` | 488 | 488 | **0** | 488 | **0** | 459 |
| US | `2025-04-30` | 492 | 492 | **0** | 492 | **0** | 468 |
