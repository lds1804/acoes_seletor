# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `68` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`18.95 s`** total (DuckDB load: `5.79 s` | JVM batch + JSON: `11.96 s` | Motor Kotlin puro somado em todas as 80 execuções: `2013.7 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.047 | **-0.145** | 21.3% | **65.5%** | 47.7% | 19.4% | **8.3%** |
| **BR** | Holdout 21–25 | 0.142 | **0.192** | 14.1% | **11.1%** | 9.8% | 24.2% | **35.0%** |
| **BR** | Total 16–25 | 0.048 | **0.136** | 17.7% | **18.8%** | 15.3% | 21.8% | **32.1%** |
| **US** | Diagnóstico 16–20 | 0.023 | **-0.014** | 21.1% | **19.2%** | 15.4% | 39.0% | **17.2%** |
| **US** | Holdout 21–25 | 0.038 | **0.058** | 22.8% | **21.7%** | 11.9% | 42.0% | **17.0%** |
| **US** | Total 16–25 | 0.030 | **0.022** | 22.0% | **20.5%** | 13.6% | 40.5% | **17.1%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 40.4% | 27.8% | 29.0% | 30.5% | 19.5% | -20.9% | NÃO (2/4 degraus +, spread -20.9%) | -0.047 | 40.0% | 0.580 |
| **Candidato v7 (12m)** | 102.6% | 17.9% | 117.0% | 66.8% | 20.1% | -82.5% | NÃO (1/4 degraus +, spread -82.5%) | -0.145 | 0.0% | n/d |
| Baseline v6 (24m) | 97.9% | 54.4% | 55.6% | 41.2% | 34.0% | -63.9% | NÃO (1/4 degraus +, spread -63.9%) | -0.048 | 40.0% | 0.564 |
| **Candidato v7 (24m)** | 79.0% | 30.9% | 28.7% | 56.3% | 22.0% | -57.0% | NÃO (1/4 degraus +, spread -57.0%) | -0.177 | 0.0% | n/d |

#### BR — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 0.8% | 4.8% | 5.4% | 11.1% | 13.4% | +12.6% | SIM (estrita) | 0.142 | 100.0% | 0.005 |
| **Candidato v7 (12m)** | -0.9% | 2.8% | 8.6% | 9.6% | 12.6% | +13.5% | SIM (estrita) | 0.192 | 100.0% | 0.009 |
| Baseline v6 (24m) | 13.0% | 19.5% | 4.1% | 20.7% | 24.2% | +11.3% | PARCIAL (3/4 degraus +, spread +11.3%) | 0.113 | 75.0% | 0.084 |
| **Candidato v7 (24m)** | -11.8% | 17.5% | 20.0% | 24.9% | 22.4% | +34.1% | PARCIAL (3/4 degraus +, spread +34.1%) | 0.194 | 100.0% | 0.013 |

#### BR — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 20.6% | 16.3% | 17.2% | 20.8% | 16.5% | -4.1% | NÃO (2/4 degraus +, spread -4.1%) | 0.048 | 70.0% | 0.363 |
| **Candidato v7 (12m)** | 16.3% | 5.3% | 26.7% | 19.1% | 13.8% | -2.5% | NÃO (1/4 degraus +, spread -2.5%) | 0.136 | 83.3% | 0.091 |
| Baseline v6 (24m) | 60.2% | 38.9% | 32.7% | 32.1% | 29.7% | -30.5% | NÃO (0/4 degraus +, spread -30.5%) | 0.023 | 55.6% | 0.672 |
| **Candidato v7 (24m)** | 6.4% | 20.2% | 21.7% | 31.2% | 22.3% | +15.9% | PARCIAL (3/4 degraus +, spread +15.9%) | 0.120 | 80.0% | 0.206 |

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 22.1% | 19.0% | 16.6% | 15.9% | 8.1% | 26.6% | 18.0% | 24.1% | 15.8% | 17.4% | -4.7% |
| **Candidato v7** | -9.3% | 7.0% | 0.4% | 5.2% | 8.0% | 9.4% | 8.8% | 10.4% | 16.8% | 8.5% | +17.7% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.6% | 24.4% | 22.0% | 20.3% | 25.2% | +5.6% | NÃO (2/4 degraus +, spread +5.6%) | 0.023 | 40.0% | 0.654 |
| **Candidato v7 (12m)** | 26.1% | 22.6% | 23.6% | 22.2% | 22.5% | -3.6% | NÃO (2/4 degraus +, spread -3.6%) | -0.014 | 60.0% | 0.674 |
| Baseline v6 (24m) | 38.5% | 42.8% | 42.0% | 40.1% | 42.2% | +3.7% | NÃO (2/4 degraus +, spread +3.7%) | 0.029 | 40.0% | 0.533 |
| **Candidato v7 (24m)** | 47.0% | 41.2% | 42.3% | 40.7% | 42.4% | -4.6% | NÃO (2/4 degraus +, spread -4.6%) | 0.007 | 40.0% | 0.826 |

#### US — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 16.3% | 14.7% | 10.5% | 11.8% | 17.4% | +1.2% | NÃO (2/4 degraus +, spread +1.2%) | 0.038 | 60.0% | 0.396 |
| **Candidato v7 (12m)** | 22.8% | 14.7% | 12.1% | 13.2% | 18.9% | -3.9% | NÃO (2/4 degraus +, spread -3.9%) | 0.058 | 80.0% | 0.126 |
| Baseline v6 (24m) | 29.3% | 21.4% | 27.1% | 27.4% | 30.4% | +1.1% | PARCIAL (3/4 degraus +, spread +1.1%) | 0.069 | 50.0% | 0.353 |
| **Candidato v7 (24m)** | 49.9% | 28.8% | 20.8% | 30.1% | 35.6% | -14.3% | NÃO (2/4 degraus +, spread -14.3%) | 0.067 | 100.0% | 0.065 |

#### US — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 17.9% | 19.6% | 16.3% | 16.1% | 21.3% | +3.4% | NÃO (2/4 degraus +, spread +3.4%) | 0.030 | 50.0% | 0.326 |
| **Candidato v7 (12m)** | 24.4% | 18.6% | 17.8% | 17.7% | 20.7% | -3.7% | NÃO (1/4 degraus +, spread -3.7%) | 0.022 | 70.0% | 0.370 |
| Baseline v6 (24m) | 34.4% | 33.3% | 35.4% | 34.4% | 36.9% | +2.5% | NÃO (2/4 degraus +, spread +2.5%) | 0.047 | 44.4% | 0.216 |
| **Candidato v7 (24m)** | 48.3% | 35.7% | 32.8% | 36.0% | 39.3% | -8.9% | NÃO (2/4 degraus +, spread -8.9%) | 0.034 | 66.7% | 0.162 |

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 19.9% | 16.0% | 19.5% | 19.6% | 14.6% | 17.9% | 14.4% | 17.7% | 19.7% | 22.9% | +3.1% |
| **Candidato v7** | 26.3% | 22.5% | 19.3% | 18.0% | 18.7% | 17.0% | 17.5% | 17.9% | 19.7% | 21.6% | -4.7% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 17.7% | 408.5% | 18.3% | -0.8% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 17.1% | 383.4% | 17.7% | -0.8% |
| **Candidato v7 Top 20 (completo)** | 18.8% | 180.5% | 21.4% | -9.9% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 18.5% | 176.4% | 21.0% | -9.9% |
| Universo Equal-Weight (elegíveis) | 13.7% | 115.9% | 16.4% | n/d |
| Benchmark (`^BVSP`) | 15.3% | 135.3% | 17.2% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 22.0% | 629.7% | 24.9% | -3.7% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 20.0% | 520.2% | 22.7% | -3.7% |
| **Candidato v7 Top 20 (completo)** | 20.5% | 543.0% | 22.7% | -0.5% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 17.7% | 411.8% | 19.3% | -1.2% |
| Universo Equal-Weight (elegíveis) | 18.6% | 450.3% | 19.9% | n/d |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 19.2% | 21.0% | 12.6% | 0.124 | 25.0% |
| 4 anos | Top 20 | 20.1% | 22.4% | 12.7% | 0.124 | 29.5% |
| 4 anos | Top 30 | 19.8% | 22.0% | 12.3% | 0.124 | 29.0% |
| 5 anos | Top 10 | 18.0% | 19.9% | 11.3% | 0.124 | 25.0% |
| 5 anos | Top 20 | 20.4% | 22.7% | 13.0% | 0.124 | 33.0% |
| 5 anos | Top 30 | 20.4% | 22.4% | 13.0% | 0.124 | 29.0% |
| 6 anos | Top 10 | 14.9% | 16.8% | 7.8% | 0.136 | 30.0% |
| 6 anos | Top 20 | 18.7% | 21.4% | 11.1% | 0.136 | 31.2% |
| 6 anos | Top 30 | 20.7% | 22.9% | 13.3% | 0.136 | 29.6% |
| 7 anos | Top 10 | 12.9% | 15.2% | 5.6% | 0.136 | 28.3% |
| 7 anos | Top 20 | 18.8% | 21.4% | 11.1% | 0.136 | 32.1% |
| 7 anos | Top 30 | 18.6% | 21.0% | 10.9% | 0.136 | 31.5% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 17.3% | 18.9% | 17.3% | 0.020 | 23.5% |
| 4 anos | Top 20 | 20.1% | 21.8% | 20.6% | 0.020 | 18.7% |
| 4 anos | Top 30 | 19.5% | 21.1% | 20.1% | 0.020 | 17.5% |
| 5 anos | Top 10 | 19.4% | 21.7% | 22.5% | 0.027 | 24.2% |
| 5 anos | Top 20 | 20.5% | 22.4% | 23.2% | 0.027 | 16.7% |
| 5 anos | Top 30 | 18.8% | 20.4% | 20.7% | 0.027 | 16.5% |
| 6 anos | Top 10 | 22.3% | 25.2% | 26.0% | 0.023 | 25.0% |
| 6 anos | Top 20 | 20.1% | 22.1% | 20.9% | 0.023 | 17.2% |
| 6 anos | Top 30 | 19.1% | 20.9% | 20.6% | 0.023 | 16.5% |
| 7 anos | Top 10 | 19.5% | 22.0% | 21.5% | 0.022 | 24.0% |
| 7 anos | Top 20 | 20.5% | 22.7% | 21.7% | 0.022 | 17.1% |
| 7 anos | Top 30 | 18.4% | 20.2% | 18.9% | 0.022 | 16.2% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 34.4% (n=1252) | 19.4% (n=98) | **8.3%** (n=12) | -11.1% | 5.0% | **0.0%** |
| **BR** | Holdout 21–25 | 32.8% (n=1516) | 24.2% (n=99) | **35.0%** (n=100) | +10.8% | 11.0% | **11.0%** |
| **BR** | Total 16–25 | 33.5% (n=2768) | 21.8% (n=197) | **32.1%** (n=112) | +10.3% | 8.0% | **9.8%** |
| **US** | Diagnóstico 16–20 | 20.0% (n=2087) | 39.0% (n=100) | **17.2%** (n=99) | -21.8% | 4.0% | **3.0%** |
| **US** | Holdout 21–25 | 17.4% (n=2215) | 42.0% (n=100) | **17.0%** (n=100) | -25.0% | 6.0% | **3.0%** |
| **US** | Total 16–25 | 18.7% (n=4302) | 40.5% (n=200) | **17.1%** (n=199) | -23.4% | 5.0% | **3.0%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2021-04-30` | HOLDOUT_2021_2025 | -9.9% | -0.8% | -9.1% | -9.3% |
| `2022-04-30` | HOLDOUT_2021_2025 | -2.9% | 6.9% | -9.8% | -3.2% |
| `2024-04-30` | HOLDOUT_2021_2025 | 12.8% | 14.9% | -2.1% | 7.3% |
| `2025-04-30` | HOLDOUT_2021_2025 | 22.4% | 24.8% | -2.4% | 38.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2021-04-30` | **TEND3** | NON_FINANCIAL | 71 | Fast Grower | n/d | 17.4% | 52.4% | **-77.4%** | -134.2% | -195.6% | Colapso operacional em T+1 (EBIT -134%, LL -196%); Conversão FCF/Lucro moderada/baixa (52%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,DECELERATING_MOMENTUM); Cobertura parcial de métricas (73%) — percentis de poucos indicadores |
| `2021-04-30` | **MGLU3** | NON_FINANCIAL | 61 | Fast Grower | 145.4 | 14.3% | 84.7% | **-75.6%** | -42.9% | +50.8% | Colapso operacional em T+1 (EBIT -43%, LL +51%); Entrou com alerta WARNING (DECELERATING_MOMENTUM) |
| `2022-04-30` | **LJQQ3** | NON_FINANCIAL | 64 | Asset Play | n/d | 29.7% | 108.5% | **-52.2%** | -46.6% | -127.4% | Colapso operacional em T+1 (EBIT -47%, LL -127%) |
| `2021-04-30` | **CYRE3** | NON_FINANCIAL | 74 | Asset Play | 0.5 | 27.2% | 126.8% | **-37.5%** | -51.8% | -48.1% | Colapso operacional em T+1 (EBIT -52%, LL -48%); Entrou com alerta WARNING (DECELERATING_MOMENTUM,LOSS_IN_SERIES) |
| `2021-04-30` | **LREN3** | NON_FINANCIAL | 63 | Stalwart | 0.9 | 13.0% | n/d | **-34.2%** | -5.0% | -42.2% | Colapso operacional em T+1 (EBIT -5%, LL -42%); DFC/CapEx ausente (sem filtro efetivo de conversão de caixa); Entrou com alerta WARNING (MISSING_CASHFLOW_DATA,DECELERATING_MOMENTUM,LOSS_IN_SERIES); Cobertura parcial de métricas (73%) — percentis de poucos indicadores |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2018-04-30` | DIAGNOSTIC_2016_2020 | -0.5% | 13.4% | -13.8% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 72.6% | 80.9% | -8.3% | 43.6% |
| `2022-04-30` | HOLDOUT_2021_2025 | 2.3% | 6.1% | -3.8% | 0.9% |
| `2023-04-30` | HOLDOUT_2021_2025 | 36.3% | 61.7% | -25.5% | 22.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2023-04-30` | **HUM** | NON_FINANCIAL | 78 | Fast Grower | 15.2 | 17.6% | 91.8% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **LUV** | NON_FINANCIAL | 72 | Fast Grower | 12.8 | 22.9% | 89.5% | **-42.1%** | -7.8% | -6.7% | Entrou com alerta WARNING (DECELERATING_MOMENTUM) |
| `2022-04-30` | **KEY** | FINANCIAL | 69 | Stalwart | n/d | n/d | 102.8% | **-39.2%** | n/d | -27.0% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **NTAP** | NON_FINANCIAL | 71 | Stalwart | 13.8 | n/d | 635.0% | **-36.1%** | +8.5% | +1438.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 75 | Stalwart | 20.2 | 58.7% | 110.0% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |

### 5.3 Auditoria Explícita de Viés de Sobrevivência (*Survivorship Bias*) e Lacunas de Dados

> **Transparência obrigatória:**
> 1. **B3 (CVM):** A ingestão usa `cad_cia_aberta.csv` + `fca_cia_aberta_2015..2025.zip` (incluindo empresas **canceladas/deslistadas**). A tabela abaixo contabiliza exatamente quantas empresas com balanços arquivados na CVM em cada ano ficaram **sem série de preço** no Yahoo Finance (ex.: deslistagens, OPAs, fusões, falências) ou desapareceram durante a janela de 12 meses.
> 2. **EUA (S&P 500 / SEC EDGAR):** O universo US parte de `app/src/main/assets/sp500_universe.json` (composição **atual** do S&P 500, deduplicada por CIK). **Isso introduz viés de sobrevivência estrutural nos retornos históricos do S&P 500** (empresas removidas do índice ou falidas entre 2016 e 2025, como SVB/SIVB, Signature Bank, First Republic, Bed Bath & Beyond, etc., não estão na lista de constituintes atuais). Portanto, retornos absolutos do universo US contra o `^GSPC` devem ser lidos com forte desconto; a comparação mais limpa contra o viés de sobrevivência no US é o **ranking relativo interno** (IC de Spearman, spread Q5−Q1 e diferença **Candidato v7 vs. Baseline v6** sobre exatamente o mesmo pool de ativos).
> 3. **Quarentena (`DataQualityGate`) e Lacuna `composicao_capital` pré-2020 na CVM:** Observações colocadas em quarentena (`QUARANTINED`) foram rigorosamente excluídas dos percentis e de todas as carteiras simuladas do Candidato v7 (B3: `2817`/`3833` obs; US: `1058`/`4687` obs). Na B3, os ZIPs históricos da CVM anteriores a 2020 frequentemente não traziam o CSV `composicao_capital`, deixando `period_end_shares = null` e acionando corretamente a quarentena `MISSING_SHARES_OR_MARKET_CAP` em `2016–2019` (`n = 17` observações elegíveis no Top 20 B3 Diagnóstico vs. `n = 100` no Holdout `2021–2025`).

| Mercado | Data Corte | Emissores c/ Balanço <= T | Com Preço em T | **Sem Preço em T (Viés)** | Com Retorno 12m | **Sumiram em T→T+12m** | Auditáveis via Balanço T+1 |
|---|---|---:|---:|---:|---:|---:|---:|
| BR | `2016-04-30` | 323 | 177 | **146** | 177 | **0** | 235 |
| BR | `2017-04-30` | 328 | 180 | **148** | 180 | **0** | 238 |
| BR | `2018-04-30` | 339 | 186 | **153** | 185 | **1** | 254 |
| BR | `2019-04-30` | 348 | 186 | **162** | 186 | **0** | 260 |
| BR | `2020-04-30` | 350 | 194 | **156** | 194 | **0** | 265 |
| BR | `2021-04-30` | 394 | 233 | **161** | 233 | **0** | 293 |
| BR | `2022-04-30` | 401 | 252 | **149** | 251 | **1** | 317 |
| BR | `2023-04-30` | 391 | 251 | **140** | 251 | **0** | 311 |
| BR | `2024-04-30` | 386 | 253 | **133** | 253 | **0** | 303 |
| BR | `2025-04-30` | 386 | 260 | **126** | 260 | **0** | 292 |
| US | `2016-04-30` | 439 | 437 | **2** | 437 | **0** | 401 |
| US | `2017-04-30` | 443 | 442 | **1** | 442 | **0** | 405 |
| US | `2018-04-30` | 451 | 450 | **1** | 450 | **0** | 415 |
| US | `2019-04-30` | 457 | 456 | **1** | 456 | **0** | 427 |
| US | `2020-04-30` | 467 | 466 | **1** | 466 | **0** | 439 |
| US | `2021-04-30` | 474 | 474 | **0** | 474 | **0** | 412 |
| US | `2022-04-30` | 480 | 480 | **0** | 480 | **0** | 442 |
| US | `2023-04-30` | 481 | 481 | **0** | 481 | **0** | 440 |
| US | `2024-04-30` | 488 | 488 | **0** | 488 | **0** | 455 |
| US | `2025-04-30` | 492 | 492 | **0** | 492 | **0** | 466 |
