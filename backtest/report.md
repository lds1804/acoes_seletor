# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)

## 0. Protocolo Experimental e Tempo de Execução

- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.
- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).
- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `60` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).
- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** **`20.00 s`** total (DuckDB load: `5.42 s` | JVM batch + JSON: `13.18 s` | Motor Kotlin puro somado em todas as 80 execuções: `2932.1 ms`).

## Resumo Executivo de Falsificação (Sem Otimismo Artificial)

| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | -0.022 | **0.019** | 21.2% | **22.3%** | 17.9% | 15.3% | **16.0%** |
| **BR** | Holdout 21–25 | 0.125 | **0.067** | 11.2% | **9.6%** | 9.8% | 24.2% | **25.3%** |
| **BR** | Total 16–25 | 0.051 | **0.043** | 16.1% | **15.8%** | 13.8% | 19.8% | **20.6%** |
| **US** | Diagnóstico 16–20 | 0.037 | **0.045** | 23.3% | **22.5%** | 15.4% | 46.0% | **19.2%** |
| **US** | Holdout 21–25 | 0.047 | **0.025** | 24.1% | **20.8%** | 11.9% | 43.0% | **13.0%** |
| **US** | Total 16–25 | 0.042 | **0.035** | 23.7% | **21.6%** | 13.6% | 44.5% | **16.1%** |

---
## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)

> **Simetria de pool (`v7 ∩ v6`):** Quintis, decis e Spearman IC comparativos avaliam **Baseline v6** e **Candidato v7** sobre exatamente o **mesmo pool simétrico** (ativos não-quarentenados, investíveis `>= 1M/dia` e com `score_v6 > 0`), eliminando a distorção em que empresas deficitárias (`score_v6 == 0`) eram excluídas do v6 mas concentradas no Q1 do v7 (`LOSS_CAP <= 35`). A coorte deficitária/excluída do v6 é auditada separadamente abaixo, e a seleção real do Top 20 v7 continua rodando sobre o pool elegível completo.

### Mercado: BR (Benchmark: `^BVSP`)

#### BR — Diagnóstico (2016–2020) (pool simétrico `n=263` | pool elegível completo `n=365`)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m, simétrico) | 23.2% | 38.7% | 37.0% | 20.8% | 16.8% | -6.4% | NÃO (1/4 degraus +, spread -6.4%) | -0.022 | 40.0% | 0.824 |
| **Candidato v7 (12m, simétrico)** | 19.1% | 47.9% | 24.2% | 22.7% | 22.0% | +2.9% | NÃO (1/4 degraus +, spread +2.9%) | 0.019 | 60.0% | 0.836 |
| Candidato v7 (12m, pool completo c/ deficitárias) | 38.1% | 21.5% | 37.0% | 26.5% | 24.7% | -13.4% | NÃO (1/4 degraus +, spread -13.4%) | 0.048 | 80.0% | 0.432 |
| Baseline v6 (24m, simétrico) | 41.9% | 92.1% | 68.3% | 37.1% | 37.7% | -4.2% | NÃO (2/4 degraus +, spread -4.2%) | 0.023 | 60.0% | 0.832 |
| **Candidato v7 (24m, simétrico)** | 36.7% | 106.5% | 37.3% | 55.9% | 38.7% | +1.9% | NÃO (2/4 degraus +, spread +1.9%) | 0.034 | 60.0% | 0.701 |
- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = 102` obs (média 12m: `40.1%`, Blowup T+1: `33.9%` em `n=62`).

#### BR — Holdout Travado (2021–2025) (pool simétrico `n=467` | pool elegível completo `n=599`)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m, simétrico) | 1.5% | 5.5% | 6.8% | 9.7% | 13.4% | +11.9% | SIM (estrita) | 0.125 | 100.0% | 0.047 |
| **Candidato v7 (12m, simétrico)** | 0.9% | 10.7% | 8.1% | 5.7% | 11.1% | +10.2% | NÃO (2/4 degraus +, spread +10.2%) | 0.067 | 80.0% | 0.391 |
| Candidato v7 (12m, pool completo c/ deficitárias) | -8.3% | 14.9% | 11.0% | 5.6% | 9.4% | +17.7% | NÃO (2/4 degraus +, spread +17.7%) | 0.167 | 80.0% | 0.068 |
| Baseline v6 (24m, simétrico) | 16.4% | 26.0% | 5.0% | 19.6% | 26.3% | +9.8% | PARCIAL (3/4 degraus +, spread +9.8%) | 0.102 | 75.0% | 0.219 |
| **Candidato v7 (24m, simétrico)** | 10.1% | 42.3% | 16.7% | 5.9% | 18.3% | +8.2% | NÃO (2/4 degraus +, spread +8.2%) | 0.029 | 50.0% | 0.747 |
- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = 132` obs (média 12m: `4.5%`, Blowup T+1: `35.2%` em `n=88`).

#### BR — Consolidado (2016–2025) (pool simétrico `n=730` | pool elegível completo `n=964`)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m, simétrico) | 12.4% | 22.1% | 21.9% | 15.3% | 15.1% | +2.8% | NÃO (1/4 degraus +, spread +2.8%) | 0.051 | 70.0% | 0.369 |
| **Candidato v7 (12m, simétrico)** | 10.0% | 29.3% | 16.1% | 14.2% | 16.6% | +6.5% | NÃO (2/4 degraus +, spread +6.5%) | 0.043 | 70.0% | 0.439 |
| Candidato v7 (12m, pool completo c/ deficitárias) | 14.9% | 18.2% | 24.0% | 16.1% | 17.0% | +2.2% | PARCIAL (3/4 degraus +, spread +2.2%) | 0.107 | 80.0% | 0.043 |
| Baseline v6 (24m, simétrico) | 30.6% | 62.8% | 40.1% | 29.3% | 32.6% | +2.0% | NÃO (2/4 degraus +, spread +2.0%) | 0.058 | 66.7% | 0.377 |
| **Candidato v7 (24m, simétrico)** | 24.9% | 78.0% | 28.1% | 33.7% | 29.6% | +4.7% | NÃO (2/4 degraus +, spread +4.7%) | 0.032 | 55.6% | 0.579 |
- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = 234` obs (média 12m: `20.0%`, Blowup T+1: `34.7%` em `n=150`).

**Decis 12m (BR, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 8.3% | 16.3% | 12.2% | 31.5% | 23.5% | 20.7% | 11.6% | 18.8% | 16.1% | 14.6% | +6.3% |
| **Candidato v7** | 13.9% | 6.3% | 20.0% | 36.2% | 12.6% | 19.7% | 10.9% | 16.9% | 20.2% | 13.2% | -0.7% |

### Mercado: US (Benchmark: `^GSPC`)

#### US — Diagnóstico (2016–2020) (pool simétrico `n=1661` | pool elegível completo `n=1989`)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m, simétrico) | 19.7% | 23.9% | 22.3% | 22.1% | 25.4% | +5.6% | NÃO (2/4 degraus +, spread +5.6%) | 0.037 | 40.0% | 0.473 |
| **Candidato v7 (12m, simétrico)** | 20.4% | 21.9% | 22.4% | 24.0% | 24.6% | +4.2% | SIM (estrita) | 0.045 | 60.0% | 0.355 |
| Candidato v7 (12m, pool completo c/ deficitárias) | 27.1% | 20.4% | 23.0% | 23.6% | 24.5% | -2.6% | NÃO (3/4 degraus +, spread -2.6%) | 0.023 | 60.0% | 0.438 |
| Baseline v6 (24m, simétrico) | 38.9% | 42.0% | 42.5% | 42.3% | 42.7% | +3.8% | PARCIAL (3/4 degraus +, spread +3.8%) | 0.050 | 60.0% | 0.274 |
| **Candidato v7 (24m, simétrico)** | 37.1% | 41.5% | 42.4% | 43.7% | 43.6% | +6.5% | PARCIAL (3/4 degraus +, spread +6.5%) | 0.061 | 80.0% | 0.173 |
- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = 328` obs (média 12m: `29.6%`, Blowup T+1: `25.2%` em `n=242`).

#### US — Holdout Travado (2021–2025) (pool simétrico `n=1849` | pool elegível completo `n=2265`)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m, simétrico) | 14.0% | 12.3% | 9.2% | 11.6% | 18.1% | +4.1% | NÃO (2/4 degraus +, spread +4.1%) | 0.047 | 80.0% | 0.361 |
| **Candidato v7 (12m, simétrico)** | 14.5% | 10.7% | 13.9% | 13.5% | 12.7% | -1.8% | NÃO (1/4 degraus +, spread -1.8%) | 0.025 | 40.0% | 0.539 |
| Candidato v7 (12m, pool completo c/ deficitárias) | 30.2% | 12.0% | 12.9% | 12.6% | 14.9% | -15.3% | NÃO (2/4 degraus +, spread -15.3%) | 0.021 | 60.0% | 0.638 |
| Baseline v6 (24m, simétrico) | 29.2% | 19.6% | 26.1% | 26.5% | 30.2% | +0.9% | PARCIAL (3/4 degraus +, spread +0.9%) | 0.074 | 50.0% | 0.353 |
| **Candidato v7 (24m, simétrico)** | 25.4% | 24.3% | 27.6% | 24.6% | 29.6% | +4.3% | NÃO (2/4 degraus +, spread +4.3%) | 0.055 | 75.0% | 0.185 |
- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = 416` obs (média 12m: `32.1%`, Blowup T+1: `14.7%` em `n=299`).

#### US — Consolidado (2016–2025) (pool simétrico `n=3510` | pool elegível completo `n=4254`)

| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |
|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|
| Baseline v6 (12m, simétrico) | 16.9% | 18.1% | 15.7% | 16.9% | 21.7% | +4.8% | PARCIAL (3/4 degraus +, spread +4.8%) | 0.042 | 60.0% | 0.206 |
| **Candidato v7 (12m, simétrico)** | 17.4% | 16.3% | 18.2% | 18.8% | 18.6% | +1.2% | NÃO (2/4 degraus +, spread +1.2%) | 0.035 | 50.0% | 0.228 |
| Candidato v7 (12m, pool completo c/ deficitárias) | 28.7% | 16.2% | 17.9% | 18.1% | 19.7% | -9.0% | NÃO (3/4 degraus +, spread -9.0%) | 0.022 | 60.0% | 0.364 |
| Baseline v6 (24m, simétrico) | 34.6% | 32.1% | 35.2% | 35.3% | 37.1% | +2.5% | PARCIAL (3/4 degraus +, spread +2.5%) | 0.060 | 55.6% | 0.119 |
| **Candidato v7 (24m, simétrico)** | 31.9% | 33.9% | 35.8% | 35.2% | 37.4% | +5.5% | PARCIAL (3/4 degraus +, spread +5.5%) | 0.059 | 77.8% | 0.037 |
- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = 744` obs (média 12m: `31.0%`, Blowup T+1: `19.4%` em `n=541`).

**Decis 12m (US, 2016–2025):**

| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Baseline v6 | 17.4% | 16.3% | 17.4% | 18.8% | 13.9% | 17.6% | 15.8% | 17.9% | 18.7% | 24.7% | +7.2% |
| **Candidato v7** | 19.2% | 15.7% | 16.8% | 15.8% | 17.8% | 18.5% | 17.4% | 20.1% | 17.0% | 20.3% | +1.1% |

---
## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)

### BR — Top 3 vencedores removidos: `PRIO3` (+18910.1% em 10a), `BPAR3` (+10668.4% em 10a), `BMEB4` (+5270.6% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 16.1% | 344.8% | 16.8% | -4.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 15.5% | 323.9% | 16.2% | -4.9% |
| **Candidato v7 Top 20 (completo)** | 15.8% | 333.1% | 16.6% | -7.2% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 15.8% | 333.1% | 16.6% | -7.2% |
| Universo Equal-Weight (pool simétrico v6∩v7) | 15.9% | 338.8% | 17.4% | -10.7% |
| Universo Equal-Weight (todos elegíveis v7) | 16.3% | 351.8% | 18.1% | -11.9% |
| Benchmark (`^BVSP`) | 13.8% | 263.0% | 15.4% | n/d |

### US — Top 3 vencedores removidos: `NVDA` (+23697.5% em 10a), `AMD` (+10245.2% em 10a), `FIX` (+7093.3% em 10a)

| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |
|---|---:|---:|---:|---:|
| Baseline v6 Top 20 (completo) | 23.7% | 739.0% | 26.5% | -0.9% |
| Baseline v6 Top 20 (sem Top 3 outliers) | 22.0% | 633.4% | 24.7% | -3.2% |
| **Candidato v7 Top 20 (completo)** | 21.6% | 609.4% | 23.8% | -3.3% |
| **Candidato v7 Top 20 (sem Top 3 outliers)** | 19.0% | 468.0% | 20.5% | -3.3% |
| Universo Equal-Weight (pool simétrico v6∩v7) | 16.8% | 372.5% | 17.9% | -1.4% |
| Universo Equal-Weight (todos elegíveis v7) | 18.9% | 463.1% | 20.1% | -1.0% |
| Benchmark (`^GSPC`) | 13.6% | 257.9% | 14.4% | n/d |

---
## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)

> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.

### BR — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 12.8% | 14.1% | 7.8% | 0.096 | 25.0% |
| 4 anos | Top 20 | 17.0% | 17.7% | 11.3% | 0.096 | 22.5% |
| 4 anos | Top 30 | 15.9% | 16.6% | 9.4% | 0.096 | 22.8% |
| 5 anos | Top 10 | 12.2% | 13.4% | 5.9% | 0.092 | 26.0% |
| 5 anos | Top 20 | 13.9% | 14.5% | 9.2% | 0.092 | 22.6% |
| 5 anos | Top 30 | 15.0% | 15.7% | 8.0% | 0.092 | 22.8% |
| 6 anos | Top 10 | 13.9% | 15.0% | 7.4% | 0.096 | 19.2% |
| 6 anos | Top 20 | 15.2% | 15.9% | 9.8% | 0.096 | 21.1% |
| 6 anos | Top 30 | 15.2% | 16.0% | 7.7% | 0.096 | 22.1% |
| 7 anos | Top 10 | 14.1% | 15.1% | 6.7% | 0.107 | 20.0% |
| 7 anos | Top 20 | 15.8% | 16.6% | 9.6% | 0.107 | 20.6% |
| 7 anos | Top 30 | 15.4% | 16.2% | 7.7% | 0.107 | 22.1% |

### US — Matriz de Sensibilidade (Candidato v7)

| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |
|---:|---:|---:|---:|---:|---:|---:|
| 4 anos | Top 10 | 23.4% | 25.7% | 25.7% | 0.024 | 16.0% |
| 4 anos | Top 20 | 21.8% | 23.7% | 18.9% | 0.024 | 16.6% |
| 4 anos | Top 30 | 21.3% | 22.8% | 19.1% | 0.024 | 15.4% |
| 5 anos | Top 10 | 22.1% | 25.2% | 27.9% | 0.027 | 18.0% |
| 5 anos | Top 20 | 21.6% | 23.7% | 21.1% | 0.027 | 16.1% |
| 5 anos | Top 30 | 22.0% | 23.9% | 20.5% | 0.027 | 14.7% |
| 6 anos | Top 10 | 19.9% | 23.9% | 22.8% | 0.022 | 18.0% |
| 6 anos | Top 20 | 20.7% | 23.0% | 20.3% | 0.022 | 17.1% |
| 6 anos | Top 30 | 21.1% | 22.9% | 19.3% | 0.022 | 16.1% |
| 7 anos | Top 10 | 19.5% | 23.1% | 24.0% | 0.022 | 15.0% |
| 7 anos | Top 20 | 21.6% | 23.8% | 20.8% | 0.022 | 16.1% |
| 7 anos | Top 30 | 20.1% | 21.7% | 18.8% | 0.022 | 15.4% |

---
## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)

> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.

| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |
|---|---|---:|---:|---:|---:|---:|---:|
| **BR** | Diagnóstico 16–20 | 34.3% (n=1252) | 15.3% (n=98) | **16.0%** (n=100) | +0.7% | 4.0% | **3.0%** |
| **BR** | Holdout 21–25 | 31.8% (n=1526) | 24.2% (n=99) | **25.3%** (n=99) | +1.0% | 12.0% | **12.0%** |
| **BR** | Total 16–25 | 32.9% (n=2778) | 19.8% (n=197) | **20.6%** (n=199) | +0.8% | 8.0% | **7.5%** |
| **US** | Diagnóstico 16–20 | 21.6% (n=2125) | 46.0% (n=100) | **19.2%** (n=99) | -26.8% | 3.0% | **3.0%** |
| **US** | Holdout 21–25 | 17.8% (n=2252) | 43.0% (n=100) | **13.0%** (n=100) | -30.0% | 6.0% | **5.0%** |
| **US** | Total 16–25 | 19.6% (n=4377) | 44.5% (n=200) | **16.1%** (n=199) | -28.4% | 4.5% | **4.0%** |

---
## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (BR)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 34.1% | 35.8% | -1.8% | 21.3% |
| `2017-04-30` | DIAGNOSTIC_2016_2020 | 14.9% | 20.5% | -5.6% | 31.7% |
| `2021-04-30` | HOLDOUT_2021_2025 | -2.1% | -1.4% | -0.7% | -9.3% |
| `2022-04-30` | HOLDOUT_2021_2025 | -7.2% | -4.9% | -2.4% | -3.2% |
| `2023-04-30` | HOLDOUT_2021_2025 | 11.1% | 31.6% | -20.5% | 21.9% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (BR)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2021-04-30` | **TEND3** | NON_FINANCIAL | 85 | Fast Grower | 8.9 | 17.4% | 19.6% | **-77.4%** | -134.2% | -195.6% | Colapso operacional em T+1 (EBIT -134%, LL -196%); Conversão FCF/Lucro moderada/baixa (20%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION,DECELERATING_MOMENTUM) |
| `2019-04-30` | **IRBR3** | FINANCIAL | 73 | Stalwart | n/d | n/d | n/d | **-67.1%** | n/d | -0.7% | DFC/CapEx ausente (sem filtro efetivo de conversão de caixa) |
| `2023-04-30` | **VVEO3** | NON_FINANCIAL | 64 | Fast Grower | 11.3 | 15.4% | 63.6% | **-66.5%** | +24.0% | +38.6% | Conversão FCF/Lucro moderada/baixa (64%) compensada por outros pilares; Alavancagem elevada (Dív.Líq/EBIT 2.6x) amplificou queda; Entrou com alerta WARNING (DECELERATING_MOMENTUM) |
| `2022-04-30` | **ALLD3** | NON_FINANCIAL | 79 | Fast Grower | 2.4 | 29.3% | 29.7% | **-63.3%** | -49.1% | -73.6% | Colapso operacional em T+1 (EBIT -49%, LL -74%); Conversão FCF/Lucro moderada/baixa (30%) compensada por outros pilares; Entrou com alerta WARNING (LOW_CASH_CONVERSION) |
| `2022-04-30` | **LJQQ3** | NON_FINANCIAL | 69 | Fast Grower | 9.2 | 29.7% | 74.5% | **-52.2%** | -46.6% | -127.4% | Colapso operacional em T+1 (EBIT -47%, LL -127%) |

### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 (US)

| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |
|---|---|---:|---:|---:|---:|
| `2016-04-30` | DIAGNOSTIC_2016_2020 | 12.7% | 27.8% | -15.2% | 15.4% |
| `2018-04-30` | DIAGNOSTIC_2016_2020 | 10.7% | 13.2% | -2.4% | 11.2% |
| `2020-04-30` | DIAGNOSTIC_2016_2020 | 71.4% | 77.9% | -6.5% | 43.6% |
| `2021-04-30` | HOLDOUT_2021_2025 | -3.3% | -0.5% | -2.8% | -1.2% |
| `2022-04-30` | HOLDOUT_2021_2025 | 0.2% | 8.9% | -8.6% | 0.9% |
| `2023-04-30` | HOLDOUT_2021_2025 | 38.8% | 64.3% | -25.5% | 22.7% |

### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 (US)

| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|
| `2025-04-30` | **IT** | NON_FINANCIAL | 83 | Fast Grower | 28.4 | 53.0% | n/d | **-64.7%** | -11.3% | -41.8% | Colapso operacional em T+1 (EBIT -11%, LL -42%); DFC/CapEx ausente (sem filtro efetivo de conversão de caixa); Entrou com alerta WARNING (MISSING_CASHFLOW_DATA,DECELERATING_MOMENTUM) |
| `2019-04-30` | **BA** | NON_FINANCIAL | 85 | Fast Grower | 19.2 | 154.0% | 134.8% | **-62.3%** | -116.5% | -106.1% | Colapso operacional em T+1 (EBIT -116%, LL -106%); Entrou com alerta WARNING (NEGATIVE_OR_TINY_EQUITY) |
| `2023-04-30` | **HUM** | NON_FINANCIAL | 85 | Fast Grower | 15.2 | 17.6% | 93.5% | **-42.4%** | +5.6% | -11.3% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2022-04-30` | **KEY** | FINANCIAL | 83 | Stalwart | n/d | n/d | 91.8% | **-39.2%** | -9.4% | -27.0% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |
| `2025-04-30` | **ADBE** | NON_FINANCIAL | 87 | Stalwart | 20.2 | 58.7% | 108.6% | **-34.4%** | +29.1% | +28.2% | De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T |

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
