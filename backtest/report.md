# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; **zero ajuste de pesos ou limiares após ver os resultados**.
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`19.04 s`** total (DuckDB load: `4.19 s` | JVM batch + JSON: `13.44 s` | Motor Kotlin puro somado em todas as 80 execuções: `2388.5 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.024 | **-0.152** | 34.5% | **61.4%** | 47.7% | 25.5% | **17.6%** |
| **BR** | Holdout 21–25 | 0.155 | **0.251** | 17.8% | **7.1%** | 9.8% | 27.3% | **33.0%** |
| **BR** | Total 16–25 | 0.066 | **0.184** | 25.8% | **14.7%** | 15.3% | 26.4% | **30.8%** |
| **US** | Diagnóstico 16–20 | 0.023 | **-0.015** | 21.1% | **18.9%** | 15.4% | 39.0% | **18.4%** |
| **US** | Holdout 21–25 | 0.038 | **0.059** | 22.8% | **22.5%** | 11.9% | 42.0% | **18.2%** |
| **US** | Total 16–25 | 0.030 | **0.022** | 22.0% | **20.7%** | 13.6% | 40.5% | **18.3%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 37.9% | 43.4% | 27.4% | 42.8% | 33.8% | -4.1% | NÃO (2/4 degraus +, spread -4.1%) | -0.024 | 60.0% | 0.683 |
| **Candidato v7 (12m)** | 84.6% | 33.4% | 105.9% | 52.8% | 27.0% | -57.7% | NÃO (1/4 degraus +, spread -57.7%) | -0.152 | 0.0% | n/d |
| Baseline v6 (24m) | 94.0% | 68.6% | 55.4% | 71.8% | 100.1% | +6.2% | NÃO (2/4 degraus +, spread +6.2%) | -0.036 | 40.0% | 0.423 |
| **Candidato v7 (24m)** | 60.0% | 36.3% | 59.2% | 39.6% | 31.9% | -28.1% | NÃO (1/4 degraus +, spread -28.1%) | -0.017 | 0.0% | n/d |

#### BR — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 17.6% | 4.1% | 7.3% | 11.9% | 17.5% | -0.2% | NÃO (3/4 degraus +, spread -0.2%) | 0.155 | 100.0% | 0.005 |
| **Candidato v7 (12m)** | 4.9% | 3.4% | 6.4% | 25.0% | 12.0% | +7.1% | NÃO (2/4 degraus +, spread +7.1%) | 0.251 | 100.0% | 0.002 |
| Baseline v6 (24m) | 45.4% | 14.8% | 12.0% | 21.0% | 141.3% | +95.9% | NÃO (2/4 degraus +, spread +95.9%) | 0.138 | 100.0% | 0.054 |
| **Candidato v7 (24m)** | -2.9% | 21.5% | 15.2% | 52.5% | 113.5% | +116.5% | PARCIAL (3/4 degraus +, spread +116.5%) | 0.246 | 100.0% | 0.002 |

#### BR — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 27.8% | 23.8% | 17.4% | 27.3% | 25.6% | -2.1% | NÃO (1/4 degraus +, spread -2.1%) | 0.066 | 80.0% | 0.146 |
| **Candidato v7 (12m)** | 18.2% | 8.4% | 23.0% | 29.7% | 14.5% | -3.7% | NÃO (2/4 degraus +, spread -3.7%) | 0.184 | 83.3% | 0.052 |
| Baseline v6 (24m) | 72.4% | 44.7% | 36.1% | 49.2% | 118.4% | +46.1% | NÃO (2/4 degraus +, spread +46.1%) | 0.041 | 66.7% | 0.347 |
| **Candidato v7 (24m)** | 9.7% | 24.5% | 24.0% | 49.9% | 97.2% | +87.6% | PARCIAL (3/4 degraus +, spread +87.6%) | 0.193 | 80.0% | 0.026 |

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 20.5% | 34.6% | 22.1% | 25.5% | 15.0% | 19.7% | 25.2% | 29.4% | 18.1% | 32.6% | +12.1% |
| **Candidato v7** | -6.3% | 15.5% | 0.3% | 6.5% | 5.6% | 7.3% | 10.7% | 38.9% | 15.7% | 8.2% | +14.5% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 19.6% | 24.4% | 22.0% | 20.3% | 25.2% | +5.6% | NÃO (2/4 degraus +, spread +5.6%) | 0.023 | 40.0% | 0.656 |
| **Candidato v7 (12m)** | 25.9% | 22.0% | 24.4% | 23.2% | 21.4% | -4.5% | NÃO (1/4 degraus +, spread -4.5%) | -0.015 | 40.0% | 0.664 |
| Baseline v6 (24m) | 38.5% | 43.1% | 41.9% | 40.1% | 42.2% | +3.7% | NÃO (2/4 degraus +, spread +3.7%) | 0.028 | 40.0% | 0.537 |
| **Candidato v7 (24m)** | 50.2% | 37.0% | 44.2% | 40.7% | 41.7% | -8.6% | NÃO (2/4 degraus +, spread -8.6%) | 0.002 | 40.0% | 0.943 |

#### US — Holdout Travado (2021–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 16.3% | 14.7% | 10.5% | 11.8% | 17.4% | +1.2% | NÃO (2/4 degraus +, spread +1.2%) | 0.038 | 60.0% | 0.396 |
| **Candidato v7 (12m)** | 23.2% | 13.4% | 12.7% | 13.5% | 19.0% | -4.3% | NÃO (2/4 degraus +, spread -4.3%) | 0.059 | 80.0% | 0.123 |
| Baseline v6 (24m) | 29.3% | 21.4% | 27.1% | 27.4% | 30.4% | +1.1% | PARCIAL (3/4 degraus +, spread +1.1%) | 0.069 | 50.0% | 0.353 |
| **Candidato v7 (24m)** | 55.4% | 23.8% | 21.4% | 29.2% | 35.5% | -19.9% | NÃO (2/4 degraus +, spread -19.9%) | 0.071 | 100.0% | 0.080 |

#### US — Consolidado (2016–2025)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m) | 17.9% | 19.6% | 16.3% | 16.1% | 21.3% | +3.4% | NÃO (2/4 degraus +, spread +3.4%) | 0.030 | 50.0% | 0.327 |
| **Candidato v7 (12m)** | 24.6% | 17.7% | 18.5% | 18.3% | 20.2% | -4.4% | NÃO (2/4 degraus +, spread -4.4%) | 0.022 | 60.0% | 0.382 |
| Baseline v6 (24m) | 34.4% | 33.5% | 35.3% | 34.4% | 36.9% | +2.5% | NÃO (2/4 degraus +, spread +2.5%) | 0.046 | 44.4% | 0.217 |
| **Candidato v7 (24m)** | 52.5% | 31.1% | 34.1% | 35.6% | 38.9% | -13.6% | NÃO (3/4 degraus +, spread -13.6%) | 0.033 | 66.7% | 0.196 |

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 19.9% | 16.0% | 19.6% | 19.5% | 14.6% | 17.9% | 14.5% | 17.6% | 19.7% | 22.9% | +3.1% |
| **Candidato v7** | 27.3% | 21.8% | 18.6% | 16.8% | 19.7% | 17.4% | 18.9% | 17.7% | 18.7% | 21.7% | -5.7% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 25.8% | 896.0% | 27.2% | -1.3% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 18.3% | 437.7% | 19.0% | -3.5% |
| **Candidato v7 Top 20 (completo)** | 14.7% | 127.3% | 16.8% | -6.5% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 14.4% | 124.6% | 16.5% | -6.5% |
| Universo Equal-Weight (elegíveis) | 16.2% | 146.7% | 18.9% | n/d |
| Benchmark (`^BVSP`) | 15.3% | 135.3% | 17.2% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 22.0% | 629.7% | 24.9% | -3.7% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 20.0% | 520.2% | 22.7% | -3.7% |
| **Candidato v7 Top 20 (completo)** | 20.7% | 555.6% | 22.9% | -1.0% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 19.0% | 471.6% | 20.7% | -0.3% |
| Universo Equal-Weight (elegíveis) | 18.6% | 450.4% | 19.9% | n/d |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 19.4% | 21.9% | 11.7% | 0.165 | 33.3% |
| 4 anos | Top 20 | 15.7% | 17.8% | 8.2% | 0.165 | 31.6% |
| 4 anos | Top 30 | 19.2% | 21.1% | 12.2% | 0.165 | 31.1% |
| 5 anos | Top 10 | 17.5% | 20.2% | 9.6% | 0.164 | 33.3% |
| 5 anos | Top 20 | 15.7% | 17.8% | 8.3% | 0.164 | 29.9% |
| 5 anos | Top 30 | 19.7% | 21.6% | 12.7% | 0.164 | 29.9% |
| 6 anos | Top 10 | 16.1% | 18.9% | 8.0% | 0.171 | 35.0% |
| 6 anos | Top 20 | 14.7% | 16.8% | 7.1% | 0.171 | 32.5% |
| 6 anos | Top 30 | 18.6% | 20.7% | 11.5% | 0.171 | 31.7% |
| 7 anos | Top 10 | 14.3% | 17.3% | 6.0% | 0.184 | 35.0% |
| 7 anos | Top 20 | 14.9% | 17.0% | 7.3% | 0.184 | 30.8% |
| 7 anos | Top 30 | 17.5% | 19.5% | 10.2% | 0.184 | 32.9% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 17.3% | 19.2% | 19.9% | 0.021 | 23.2% |
| 4 anos | Top 20 | 21.8% | 23.4% | 23.0% | 0.021 | 20.3% |
| 4 anos | Top 30 | 20.2% | 21.7% | 20.2% | 0.021 | 17.8% |
| 5 anos | Top 10 | 20.6% | 23.4% | 26.6% | 0.029 | 24.2% |
| 5 anos | Top 20 | 21.5% | 23.5% | 25.1% | 0.029 | 18.4% |
| 5 anos | Top 30 | 20.0% | 22.0% | 22.3% | 0.029 | 17.6% |
| 6 anos | Top 10 | 22.2% | 25.1% | 26.1% | 0.026 | 24.2% |
| 6 anos | Top 20 | 21.3% | 23.2% | 23.1% | 0.026 | 18.9% |
| 6 anos | Top 30 | 19.6% | 21.5% | 20.5% | 0.026 | 15.9% |
| 7 anos | Top 10 | 19.2% | 22.1% | 23.5% | 0.022 | 23.0% |
| 7 anos | Top 20 | 20.7% | 22.9% | 22.5% | 0.022 | 18.3% |
| 7 anos | Top 30 | 19.5% | 21.5% | 20.4% | 0.022 | 16.8% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 34.4% (n=1252) | 25.5% (n=98) | **17.6%** (n=17) | -7.9% | 3.0% | **0.0%** |
| **BR** | Holdout 21–25 | 32.8% (n=1516) | 27.3% (n=99) | **33.0%** (n=100) | +5.7% | 8.1% | **12.1%** |
| **BR** | Total 16–25 | 33.5% (n=2768) | 26.4% (n=197) | **30.8%** (n=117) | +4.4% | 5.5% | **10.3%** |
| **US** | Diagnóstico 16–20 | 20.0% (n=2087) | 39.0% (n=100) | **18.4%** (n=98) | -20.6% | 4.0% | **3.0%** |
| **US** | Holdout 21–25 | 17.4% (n=2215) | 42.0% (n=100) | **18.2%** (n=99) | -23.8% | 6.0% | **2.0%** |
| **US** | Total 16–25 | 18.7% (n=4302) | 40.5% (n=200) | **18.3%** (n=197) | -22.2% | 5.0% | **2.5%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2021-04-30` | HOLDOUT_2021_2025 | -6.5% | -1.3% | -5.1% | -9.3% |
| `2022-04-30` | HOLDOUT_2021_2025 | -5.3% | 9.2% | -14.5% | -3.2% |
| `2023-04-30` | HOLDOUT_2021_2025 | 28.7% | 38.1% | -9.4% | 21.9% |
| `2024-04-30` | HOLDOUT_2021_2025 | 8.5% | 19.1% | -10.6% | 7.3% |
| `2025-04-30` | HOLDOUT_2021_2025 | 13.8% | 27.8% | -14.0% | 38.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2021-04-30` | **TEND3** | NON_FINANCIAL | 78 | Fast Grower | n/d | 17.4% | 52.4% | **-77.4%** | -134.2% | -195.6% | Colapso operacional em T+1 (EBIT -134%, LL -196%); Conversão FCF/Lucro moderada/baixa (52%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,DECELERATING_MOMENTUM); Cobertura parcial de métricas (73%) — percentis de poucos indicadores |
| `2025-04-30` | **CEGR3** | NON_FINANCIAL | 73 | Stalwart | 0.9 | 28.0% | n/d | **-65.6%** | +15.9% | +16.8% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa); Entrou com alerta WARNING (MISSING_CASHFLOW_DATA,DECELERATING_MOMENTUM); Cobertura parcial de métricas (73%) — percentis de poucos indicadores |
| `2021-04-30` | **GPAR3** | NON_FINANCIAL | 73 | Asset Play | n/d | 11.8% | n/d | **-55.8%** | -7.6% | +2.0% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa); Entrou com alerta WARNING (MISSING_CASHFLOW_DATA); Cobertura parcial de métricas (64%) — percentis de poucos indicadores |
| `2025-04-30` | **AHEB3** | NON_FINANCIAL | 89 | Asset Play | n/d | 134.6% | n/d | **-46.7%** | -78.6% | -73.9% | Colapso operacional em T+1 (EBIT -79%, LL -74%); DFC/CapEx ausente (sem filtro efetivo de conversão de caixa); Entrou com alerta WARNING (MISSING_CASHFLOW_DATA,LOSS_IN_SERIES); Cobertura parcial de métricas (73%) — percentis de poucos indicadores |
| `2021-04-30` | **BOBR4** | NON_FINANCIAL | 79 | Stalwart | 1.9 | 1039.8% | 169.9% | **-42.9%** | +2.8% | +67.4% | Entrou com alerta WARNING (NEGATIVE_OR_TINY_EQUITY,LOSS_IN_SERIES) |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2018-04-30` | DIAGNOSTIC_2016_2020 | -0.3% | 13.4% | -13.6% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 70.9% | 80.9% | -10.0% | 43.6% |
| `2023-04-30` | HOLDOUT_2021_2025 | 39.8% | 61.7% | -22.0% | 22.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2023-04-30` | **HUM** | NON_FINANCIAL | 78 | Fast Grower | 15.2 | 17.6% | 91.8% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **LUV** | NON_FINANCIAL | 72 | Fast Grower | 12.8 | 22.9% | 89.5% | **-42.1%** | -7.8% | -6.7% | Entrou com alerta WARNING (DECELERATING_MOMENTUM) |
| `2019-04-30` | **NTAP** | NON_FINANCIAL | 71 | Stalwart | 13.8 | n/d | 635.0% | **-36.1%** | +8.5% | +1438.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 75 | Stalwart | 20.2 | 58.7% | 110.0% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2019-04-30` | **FIX** | NON_FINANCIAL | 77 | Fast Grower | 12.9 | 22.8% | 109.2% | **-33.1%** | +8.9% | +1.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |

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
