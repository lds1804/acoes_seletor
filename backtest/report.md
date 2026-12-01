# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `60` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`20.15 s`** total (DuckDB load: `5.44 s` | JVM batch + JSON: `13.08 s` | Motor Kotlin puro somado em todas as 80 execuções: `2399.3 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.041 | **0.070** | 21.2% | **24.1%** | 17.9% | 15.3% | **19.0%** |
| **BR** | Holdout 21–25 | 0.130 | **0.175** | 11.2% | **8.6%** | 9.8% | 24.2% | **26.3%** |
| **BR** | Total 16–25 | 0.044 | **0.122** | 16.1% | **16.1%** | 13.8% | 19.8% | **22.6%** |
| **US** | Diagnóstico 16–20 | 0.038 | **0.020** | 23.3% | **22.2%** | 15.4% | 46.0% | **23.2%** |
| **US** | Holdout 21–25 | 0.053 | **0.037** | 24.1% | **20.2%** | 11.9% | 43.0% | **19.0%** |
| **US** | Total 16–25 | 0.045 | **0.029** | 23.7% | **21.2%** | 13.6% | 44.5% | **21.1%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 29.9% | 39.1% | 42.7% | 18.4% | 19.5% | -10.4% | NÃO (3/4 degraus +, spread -10.4%) | -0.041 | 60.0% | 0.611 |
| **Candidato v7 (12m)** | 19.0% | 34.8% | 44.7% | 23.0% | 26.1% | +7.1% | PARCIAL (3/4 degraus +, spread +7.1%) | 0.070 | 100.0% | 0.067 |
| Baseline v6 (24m) | 51.2% | 97.2% | 71.1% | 34.7% | 33.9% | -17.3% | NÃO (1/4 degraus +, spread -17.3%) | -0.047 | 40.0% | 0.642 |
| **Candidato v7 (24m)** | 33.8% | 40.6% | 100.5% | 42.2% | 48.0% | +14.3% | PARCIAL (3/4 degraus +, spread +14.3%) | 0.068 | 60.0% | 0.198 |

#### BR — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 0.7% | 4.1% | 4.8% | 9.6% | 11.8% | +11.1% | SIM (estrita) | 0.130 | 100.0% | 0.011 |
| **Candidato v7 (12m)** | -3.9% | 6.1% | 11.8% | 8.5% | 10.3% | +14.2% | PARCIAL (3/4 degraus +, spread +14.2%) | 0.175 | 80.0% | 0.035 |
| Baseline v6 (24m) | 12.0% | 17.8% | 7.3% | 17.7% | 20.9% | +8.9% | PARCIAL (3/4 degraus +, spread +8.9%) | 0.096 | 75.0% | 0.164 |
| **Candidato v7 (24m)** | 3.6% | 7.7% | 27.2% | 18.5% | 17.1% | +13.5% | NÃO (2/4 degraus +, spread +13.5%) | 0.149 | 100.0% | 0.071 |

#### BR — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 15.3% | 21.6% | 23.8% | 14.0% | 15.6% | +0.4% | PARCIAL (3/4 degraus +, spread +0.4%) | 0.044 | 80.0% | 0.373 |
| **Candidato v7 (12m)** | 7.5% | 20.5% | 28.2% | 15.8% | 18.2% | +10.7% | PARCIAL (3/4 degraus +, spread +10.7%) | 0.122 | 90.0% | 0.006 |
| Baseline v6 (24m) | 33.8% | 61.9% | 42.7% | 27.1% | 28.1% | -5.7% | NÃO (2/4 degraus +, spread -5.7%) | 0.017 | 55.6% | 0.785 |
| **Candidato v7 (24m)** | 20.4% | 26.0% | 67.9% | 31.7% | 34.3% | +13.9% | PARCIAL (3/4 degraus +, spread +13.9%) | 0.104 | 77.8% | 0.018 |

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 10.5% | 20.1% | 8.6% | 34.5% | 18.8% | 29.0% | 9.2% | 18.8% | 16.0% | 15.2% | +4.7% |
| **Candidato v7** | 4.9% | 9.7% | 18.7% | 22.8% | 27.6% | 29.4% | 16.8% | 14.2% | 23.3% | 13.1% | +8.2% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.7% | 23.1% | 22.6% | 20.4% | 25.5% | +5.8% | NÃO (2/4 degraus +, spread +5.8%) | 0.038 | 40.0% | 0.458 |
| **Candidato v7 (12m)** | 25.2% | 23.0% | 22.5% | 23.8% | 24.1% | -1.2% | NÃO (2/4 degraus +, spread -1.2%) | 0.020 | 40.0% | 0.499 |
| Baseline v6 (24m) | 39.0% | 40.6% | 43.2% | 39.7% | 42.5% | +3.6% | PARCIAL (3/4 degraus +, spread +3.6%) | 0.043 | 60.0% | 0.278 |
| **Candidato v7 (24m)** | 44.0% | 44.7% | 43.3% | 42.7% | 44.6% | +0.6% | NÃO (2/4 degraus +, spread +0.6%) | 0.046 | 60.0% | 0.306 |

#### US — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 14.6% | 12.7% | 10.1% | 12.1% | 18.1% | +3.5% | NÃO (2/4 degraus +, spread +3.5%) | 0.053 | 80.0% | 0.257 |
| **Candidato v7 (12m)** | 29.4% | 10.8% | 13.8% | 13.4% | 15.2% | -14.2% | NÃO (2/4 degraus +, spread -14.2%) | 0.037 | 60.0% | 0.333 |
| Baseline v6 (24m) | 29.2% | 21.4% | 27.3% | 27.7% | 30.1% | +0.9% | PARCIAL (3/4 degraus +, spread +0.9%) | 0.075 | 50.0% | 0.313 |
| **Candidato v7 (24m)** | 42.6% | 41.8% | 26.6% | 23.9% | 29.1% | -13.5% | NÃO (1/4 degraus +, spread -13.5%) | 0.028 | 50.0% | 0.458 |

#### US — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 17.1% | 17.9% | 16.3% | 16.3% | 21.8% | +4.7% | NÃO (2/4 degraus +, spread +4.7%) | 0.045 | 60.0% | 0.150 |
| **Candidato v7 (12m)** | 27.3% | 16.9% | 18.1% | 18.6% | 19.6% | -7.7% | NÃO (3/4 degraus +, spread -7.7%) | 0.029 | 50.0% | 0.198 |
| Baseline v6 (24m) | 34.6% | 32.1% | 36.1% | 34.4% | 37.0% | +2.4% | NÃO (2/4 degraus +, spread +2.4%) | 0.057 | 55.6% | 0.108 |
| **Candidato v7 (24m)** | 43.4% | 43.4% | 35.9% | 34.3% | 37.7% | -5.7% | NÃO (2/4 degraus +, spread -5.7%) | 0.038 | 55.6% | 0.165 |

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 19.1% | 15.2% | 17.2% | 18.6% | 14.8% | 17.9% | 15.0% | 17.5% | 19.2% | 24.4% | +5.3% |
| **Candidato v7** | 23.7% | 30.9% | 17.6% | 16.2% | 19.0% | 17.3% | 18.0% | 19.1% | 18.9% | 20.4% | -3.4% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 16.1% | 344.8% | 16.8% | -4.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 15.5% | 323.9% | 16.2% | -4.9% |
| **Candidato v7 Top 20 (completo)** | 16.1% | 344.3% | 16.7% | -2.4% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 16.1% | 344.3% | 16.7% | -2.4% |
| Universo Equal-Weight (elegíveis) | 16.3% | 351.8% | 18.1% | n/d |
| Benchmark (`^BVSP`) | 13.8% | 263.0% | 15.4% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 23.7% | 739.0% | 26.5% | -0.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 22.0% | 633.4% | 24.7% | -3.2% |
| **Candidato v7 Top 20 (completo)** | 21.2% | 582.4% | 23.2% | -3.3% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 19.1% | 472.1% | 20.6% | -3.3% |
| Universo Equal-Weight (elegíveis) | 18.9% | 463.1% | 20.1% | n/d |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 11.9% | 13.3% | 6.2% | 0.098 | 28.0% |
| 4 anos | Top 20 | 16.3% | 17.1% | 9.8% | 0.098 | 25.0% |
| 4 anos | Top 30 | 16.8% | 17.7% | 11.1% | 0.098 | 23.7% |
| 5 anos | Top 10 | 11.1% | 12.1% | 4.6% | 0.098 | 26.0% |
| 5 anos | Top 20 | 14.2% | 14.8% | 6.4% | 0.098 | 23.6% |
| 5 anos | Top 30 | 16.5% | 17.3% | 9.1% | 0.098 | 23.2% |
| 6 anos | Top 10 | 12.2% | 13.2% | 5.1% | 0.106 | 26.0% |
| 6 anos | Top 20 | 14.7% | 15.4% | 5.6% | 0.106 | 23.6% |
| 6 anos | Top 30 | 15.3% | 15.9% | 10.1% | 0.106 | 23.7% |
| 7 anos | Top 10 | 12.1% | 13.2% | 5.4% | 0.122 | 24.0% |
| 7 anos | Top 20 | 16.1% | 16.7% | 8.6% | 0.122 | 22.6% |
| 7 anos | Top 30 | 16.3% | 17.1% | 10.9% | 0.122 | 22.4% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 20.6% | 22.7% | 21.1% | 0.030 | 24.0% |
| 4 anos | Top 20 | 22.2% | 23.9% | 20.2% | 0.030 | 22.6% |
| 4 anos | Top 30 | 20.8% | 22.1% | 18.8% | 0.030 | 19.1% |
| 5 anos | Top 10 | 20.5% | 23.3% | 25.2% | 0.036 | 22.0% |
| 5 anos | Top 20 | 21.9% | 24.0% | 22.8% | 0.036 | 20.1% |
| 5 anos | Top 30 | 21.5% | 23.4% | 20.7% | 0.036 | 18.7% |
| 6 anos | Top 10 | 19.5% | 23.1% | 23.0% | 0.030 | 22.0% |
| 6 anos | Top 20 | 20.4% | 22.6% | 20.6% | 0.030 | 20.1% |
| 6 anos | Top 30 | 20.6% | 22.4% | 19.6% | 0.030 | 19.1% |
| 7 anos | Top 10 | 17.9% | 21.3% | 21.6% | 0.029 | 22.0% |
| 7 anos | Top 20 | 21.2% | 23.2% | 20.2% | 0.029 | 21.1% |
| 7 anos | Top 30 | 20.0% | 21.7% | 18.7% | 0.029 | 18.1% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 34.3% (n=1252) | 15.3% (n=98) | **19.0%** (n=100) | +3.7% | 4.0% | **3.0%** |
| **BR** | Holdout 21–25 | 31.8% (n=1526) | 24.2% (n=99) | **26.3%** (n=99) | +2.0% | 12.0% | **10.0%** |
| **BR** | Total 16–25 | 32.9% (n=2778) | 19.8% (n=197) | **22.6%** (n=199) | +2.8% | 8.0% | **6.5%** |
| **US** | Diagnóstico 16–20 | 21.6% (n=2125) | 46.0% (n=100) | **23.2%** (n=99) | -22.8% | 3.0% | **3.0%** |
| **US** | Holdout 21–25 | 17.8% (n=2252) | 43.0% (n=100) | **19.0%** (n=100) | -24.0% | 6.0% | **4.0%** |
| **US** | Total 16–25 | 19.6% (n=4377) | 44.5% (n=200) | **21.1%** (n=199) | -23.4% | 4.5% | **3.5%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 34.2% | 35.8% | -1.6% | 21.3% |
| `2018-04-30` | DIAGNOSTIC_2016_2020 | 13.5% | 15.4% | -1.8% | 11.9% |
| `2021-04-30` | HOLDOUT_2021_2025 | -2.4% | -1.4% | -1.0% | -9.3% |
| `2023-04-30` | HOLDOUT_2021_2025 | 16.6% | 31.6% | -15.0% | 21.9% |
| `2025-04-30` | HOLDOUT_2021_2025 | 15.4% | 20.8% | -5.4% | 38.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2021-04-30` | **TEND3** | NON_FINANCIAL | 85 | Fast Grower | 8.9 | 17.4% | 19.6% | **-77.4%** | -134.2% | -195.6% | Colapso operacional em T+1 (EBIT -134%, LL -196%); Conversão FCF/Lucro moderada/baixa (20%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,DECELERATING_MOMENTUM) |
| `2019-04-30` | **IRBR3** | FINANCIAL | 73 | Stalwart | n/d | n/d | n/d | **-67.1%** | n/d | -0.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |
| `2022-04-30` | **ALLD3** | NON_FINANCIAL | 79 | Fast Grower | 2.4 | 29.3% | 29.7% | **-63.3%** | -49.1% | -73.6% | Colapso operacional em T+1 (EBIT -49%, LL -74%); Conversão FCF/Lucro moderada/baixa (30%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION) |
| `2021-04-30` | **USIM3** | CYCLICAL | 79 | Cyclical | 6.8 | 17.2% | 274.1% | **-48.8%** | +292.4% | +1248.2% | Ativo cíclico possivelmente pontuado próximo ao topo de ciclo/margem; Entrou com alerta WARNING (LOSS_IN_SERIES) |
| `2021-04-30` | **QUAL3** | FINANCIAL | 71 | Stalwart | n/d | n/d | n/d | **-47.1%** | n/d | -6.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 13.6% | 27.8% | -14.2% | 15.4% |
| `2018-04-30` | DIAGNOSTIC_2016_2020 | 10.7% | 13.2% | -2.4% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 71.4% | 77.9% | -6.5% | 43.6% |
| `2021-04-30` | HOLDOUT_2021_2025 | -3.3% | -0.5% | -2.8% | -1.2% |
| `2022-04-30` | HOLDOUT_2021_2025 | 3.6% | 8.9% | -5.2% | 0.9% |
| `2023-04-30` | HOLDOUT_2021_2025 | 31.8% | 64.3% | -32.5% | 22.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2025-04-30` | **IT** | NON_FINANCIAL | 83 | Fast Grower | 28.4 | 53.0% | n/d | **-64.7%** | -11.3% | -41.8% | Colapso operacional em T+1 (EBIT -11%, LL -42%); DFC/CapEx ausente (sem filtro efetivo de conversão de caixa); Entrou com alerta WARNING (MISSING_CASHFLOW_DATA,DECELERATING_MOMENTUM) |
| `2019-04-30` | **BA** | NON_FINANCIAL | 85 | Fast Grower | 19.2 | 154.0% | 134.8% | **-62.3%** | -116.5% | -106.1% | Colapso operacional em T+1 (EBIT -116%, LL -106%); Entrou com alerta WARNING (NEGATIVE_OR_TINY_EQUITY) |
| `2023-04-30` | **HUM** | NON_FINANCIAL | 85 | Fast Grower | 15.2 | 17.6% | 93.5% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 87 | Stalwart | 20.2 | 58.7% | 108.6% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **FIX** | NON_FINANCIAL | 87 | Fast Grower | 12.9 | 22.8% | 99.9% | **-33.1%** | +8.9% | +1.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |

### 5.3 Auditoria Explícita de Viés de Sobrevivência (*Survivorship Bias*) e Lacunas de Dados

> **Transparência obrigatória:**
> 1. **B3 (CVM):** A ingestão usa `cad_cia_aberta.csv` + `fca_cia_aberta_2015..2025.zip` (incluindo empresas **canceladas/deslistadas**). A tabela abaixo contabiliza exatamente quantas empresas com balanços arquivados na CVM em cada ano ficaram **sem série de preço** no Yahoo Finance (ex.: deslistagens, OPAs, fusões, falências) ou desapareceram durante a janela de 12 meses.
> 2. **EUA (S&P 500 / SEC EDGAR):** O universo US parte de `app/src/main/assets/sp500_universe.json` (composição **atual** do S&P 500, deduplicada por CIK). **Isso introduz viés de sobrevivência estrutural nos retornos históricos do S&P 500** (empresas removidas do índice ou falidas entre 2016 e 2025, como SVB/SIVB, Signature Bank, First Republic, Bed Bath & Beyond, etc., não estão na lista de constituintes atuais). Portanto, retornos absolutos do universo US contra o `^GSPC` devem ser lidos com forte desconto; a comparação mais limpa contra o viés de sobrevivência no US é o **ranking relativo interno** (IC de Spearman, spread Q5−Q1 e diferença **Candidato v7 vs. Baseline v6** sobre exatamente o mesmo pool de ativos).
> 3. **Quarentena (`DataQualityGate`) e Lacuna `composicao_capital` pré-2020 na CVM:** Observações colocadas em quarentena (`QUARANTINED`) foram rigorosamente excluídas dos percentis e de todas as carteiras simuladas do Candidato v7 (B3: `2183`/`3833` obs; US: `432`/`4687` obs). Na B3, quando o CSV `composicao_capital` está ausente em ZIPs históricos da CVM anteriores a 2020, o parser recorre ao número de ações implícito da linha DRE `3.99` (Lucro por Ação); emissores sem ambos permanecem corretamente em quarentena `MISSING_SHARES_OR_MARKET_CAP` (`n = 100` obs auditáveis no Top 20 B3 Diagnóstico vs. `n = 99` no Holdout `2021–2025`).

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
| US | `2016-04-30` | 438 | 436 | **2** | 436 | **0** | 408 |
| US | `2017-04-30` | 444 | 443 | **1** | 443 | **0** | 413 |
| US | `2018-04-30` | 453 | 452 | **1** | 452 | **0** | 427 |
| US | `2019-04-30` | 458 | 457 | **1** | 457 | **0** | 433 |
| US | `2020-04-30` | 468 | 467 | **1** | 467 | **0** | 444 |
| US | `2021-04-30` | 474 | 474 | **0** | 474 | **0** | 416 |
| US | `2022-04-30` | 480 | 480 | **0** | 480 | **0** | 449 |
| US | `2023-04-30` | 483 | 483 | **0** | 483 | **0** | 448 |
| US | `2024-04-30` | 488 | 488 | **0** | 488 | **0** | 463 |
| US | `2025-04-30` | 494 | 494 | **0** | 494 | **0** | 476 |
