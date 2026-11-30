# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `60` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`22.30 s`** total (DuckDB load: `6.08 s` | JVM batch + JSON: `14.31 s` | Motor Kotlin puro somado em todas as 80 execuções: `2412.6 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.038 | **0.063** | 21.2% | **24.3%** | 17.9% | 15.3% | **24.0%** |
| **BR** | Holdout 21–25 | 0.125 | **0.181** | 11.2% | **7.7%** | 9.8% | 24.2% | **29.3%** |
| **BR** | Total 16–25 | 0.044 | **0.122** | 16.1% | **15.7%** | 13.8% | 19.8% | **26.6%** |
| **US** | Diagnóstico 16–20 | 0.030 | **0.017** | 22.9% | **19.4%** | 15.4% | 42.0% | **21.0%** |
| **US** | Holdout 21–25 | 0.051 | **0.042** | 23.9% | **22.5%** | 11.9% | 42.0% | **17.0%** |
| **US** | Total 16–25 | 0.040 | **0.029** | 23.4% | **20.9%** | 13.6% | 42.0% | **19.0%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 29.9% | 39.1% | 42.7% | 18.4% | 19.5% | -10.4% | NÃO (3/4 degraus +, spread -10.4%) | -0.038 | 60.0% | 0.640 |
| **Candidato v7 (12m)** | 15.1% | 40.4% | 45.3% | 24.1% | 22.9% | +7.8% | NÃO (2/4 degraus +, spread +7.8%) | 0.063 | 60.0% | 0.167 |
| Baseline v6 (24m) | 51.2% | 97.2% | 71.1% | 34.7% | 33.9% | -17.3% | NÃO (1/4 degraus +, spread -17.3%) | -0.044 | 40.0% | 0.666 |
| **Candidato v7 (24m)** | 29.2% | 49.0% | 88.5% | 50.6% | 48.1% | +18.9% | NÃO (2/4 degraus +, spread +18.9%) | 0.068 | 80.0% | 0.255 |

#### BR — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 1.2% | 3.8% | 5.1% | 9.6% | 11.8% | +10.6% | SIM (estrita) | 0.125 | 100.0% | 0.011 |
| **Candidato v7 (12m)** | -6.2% | 7.4% | 12.9% | 7.4% | 11.1% | +17.3% | PARCIAL (3/4 degraus +, spread +17.3%) | 0.181 | 80.0% | 0.034 |
| Baseline v6 (24m) | 14.3% | 16.9% | 7.2% | 17.7% | 20.9% | +6.6% | PARCIAL (3/4 degraus +, spread +6.6%) | 0.088 | 75.0% | 0.166 |
| **Candidato v7 (24m)** | 0.3% | 5.6% | 28.4% | 23.9% | 15.8% | +15.4% | NÃO (2/4 degraus +, spread +15.4%) | 0.161 | 100.0% | 0.053 |

#### BR — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 15.5% | 21.4% | 23.9% | 14.0% | 15.6% | +0.1% | PARCIAL (3/4 degraus +, spread +0.1%) | 0.044 | 80.0% | 0.376 |
| **Candidato v7 (12m)** | 4.4% | 23.9% | 29.1% | 15.7% | 17.0% | +12.6% | PARCIAL (3/4 degraus +, spread +12.6%) | 0.122 | 70.0% | 0.010 |
| Baseline v6 (24m) | 34.8% | 61.5% | 42.7% | 27.1% | 28.1% | -6.7% | NÃO (2/4 degraus +, spread -6.7%) | 0.015 | 55.6% | 0.808 |
| **Candidato v7 (24m)** | 16.4% | 29.7% | 61.8% | 38.7% | 33.7% | +17.4% | NÃO (2/4 degraus +, spread +17.4%) | 0.110 | 88.9% | 0.020 |

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 11.5% | 19.7% | 8.5% | 34.3% | 19.2% | 28.7% | 9.2% | 18.8% | 16.0% | 15.2% | +3.8% |
| **Candidato v7** | 0.8% | 7.8% | 24.7% | 23.8% | 29.1% | 29.9% | 15.4% | 16.0% | 20.3% | 14.0% | +13.2% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.4% | 24.0% | 21.8% | 20.4% | 25.3% | +5.9% | NÃO (2/4 degraus +, spread +5.9%) | 0.030 | 40.0% | 0.541 |
| **Candidato v7 (12m)** | 24.0% | 24.0% | 22.4% | 24.6% | 23.5% | -0.5% | NÃO (2/4 degraus +, spread -0.5%) | 0.017 | 60.0% | 0.632 |
| Baseline v6 (24m) | 39.3% | 41.1% | 41.6% | 40.3% | 42.6% | +3.2% | PARCIAL (3/4 degraus +, spread +3.2%) | 0.037 | 60.0% | 0.427 |
| **Candidato v7 (24m)** | 42.9% | 44.6% | 41.2% | 47.0% | 42.8% | -0.1% | NÃO (2/4 degraus +, spread -0.1%) | 0.044 | 40.0% | 0.392 |

#### US — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.3% | 14.7% | 10.6% | 11.5% | 18.3% | -1.0% | NÃO (2/4 degraus +, spread -1.0%) | 0.051 | 80.0% | 0.246 |
| **Candidato v7 (12m)** | 25.9% | 14.2% | 13.0% | 13.9% | 15.5% | -10.3% | NÃO (2/4 degraus +, spread -10.3%) | 0.042 | 60.0% | 0.280 |
| Baseline v6 (24m) | 29.1% | 21.5% | 27.6% | 27.2% | 30.5% | +1.3% | NÃO (2/4 degraus +, spread +1.3%) | 0.075 | 50.0% | 0.324 |
| **Candidato v7 (24m)** | 43.3% | 41.4% | 24.7% | 25.1% | 29.4% | -13.9% | NÃO (2/4 degraus +, spread -13.9%) | 0.038 | 75.0% | 0.322 |

#### US — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.3% | 19.3% | 16.2% | 15.9% | 21.8% | +2.5% | NÃO (1/4 degraus +, spread +2.5%) | 0.040 | 60.0% | 0.180 |
| **Candidato v7 (12m)** | 24.9% | 19.1% | 17.7% | 19.2% | 19.5% | -5.4% | NÃO (2/4 degraus +, spread -5.4%) | 0.029 | 60.0% | 0.222 |
| Baseline v6 (24m) | 34.8% | 32.4% | 35.4% | 34.5% | 37.2% | +2.4% | NÃO (2/4 degraus +, spread +2.4%) | 0.054 | 55.6% | 0.160 |
| **Candidato v7 (24m)** | 43.1% | 43.2% | 33.9% | 37.3% | 36.9% | -6.2% | NÃO (2/4 degraus +, spread -6.2%) | 0.041 | 55.6% | 0.171 |

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 23.6% | 15.1% | 19.6% | 19.1% | 14.9% | 17.5% | 15.0% | 16.9% | 19.6% | 24.0% | +0.4% |
| **Candidato v7** | 24.0% | 25.8% | 21.8% | 16.4% | 19.2% | 16.2% | 18.9% | 19.5% | 17.3% | 21.8% | -2.2% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 16.1% | 344.8% | 16.8% | -4.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 15.5% | 323.9% | 16.2% | -4.9% |
| **Candidato v7 Top 20 (completo)** | 15.7% | 329.3% | 16.5% | -7.6% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 15.7% | 329.3% | 16.5% | -7.6% |
| Universo Equal-Weight (elegíveis) | 16.3% | 351.8% | 18.1% | n/d |
| Benchmark (`^BVSP`) | 13.8% | 263.0% | 15.4% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 23.4% | 717.9% | 26.2% | -0.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 21.2% | 586.5% | 23.8% | -3.2% |
| **Candidato v7 Top 20 (completo)** | 20.9% | 569.5% | 23.0% | -0.6% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 19.2% | 479.4% | 20.8% | 1.0% |
| Universo Equal-Weight (elegíveis) | 18.9% | 462.4% | 20.1% | n/d |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 14.0% | 14.8% | 11.2% | 0.105 | 29.0% |
| 4 anos | Top 20 | 18.4% | 19.6% | 10.3% | 0.105 | 26.0% |
| 4 anos | Top 30 | 18.0% | 18.8% | 11.5% | 0.105 | 23.3% |
| 5 anos | Top 10 | 12.3% | 12.9% | 8.3% | 0.102 | 29.0% |
| 5 anos | Top 20 | 15.2% | 16.3% | 5.9% | 0.102 | 26.6% |
| 5 anos | Top 30 | 15.8% | 16.8% | 8.6% | 0.102 | 24.7% |
| 6 anos | Top 10 | 12.3% | 13.0% | 7.2% | 0.112 | 28.0% |
| 6 anos | Top 20 | 15.1% | 16.1% | 6.5% | 0.112 | 26.6% |
| 6 anos | Top 30 | 15.1% | 15.9% | 8.7% | 0.112 | 24.7% |
| 7 anos | Top 10 | 11.5% | 12.0% | 8.0% | 0.122 | 26.0% |
| 7 anos | Top 20 | 15.7% | 16.5% | 7.7% | 0.122 | 26.6% |
| 7 anos | Top 30 | 15.3% | 16.0% | 9.3% | 0.122 | 23.7% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 20.1% | 22.0% | 19.8% | 0.028 | 18.0% |
| 4 anos | Top 20 | 18.7% | 20.5% | 19.2% | 0.028 | 19.0% |
| 4 anos | Top 30 | 20.8% | 22.6% | 19.8% | 0.028 | 19.1% |
| 5 anos | Top 10 | 22.6% | 25.5% | 26.4% | 0.035 | 20.0% |
| 5 anos | Top 20 | 21.5% | 23.5% | 22.8% | 0.035 | 18.1% |
| 5 anos | Top 30 | 20.4% | 22.3% | 20.3% | 0.035 | 17.4% |
| 6 anos | Top 10 | 22.8% | 26.1% | 25.4% | 0.032 | 20.0% |
| 6 anos | Top 20 | 20.5% | 22.6% | 20.4% | 0.032 | 18.5% |
| 6 anos | Top 30 | 20.4% | 22.2% | 19.7% | 0.032 | 18.1% |
| 7 anos | Top 10 | 22.6% | 26.0% | 25.5% | 0.029 | 20.0% |
| 7 anos | Top 20 | 20.9% | 23.0% | 22.5% | 0.029 | 19.0% |
| 7 anos | Top 30 | 20.3% | 22.3% | 19.9% | 0.029 | 17.7% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 34.3% (n=1252) | 15.3% (n=98) | **24.0%** (n=100) | +8.7% | 4.0% | **4.0%** |
| **BR** | Holdout 21–25 | 31.8% (n=1526) | 24.2% (n=99) | **29.3%** (n=99) | +5.1% | 12.0% | **10.0%** |
| **BR** | Total 16–25 | 32.9% (n=2778) | 19.8% (n=197) | **26.6%** (n=199) | +6.8% | 8.0% | **7.0%** |
| **US** | Diagnóstico 16–20 | 21.4% (n=2133) | 42.0% (n=100) | **21.0%** (n=100) | -21.0% | 3.0% | **3.0%** |
| **US** | Holdout 21–25 | 17.9% (n=2256) | 42.0% (n=100) | **17.0%** (n=100) | -25.0% | 6.0% | **3.0%** |
| **US** | Total 16–25 | 19.6% (n=4389) | 42.0% (n=200) | **19.0%** (n=200) | -23.0% | 4.5% | **3.0%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 34.2% | 35.8% | -1.6% | 21.3% |
| `2021-04-30` | HOLDOUT_2021_2025 | -7.6% | -1.4% | -6.2% | -9.3% |
| `2023-04-30` | HOLDOUT_2021_2025 | 17.6% | 31.6% | -14.0% | 21.9% |
| `2025-04-30` | HOLDOUT_2021_2025 | 19.3% | 20.8% | -1.5% | 38.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2021-04-30` | **TEND3** | NON_FINANCIAL | 80 | Fast Grower | 8.9 | 17.4% | 52.4% | **-77.4%** | -134.2% | -195.6% | Colapso operacional em T+1 (EBIT -134%, LL -196%); Conversão FCF/Lucro moderada/baixa (52%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,DECELERATING_MOMENTUM) |
| `2019-04-30` | **IRBR3** | FINANCIAL | 73 | Stalwart | n/d | n/d | n/d | **-67.1%** | n/d | -0.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |
| `2022-04-30` | **ALLD3** | NON_FINANCIAL | 78 | Fast Grower | 2.4 | 29.3% | 56.7% | **-63.3%** | -49.1% | -73.6% | Colapso operacional em T+1 (EBIT -49%, LL -74%); Conversão FCF/Lucro moderada/baixa (57%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION) |
| `2022-04-30` | **LJQQ3** | NON_FINANCIAL | 68 | Fast Grower | 9.2 | 29.7% | 108.5% | **-52.2%** | -46.6% | -127.4% | Colapso operacional em T+1 (EBIT -47%, LL -127%) |
| `2021-04-30` | **USIM3** | CYCLICAL | 78 | Cyclical | 6.8 | 17.2% | 360.2% | **-48.8%** | +292.4% | +1248.2% | Ativo cíclico possivelmente pontuado próximo ao topo de ciclo/margem; Entrou com alerta WARNING (LOSS_IN_SERIES) |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 14.7% | 25.8% | -11.1% | 15.4% |
| `2018-04-30` | DIAGNOSTIC_2016_2020 | 5.3% | 13.3% | -8.0% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 65.8% | 79.0% | -13.2% | 43.6% |
| `2022-04-30` | HOLDOUT_2021_2025 | 2.1% | 8.9% | -6.7% | 0.9% |
| `2023-04-30` | HOLDOUT_2021_2025 | 37.0% | 64.3% | -27.3% | 22.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2019-04-30` | **BA** | NON_FINANCIAL | 84 | Fast Grower | 19.2 | 154.0% | 141.5% | **-62.3%** | -116.5% | -106.1% | Colapso operacional em T+1 (EBIT -116%, LL -106%); Entrou com alerta WARNING (NEGATIVE_OR_TINY_EQUITY) |
| `2023-04-30` | **HUM** | NON_FINANCIAL | 85 | Fast Grower | 15.2 | 17.6% | 91.8% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 88 | Stalwart | 20.2 | 58.7% | 110.0% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **FIX** | NON_FINANCIAL | 87 | Fast Grower | 12.9 | 22.8% | 109.2% | **-33.1%** | +8.9% | +1.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **HST** | REIT | 87 | Stalwart | 25.0 | 6.4% | 134.6% | **-31.0%** | +50.8% | -15.4% | Entrou com alerta WARNING (DECELERATING_MOMENTUM) |

### 5.3 Auditoria Explícita de Viés de Sobrevivência (*Survivorship Bias*) e Lacunas de Dados

> **Transparência obrigatória:**
> 1. **B3 (CVM):** A ingestão usa `cad_cia_aberta.csv` + `fca_cia_aberta_2015..2025.zip` (incluindo empresas **canceladas/deslistadas**). A tabela abaixo contabiliza exatamente quantas empresas com balanços arquivados na CVM em cada ano ficaram **sem série de preço** no Yahoo Finance (ex.: deslistagens, OPAs, fusões, falências) ou desapareceram durante a janela de 12 meses.
> 2. **EUA (S&P 500 / SEC EDGAR):** O universo US parte de `app/src/main/assets/sp500_universe.json` (composição **atual** do S&P 500, deduplicada por CIK). **Isso introduz viés de sobrevivência estrutural nos retornos históricos do S&P 500** (empresas removidas do índice ou falidas entre 2016 e 2025, como SVB/SIVB, Signature Bank, First Republic, Bed Bath & Beyond, etc., não estão na lista de constituintes atuais). Portanto, retornos absolutos do universo US contra o `^GSPC` devem ser lidos com forte desconto; a comparação mais limpa contra o viés de sobrevivência no US é o **ranking relativo interno** (IC de Spearman, spread Q5−Q1 e diferença **Candidato v7 vs. Baseline v6** sobre exatamente o mesmo pool de ativos).
> 3. **Quarentena (`DataQualityGate`) e Lacuna `composicao_capital` pré-2020 na CVM:** Observações colocadas em quarentena (`QUARANTINED`) foram rigorosamente excluídas dos percentis e de todas as carteiras simuladas do Candidato v7 (B3: `2183`/`3833` obs; US: `378`/`4691` obs). Na B3, quando o CSV `composicao_capital` está ausente em ZIPs históricos da CVM anteriores a 2020, o parser recorre ao número de ações implícito da linha DRE `3.99` (Lucro por Ação); emissores sem ambos permanecem corretamente em quarentena `MISSING_SHARES_OR_MARKET_CAP` (`n = 100` obs auditáveis no Top 20 B3 Diagnóstico vs. `n = 99` no Holdout `2021–2025`).

| Mercado | Data Corte | Emissores c/ Balanço <= T | Com Preço em T | **Sem Preço em T (Viés)** | Com Retorno 12m | **Sumiram em T→T+12m** | Auditáveis via Balanço T+1 |
|---|---|---:|---:|---:|---:|---:|---:|
| BR | `2016-04-30` | 323 | 177 | **146** | 177 | **0** | 235 |
| BR | `2017-04-30` | 328 | 180 | **148** | 180 | **0** | 238 |
| BR | `2018-04-30` | 339 | 186 | **153** | 185 | **1** | 254 |
| BR | `2019-04-30` | 348 | 186 | **162** | 186 | **0** | 260 |
| BR | `2020-04-30` | 350 | 194 | **156** | 194 | **0** | 265 |
| BR | `2021-04-30` | 394 | 233 | **161** | 233 | **0** | 293 |
| BR | `2022-04-30` | 401 | 252 | **149** | 251 | **1** | 319 |
| BR | `2023-04-30` | 391 | 251 | **140** | 251 | **0** | 312 |
| BR | `2024-04-30` | 386 | 253 | **133** | 253 | **0** | 307 |
| BR | `2025-04-30` | 386 | 260 | **126** | 260 | **0** | 295 |
| US | `2016-04-30` | 440 | 438 | **2** | 438 | **0** | 411 |
| US | `2017-04-30` | 445 | 444 | **1** | 444 | **0** | 413 |
| US | `2018-04-30` | 454 | 453 | **1** | 453 | **0** | 429 |
| US | `2019-04-30` | 460 | 459 | **1** | 459 | **0** | 435 |
| US | `2020-04-30` | 468 | 467 | **1** | 467 | **0** | 445 |
| US | `2021-04-30` | 475 | 475 | **0** | 475 | **0** | 417 |
| US | `2022-04-30` | 481 | 481 | **0** | 481 | **0** | 450 |
| US | `2023-04-30` | 484 | 484 | **0** | 484 | **0** | 449 |
| US | `2024-04-30` | 488 | 488 | **0** | 488 | **0** | 464 |
| US | `2025-04-30` | 494 | 494 | **0** | 494 | **0** | 476 |
