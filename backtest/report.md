# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `68` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`20.96 s`** total (DuckDB load: `5.78 s` | JVM batch + JSON: `13.39 s` | Motor Kotlin puro somado em todas as 80 execuções: `2650.0 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.036 | **0.012** | 20.9% | **30.4%** | 17.9% | 18.4% | **20.2%** |
| **BR** | Holdout 21–25 | 0.156 | **0.133** | 12.2% | **9.1%** | 9.8% | 29.3% | **26.0%** |
| **BR** | Total 16–25 | 0.060 | **0.072** | 16.5% | **19.2%** | 13.8% | 23.9% | **23.1%** |
| **US** | Diagnóstico 16–20 | 0.024 | **-0.013** | 21.7% | **17.5%** | 15.4% | 39.0% | **18.2%** |
| **US** | Holdout 21–25 | 0.037 | **0.060** | 22.8% | **19.6%** | 11.9% | 42.0% | **19.2%** |
| **US** | Total 16–25 | 0.031 | **0.023** | 22.3% | **18.6%** | 13.6% | 40.5% | **18.7%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 29.7% | 38.0% | 41.8% | 19.3% | 19.7% | -10.0% | NÃO (3/4 degraus +, spread -10.0%) | -0.036 | 60.0% | 0.651 |
| **Candidato v7 (12m)** | 54.7% | 22.3% | 25.9% | 25.3% | 39.2% | -15.5% | NÃO (2/4 degraus +, spread -15.5%) | 0.012 | 40.0% | 0.876 |
| Baseline v6 (24m) | 51.0% | 97.2% | 72.1% | 35.2% | 33.4% | -17.6% | NÃO (1/4 degraus +, spread -17.6%) | -0.040 | 40.0% | 0.687 |
| **Candidato v7 (24m)** | 59.7% | 35.6% | 51.5% | 41.2% | 99.8% | +40.1% | NÃO (2/4 degraus +, spread +40.1%) | -0.001 | 40.0% | 0.979 |

#### BR — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | -0.2% | 5.5% | 3.0% | 12.5% | 13.7% | +13.8% | PARCIAL (3/4 degraus +, spread +13.8%) | 0.156 | 100.0% | 0.004 |
| **Candidato v7 (12m)** | -8.4% | 5.2% | 8.4% | 11.6% | 5.0% | +13.4% | PARCIAL (3/4 degraus +, spread +13.4%) | 0.133 | 100.0% | 0.029 |
| Baseline v6 (24m) | 13.5% | 18.0% | 5.5% | 22.5% | 22.3% | +8.8% | NÃO (2/4 degraus +, spread +8.8%) | 0.118 | 75.0% | 0.111 |
| **Candidato v7 (24m)** | -0.9% | 7.1% | 16.1% | 25.9% | 13.1% | +14.0% | PARCIAL (3/4 degraus +, spread +14.0%) | 0.134 | 100.0% | 0.029 |

#### BR — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 14.8% | 21.7% | 22.4% | 15.9% | 16.7% | +1.9% | PARCIAL (3/4 degraus +, spread +1.9%) | 0.060 | 80.0% | 0.245 |
| **Candidato v7 (12m)** | 23.2% | 13.7% | 17.2% | 18.5% | 22.1% | -1.1% | NÃO (3/4 degraus +, spread -1.1%) | 0.072 | 70.0% | 0.127 |
| Baseline v6 (24m) | 34.4% | 62.0% | 42.5% | 29.6% | 28.5% | -5.9% | NÃO (1/4 degraus +, spread -5.9%) | 0.030 | 55.6% | 0.630 |
| **Candidato v7 (24m)** | 32.8% | 23.0% | 35.8% | 34.4% | 61.3% | +28.5% | NÃO (2/4 degraus +, spread +28.5%) | 0.059 | 66.7% | 0.139 |

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 10.6% | 18.6% | 9.2% | 34.4% | 17.9% | 27.1% | 12.7% | 19.0% | 16.2% | 17.1% | +6.5% |
| **Candidato v7** | 20.0% | 25.7% | 12.6% | 14.7% | 14.6% | 19.9% | 18.9% | 17.9% | 19.3% | 24.5% | +4.5% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.6% | 24.6% | 21.6% | 20.3% | 25.4% | +5.8% | NÃO (2/4 degraus +, spread +5.8%) | 0.024 | 40.0% | 0.645 |
| **Candidato v7 (12m)** | 26.8% | 22.7% | 22.2% | 25.4% | 21.3% | -5.5% | NÃO (1/4 degraus +, spread -5.5%) | -0.013 | 60.0% | 0.720 |
| Baseline v6 (24m) | 38.3% | 43.1% | 41.7% | 39.9% | 42.5% | +4.2% | NÃO (2/4 degraus +, spread +4.2%) | 0.031 | 40.0% | 0.491 |
| **Candidato v7 (24m)** | 49.5% | 40.2% | 40.8% | 44.9% | 41.8% | -7.7% | NÃO (2/4 degraus +, spread -7.7%) | 0.015 | 60.0% | 0.679 |

#### US — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 16.4% | 15.7% | 10.5% | 11.7% | 17.4% | +1.1% | NÃO (2/4 degraus +, spread +1.1%) | 0.037 | 60.0% | 0.404 |
| **Candidato v7 (12m)** | 18.5% | 17.6% | 12.5% | 13.8% | 18.1% | -0.4% | NÃO (2/4 degraus +, spread -0.4%) | 0.060 | 80.0% | 0.118 |
| Baseline v6 (24m) | 29.4% | 21.4% | 27.2% | 26.8% | 30.6% | +1.2% | NÃO (2/4 degraus +, spread +1.2%) | 0.068 | 50.0% | 0.355 |
| **Candidato v7 (24m)** | 50.2% | 31.2% | 20.2% | 24.3% | 36.4% | -13.8% | NÃO (2/4 degraus +, spread -13.8%) | 0.067 | 100.0% | 0.076 |

#### US — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 18.0% | 20.2% | 16.0% | 16.0% | 21.4% | +3.4% | NÃO (2/4 degraus +, spread +3.4%) | 0.031 | 50.0% | 0.326 |
| **Candidato v7 (12m)** | 22.7% | 20.1% | 17.4% | 19.6% | 19.7% | -2.9% | NÃO (2/4 degraus +, spread -2.9%) | 0.023 | 70.0% | 0.376 |
| Baseline v6 (24m) | 34.4% | 33.5% | 35.2% | 34.1% | 37.2% | +2.9% | NÃO (2/4 degraus +, spread +2.9%) | 0.047 | 44.4% | 0.200 |
| **Candidato v7 (24m)** | 49.8% | 36.2% | 31.6% | 35.8% | 39.4% | -10.4% | NÃO (2/4 degraus +, spread -10.4%) | 0.038 | 77.8% | 0.130 |

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 20.0% | 15.9% | 20.3% | 20.0% | 14.5% | 17.6% | 14.4% | 17.6% | 19.9% | 22.9% | +2.9% |
| **Candidato v7** | 24.8% | 20.6% | 21.1% | 19.2% | 18.7% | 16.1% | 19.5% | 19.7% | 21.3% | 18.2% | -6.6% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 16.5% | 359.4% | 17.0% | -1.6% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 16.9% | 376.8% | 17.5% | -1.6% |
| **Candidato v7 Top 20 (completo)** | 19.2% | 480.6% | 21.2% | -6.0% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 19.2% | 480.6% | 21.2% | -6.0% |
| Universo Equal-Weight (elegíveis) | 16.8% | 373.1% | 18.9% | n/d |
| Benchmark (`^BVSP`) | 13.8% | 263.0% | 15.4% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 22.3% | 646.6% | 25.2% | -3.7% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 20.3% | 534.6% | 22.9% | -3.7% |
| **Candidato v7 Top 20 (completo)** | 18.6% | 448.7% | 20.3% | -0.7% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 16.7% | 370.0% | 18.1% | -0.7% |
| Universo Equal-Weight (elegíveis) | 18.6% | 452.6% | 19.9% | n/d |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 16.8% | 19.8% | 3.0% | 0.059 | 27.0% |
| 4 anos | Top 20 | 19.0% | 21.0% | 8.3% | 0.059 | 23.1% |
| 4 anos | Top 30 | 17.8% | 19.1% | 7.5% | 0.059 | 24.1% |
| 5 anos | Top 10 | 16.0% | 20.0% | 0.4% | 0.063 | 25.0% |
| 5 anos | Top 20 | 18.8% | 20.7% | 8.4% | 0.063 | 23.1% |
| 5 anos | Top 30 | 16.9% | 18.2% | 6.6% | 0.063 | 23.7% |
| 6 anos | Top 10 | 15.9% | 20.1% | 0.1% | 0.069 | 23.0% |
| 6 anos | Top 20 | 18.5% | 20.5% | 7.1% | 0.069 | 23.1% |
| 6 anos | Top 30 | 17.0% | 18.3% | 6.2% | 0.069 | 24.1% |
| 7 anos | Top 10 | 14.2% | 18.4% | -0.5% | 0.072 | 26.0% |
| 7 anos | Top 20 | 19.2% | 21.2% | 9.1% | 0.072 | 23.1% |
| 7 anos | Top 30 | 18.3% | 19.6% | 7.5% | 0.072 | 23.1% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 16.3% | 18.7% | 16.6% | 0.023 | 21.4% |
| 4 anos | Top 20 | 18.6% | 20.0% | 19.0% | 0.023 | 16.7% |
| 4 anos | Top 30 | 18.4% | 19.8% | 18.9% | 0.023 | 14.5% |
| 5 anos | Top 10 | 20.4% | 23.1% | 23.7% | 0.029 | 23.5% |
| 5 anos | Top 20 | 17.7% | 19.6% | 20.5% | 0.029 | 17.7% |
| 5 anos | Top 30 | 18.1% | 19.7% | 18.7% | 0.029 | 15.1% |
| 6 anos | Top 10 | 20.3% | 23.2% | 23.5% | 0.027 | 22.2% |
| 6 anos | Top 20 | 17.4% | 19.1% | 19.3% | 0.027 | 18.2% |
| 6 anos | Top 30 | 17.6% | 18.9% | 18.3% | 0.027 | 14.1% |
| 7 anos | Top 10 | 18.3% | 20.8% | 19.3% | 0.023 | 19.0% |
| 7 anos | Top 20 | 18.6% | 20.3% | 19.6% | 0.023 | 18.7% |
| 7 anos | Top 30 | 17.3% | 18.7% | 18.5% | 0.023 | 14.4% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 34.4% (n=1252) | 18.4% (n=98) | **20.2%** (n=99) | +1.8% | 4.0% | **3.0%** |
| **BR** | Holdout 21–25 | 32.8% (n=1516) | 29.3% (n=99) | **26.0%** (n=100) | -3.3% | 12.0% | **10.0%** |
| **BR** | Total 16–25 | 33.5% (n=2768) | 23.9% (n=197) | **23.1%** (n=199) | -0.7% | 8.0% | **6.5%** |
| **US** | Diagnóstico 16–20 | 20.7% (n=2087) | 39.0% (n=100) | **18.2%** (n=99) | -20.8% | 4.0% | **2.0%** |
| **US** | Holdout 21–25 | 17.4% (n=2215) | 42.0% (n=100) | **19.2%** (n=99) | -22.8% | 6.0% | **4.0%** |
| **US** | Total 16–25 | 19.0% (n=4302) | 40.5% (n=200) | **18.7%** (n=198) | -21.8% | 5.0% | **3.0%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2019-04-30` | DIAGNOSTIC_2016_2020 | 3.4% | 7.5% | -4.1% | -13.7% |
| `2021-04-30` | HOLDOUT_2021_2025 | -6.0% | -1.6% | -4.3% | -9.3% |
| `2022-04-30` | HOLDOUT_2021_2025 | -0.2% | 1.2% | -1.4% | -3.2% |
| `2024-04-30` | HOLDOUT_2021_2025 | 7.0% | 13.8% | -6.8% | 7.3% |
| `2025-04-30` | HOLDOUT_2021_2025 | 19.2% | 24.0% | -4.8% | 38.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2019-04-30` | **IRBR3** | FINANCIAL | 66 | Stalwart | n/d | n/d | n/d | **-67.1%** | n/d | -0.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |
| `2022-04-30` | **LJQQ3** | NON_FINANCIAL | 64 | Fast Grower | 9.2 | 29.7% | 108.5% | **-52.2%** | -46.6% | -127.4% | Colapso operacional em T+1 (EBIT -47%, LL -127%) |
| `2021-04-30` | **USIM3** | CYCLICAL | 56 | Cyclical | 6.8 | 17.2% | 360.2% | **-48.8%** | +292.4% | +1248.2% | Ativo cíclico possivelmente pontuado próximo ao topo de ciclo/margem; Entrou com alerta WARNING (LOSS_IN_SERIES) |
| `2021-04-30` | **QUAL3** | FINANCIAL | 65 | Stalwart | n/d | n/d | n/d | **-47.1%** | n/d | -6.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |
| `2019-04-30` | **PTBL3** | NON_FINANCIAL | 76 | Stalwart | 5.2 | 21.2% | 1810.0% | **-42.0%** | -69.3% | -90.2% | Colapso operacional em T+1 (EBIT -69%, LL -90%); Alavancagem elevada (Dív.Líq/EBIT 2.1x) amplificou queda |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 17.9% | 23.4% | -5.4% | 15.4% |
| `2018-04-30` | DIAGNOSTIC_2016_2020 | -0.7% | 13.4% | -14.0% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 65.0% | 80.9% | -15.9% | 43.6% |
| `2022-04-30` | HOLDOUT_2021_2025 | 4.0% | 6.1% | -2.1% | 0.9% |
| `2023-04-30` | HOLDOUT_2021_2025 | 25.9% | 61.7% | -35.8% | 22.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2023-04-30` | **HUM** | NON_FINANCIAL | 86 | Fast Grower | 15.2 | 17.6% | 91.8% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **LUV** | NON_FINANCIAL | 77 | Fast Grower | 12.8 | 22.9% | 90.4% | **-42.1%** | -7.8% | -6.7% | Entrou com alerta WARNING (DECELERATING_MOMENTUM) |
| `2022-04-30` | **KEY** | FINANCIAL | 76 | Stalwart | n/d | n/d | 102.8% | **-39.2%** | n/d | -27.0% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2021-04-30` | **LII** | NON_FINANCIAL | 78 | Fast Grower | 24.8 | 55.2% | 104.4% | **-35.7%** | +23.4% | +30.2% | Entrou com alerta WARNING (NEGATIVE_OR_TINY_EQUITY) |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 87 | Stalwart | 20.2 | 58.7% | 110.0% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |

### 5.3 Auditoria Explícita de Viés de Sobrevivência (*Survivorship Bias*) e Lacunas de Dados

> **Transparência obrigatória:**
> 1. **B3 (CVM):** A ingestão usa `cad_cia_aberta.csv` + `fca_cia_aberta_2015..2025.zip` (incluindo empresas **canceladas/deslistadas**). A tabela abaixo contabiliza exatamente quantas empresas com balanços arquivados na CVM em cada ano ficaram **sem série de preço** no Yahoo Finance (ex.: deslistagens, OPAs, fusões, falências) ou desapareceram durante a janela de 12 meses.
> 2. **EUA (S&P 500 / SEC EDGAR):** O universo US parte de `app/src/main/assets/sp500_universe.json` (composição **atual** do S&P 500, deduplicada por CIK). **Isso introduz viés de sobrevivência estrutural nos retornos históricos do S&P 500** (empresas removidas do índice ou falidas entre 2016 e 2025, como SVB/SIVB, Signature Bank, First Republic, Bed Bath & Beyond, etc., não estão na lista de constituintes atuais). Portanto, retornos absolutos do universo US contra o `^GSPC` devem ser lidos com forte desconto; a comparação mais limpa contra o viés de sobrevivência no US é o **ranking relativo interno** (IC de Spearman, spread Q5−Q1 e diferença **Candidato v7 vs. Baseline v6** sobre exatamente o mesmo pool de ativos).
> 3. **Quarentena (`DataQualityGate`) e Lacuna `composicao_capital` pré-2020 na CVM:** Observações colocadas em quarentena (`QUARANTINED`) foram rigorosamente excluídas dos percentis e de todas as carteiras simuladas do Candidato v7 (B3: `2657`/`3833` obs; US: `1341`/`4687` obs). Na B3, os ZIPs históricos da CVM anteriores a 2020 frequentemente não traziam o CSV `composicao_capital`, deixando `period_end_shares = null` e acionando corretamente a quarentena `MISSING_SHARES_OR_MARKET_CAP` em `2016–2019` (`n = 17` observações elegíveis no Top 20 B3 Diagnóstico vs. `n = 100` no Holdout `2021–2025`).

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
