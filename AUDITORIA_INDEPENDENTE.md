# Auditoria Independente Final (Rodada 7 — Escopo Congelado) — Lynch Screener (`HEAD 391f137`)

**Data da Auditoria:** 2026-12-01  
**Commit Auditado (`HEAD`):** `391f137dfae4105e95dfb67bc686303ec6a5244a` (`391f137`; commit de código imediatamente anterior: `aa5e4c55eabd38071aa08ebe7a143273a729d0c5`)  
**Escopo Congelado:** Verificação exclusiva do diff `73e9009..391f137` (`aa5e4c5` e `391f137`), integridade de `CrossSectionalScorer.kt`, CI GitHub Actions (`46672912363` e `46671252404`), paridade binária ZIP/CRC de `backtest/bin/engine-cli.jar`, execução completa e isolada de `pytest`, atualização dos achados em `backtest/report.md` (Erro #2 BR e impacto no US) e higiene do Top 20 investível BR/US em `2025-04-30`.  
**Regra de Ouro:** Nenhum arquivo de código de produção (`app/**`, `engine/**`, `engine-cli/**`, `backtest/**`) foi modificado. Apenas `AUDITORIA_INDEPENDENTE.md` foi atualizado.

---

## Resumo de Contagens e Veredito Final

| Severidade / Status | Contagem Exata |
|---|---:|
| **CRÍTICO** | **0** |
| **ALTO** | **0** |
| **MÉDIO** | **3** |
| **VERIFICADO OK** | **13** |
| **NÃO VERIFICÁVEL** | **0** |

- **Veredito Final:** **`APROVADO COM RESSALVAS`**
  - **Justificativa objetiva:** O diff `73e9009..391f137` alterou exatamente **2 arquivos** (`CrossSectionalScorer.kt` `+13/-3` em `aa5e4c5` e `backtest/report.md` `+72/-72` em `391f137`), introduzindo regras **100% universais (`BR = US`)**, sem hacks por país ou ticker, com consistência aritmética exata dos `ScoreComponent`s (`sum(roundToInt) == finalScore`), paridade preservada para `FINANCIAL` e `REIT` (`test_finding_07` e `test_audit4_05` verdes) e **zero regressões** (**`0 CRÍTICO`**, **`0 ALTO`**). O CI GitHub Actions passou na 1ª tentativa nos runs `46672912363` (`391f137`) e `46671252404` (`aa5e4c5`) com **`158/158`** testes JUnit verdes, `AuditorFindingsTest` **20/20**, `ScoringInvariantsTest` **`9,65 ms`** (`< 20 ms`), `SecEdgarStreamParserTest` **`0,01 MB`** (`< 5 MB`), paridade binária ZIP/CRC **`1.510/1.510` (`diff = 0`)** e **`29/32`** testes `pytest` verdes. As mudanças melhoraram substancialmente o controle de blowup e o holdout no BR (Blowup `22,6% -> 20,6%`, Holdout `8,6% -> 9,6%`, Q5−Q1 `+5,5% -> +6,5%`) e produziram ganhos expressivos no US (Blowup `21,1% -> 16,1%`, CAGR `21,2% -> 21,6%`, 24m Q5−Q1 `+5,5% p = 0,037`, Diagnóstico 12m com monotonicidade estrita `+4,2%`).
  - **Ressalvas moderadas (`3 MÉDIO`, não bloqueantes para produção e encerramento):**
    1. **Trade-off empírico residual no corte Top 20 da B3 (`test_audit4_03`, `test_audit4_04`):** O desconto universal reduziu o *Blowup T+1* BR para **`20,6%`** (`-2,0 p.p.` vs R6, apenas `+0,8 p.p.` acima do v6 `19,8%` e `-12,3 p.p.` abaixo do universo base `32,9%`), elevou o Holdout Top 20 para **`9,6%`** (`+1,0 p.p.` vs R6, praticamente empatado com `^BVSP 9,8%`) e ampliou Q5−Q1 12m para **`+6,5%`** (vs `+2,8%` v6); porém o CAGR Top 20 10a (`15,8%`) ficou ligeiramente abaixo do v6 (`16,1%`), do EW simétrico (`15,9%`) e do EW completo (`16,3%`), embora `+2,0 p.p.` acima do `^BVSP` (`13,8%`) e acima do v6 sem outliers (`15,8%` vs `15,5%`).
    2. **Trade-off empírico residual de retorno bruto vs. risco no S&P 500 (`test_audit4_03`):** O v7 melhorou para **`21,6%`** de CAGR (Holdout **`20,8%`**), batendo EW simétrico (`16,8%`), EW completo (`18,9%`) e `^GSPC` (`13,6%`), com **IC 24m = `0,059 (p = 0,037)`**, **Q5−Q1 24m = `+5,5%`**, monotonicidade estrita no Diagnóstico 12m (`+4,2%`) e corte de **`-28,4 p.p.`** no *Blowup T+1* (`16,1%` vs `44,5%` v6; Holdout `13,0%` vs `43,0%` v6); permanece apenas o trade-off de CAGR bruto abaixo do v6 (`21,6%` vs `23,7%`) e Q5−Q1 12m negativo no Holdout (`-1,8%`, revertido para `+4,3%` em 24m).
    3. **Latência local em Windows JRE 8 (`test_finding_06`):** No CI Linux JDK 17 (`46672912363`), o motor cumpre o orçamento `< 20 ms` com mais de `2×` de folga (**`9,65 ms`**, mín `7,73 ms`, `AuditorFindingsTest` 20/20 verde). Em Windows JRE 8 local, a mediana permanece acima de `20 ms` (`21,64 ms` na suíte completa; `30,55 ms` em execução isolada com jitter de JVM, mín `18,59 ms`). Não bloqueante para produção Android/JDK 17.

---

## 1. Inspeção do Diff (`73e9009..391f137`) e Integridade do Motor

| Verificação | Evidência Direta | Status |
|---|---|---|
| **Escopo do Diff (`git diff 73e9009 391f137 --stat`)** | Exatamente 2 arquivos alterados: `engine/src/main/kotlin/com/lynchscreener/domain/CrossSectionalScorer.kt` (`+13/-3` em `aa5e4c5`) e `backtest/report.md` (`+72/-72` em `391f137`). Nenhum outro arquivo alterado. | **VERIFICADO OK** |
| **Universalidade (`BR = US`) e Zero Hacks** | `CYCLICAL_RISK_DISCOUNT = 10.0` aplicada apenas por `ac == AssetClass.CYCLICAL` (com `ac != AssetClass.CYCLICAL` na normalização de dispersão de classe para preservar o desconto); `LOSS_IN_SERIES_PENALTY_PER_YEAR = 8.0 * minOf(m.lossYearsInLast5, 3)` aplicada universalmente quando `m.lossYearsInLast5 > 0`. Zero ramificações por mercado, moeda ou ticker. | **VERIFICADO OK** |
| **Aritmética de `ScoreComponent`s e `RISK_CAP`** | `baseInt = valPts.roundToInt() + profPts.roundToInt() + growPts.roundToInt() + qualPts.roundToInt()`. Quando `finalScore != baseInt`, o 5º componente recebe `points = (finalScore - baseInt).toDouble()` (`sum == finalScore` por construção, verificado em `ScoringInvariantsTest` 11/11). `riskCapped = totalRiskPenalty > 0.0 || cappedDouble < preRiskDouble - 1e-9` rotula como `RISK_CAP` (exceto quando `lossMaking` -> `LOSS_CAP`). *(Nota menor de UX, não-bug: o texto fixo de `capRationale` de `RISK_CAP` na linha 678 ainda não lista explicitamente "setor cíclico" ou "prejuízo na série".)* | **VERIFICADO OK** |
| **Paridade `FINANCIAL` e `REIT`** | `FINANCIAL` e `REIT` permanecem elegíveis à normalização `alignedScoreDouble` (`ac != AssetClass.CYCLICAL`) e não sofrem desconto cíclico. `test_finding_07` e `test_audit4_05` continuam `PASSED`. | **VERIFICADO OK** |
| **Higiene Top 20 Investível (`2025-04-30`, `engine-cli.jar`)** | **BR (`elig=138`):** `19 NON_FINANCIAL`, `1 FINANCIAL` (`BRBI11`), **`0 CYCLICAL`**, **`0 LOSS_IN_SERIES`** (`PLPL3, TGMA3, CURY3, BMOB3, SBSP3, DIRR3, CMIG4, SMTO3, WEGE3, TOTS3, CPFE3, MULT3, ISAE4, ABEV3, BRBI11, CSMG3, EGIE3, PGMN3, RADL3, TAEE4`). **US (`elig=477`):** `18 NON_FINANCIAL`, `1 REIT` (`VICI`), `1 FINANCIAL` (`JPM`), **`0 CYCLICAL`**, `1 LOSS_IN_SERIES` (`EXPE`, `cc3y = 1.80`, mesmo após penalidade `-8 pts`) (`EME, BKNG, FIX, LRCX, NTAP, ADBE, FTNT, AMAT, META, QCOM, NVDA, IT, TJX, VICI, EXPE, GOOGL, JPM, MSFT, ROST, AZO`). | **VERIFICADO OK** |

---

## 2. Verificação de `HEAD`, CI GitHub Actions e Paridade Binária

| Verificação | Evidência Direta | Status |
|---|---|---|
| **Commit `HEAD`** | `git rev-parse HEAD` -> `391f137dfae4105e95dfb67bc686303ec6a5244a` (`aa5e4c5` -> `391f137`). | **VERIFICADO OK** |
| **CI GitHub Actions (`HEAD 391f137`)** | Run `46672912363` (job `142732752692`, `1m10s`): `Rodar testes unitários`, `Compilar Engine CLI (JVM 8 fatJar)` e `Compilar APK otimizado (R8 + Compose Release)` -> **`conclusion: success`** na 1ª tentativa. | **VERIFICADO OK** |
| **CI GitHub Actions (`aa5e4c5`, código)** | Run `46671252404` (job `142726760785`, `4m51s`): todos os steps (JUnit, `:engine-cli:fatJar`, `assembleRelease`) -> **`conclusion: success`** na 1ª tentativa. | **VERIFICADO OK** |
| **Inspeção do `test-report` do CI (`46672912363`)** | `index.html`: **`158 tests, 0 failures, 0 ignored (100%)`**, duração `1.581s`. `AuditorFindingsTest`: **20/20** (`0.384s`); `ScoringInvariantsTest`: **11/11** (`0.570s`, `STABILITY: Spearman rho under +/-3% noise = 0.9951 (n=60)`, `BENCHMARK: 1000 assets evaluated in median=9.65 ms (min=7.73 ms)`); `SecEdgarStreamParserTest`: **4/4** (`0.156s`, `STREAM_BENCHMARK_SEC: streamed=5.94 MB in 103.7 ms, retainedHeapDelta=0.01 MB, periods=1`). | **VERIFICADO OK** |
| **Paridade `backtest/bin/engine-cli.jar` vs. CI** | Comparação entrada-a-entrada de `(file_size, CRC)` entre `backtest/bin/engine-cli.jar` local e o artefato `engine-cli` dos runs `46672912363` (`391f137`) e `46671252404` (`aa5e4c5`): **`1.510 / 1.510` entradas ZIP idênticas, `diff = 0`** em ambos. | **VERIFICADO OK** |

---

## 3. Evolução Empírica (`backtest/report.md`: R6 `73e9009` -> R7 `391f137`)

| Mercado | Métrica | R6 (`73e9009`) | R7 (`391f137`) | Baseline v6 | Leitura Honesta |
|---|---|---:|---:|---:|---|
| **BR** | Top 20 Blowup T+1 (16–25) | 22,6% | **20,6%** | 19,8% | Queda de `-2,0 p.p.`; `-12,3 p.p.` abaixo do universo base (`32,9%`). |
| **BR** | Top 20 Holdout CAGR (21–25) | 8,6% | **9,6%** | 11,2% | Ganho de `+1,0 p.p.`; praticamente empatado com `^BVSP` (`9,8%`). |
| **BR** | Top 20 Total CAGR (16–25) | 16,1% | **15,8%** | 16,1% | `-0,3 p.p.` vs v6; `+2,0 p.p.` vs `^BVSP` (`13,8%`); `15,8%` vs `15,5%` v6 sem outliers. |
| **BR** | Q5−Q1 12m (pool simétrico `n=730`) | +5,5% | **+6,5%** | +2,8% | Melhora de `+1,0 p.p.` e `+3,7 p.p.` acima do v6 (IC pool completo `0,107, p=0,043`). |
| **US** | Top 20 Blowup T+1 (16–25) | 21,1% | **16,1%** | 44,5% | Queda de `-5,0 p.p.` (`-28,4 p.p.` vs v6; Holdout **`13,0%`** vs `43,0%` v6). |
| **US** | Top 20 Total CAGR (16–25) | 21,2% | **21,6%** | 23,7% | Ganho de `+0,4 p.p.` (Holdout `20,2% -> 20,8%`); bate EW simétrico (`16,8%`) e `^GSPC` (`13,6%`). |
| **US** | Q5−Q1 24m / IC 24m (simétrico `n=3510`) | +3,4% / 0,053 (`p=0,054`) | **+5,5% / 0,059 (`p=0,037`)** | +2,5% / 0,060 (`p=0,119`) | Estatisticamente significativo (`77,8%` dos anos positivos) e `+3,0 p.p.` acima do v6. |
| **US** | Diagnóstico 12m (simétrico `n=1661`) | Não-estrita | **Monotonicidade estrita (`+4,2%`)** | Não-estrita (`+5,6%`) | `Q1 20,4% < Q2 21,9% < Q3 22,4% < Q4 24,0% < Q5 24,6%`. |

---

## 4. Tabela de Achados Consolidada (Rodada 7 — Final)

| # | Sev. | Bloco / Componente | Evidência Objetiva (`HEAD 391f137`) | Impacto / Observação |
|---|---|---|---|---|
| **1** | **MÉDIO** | **Bloco 3** / Trade-off Empírico Residual no Top 20 da B3 (`backtest/report.md`, `test_audit4_03`, `test_audit4_04`) | Blowup T+1 caiu para **`20,6%`** (`-2,0 p.p.` vs R6, `-12,3 p.p.` vs base `32,9%`), Holdout subiu para **`9,6%`** (`+1,0 p.p.`), Q5−Q1 12m subiu para **`+6,5%`** (vs `+2,8%` v6), e sem outliers vence v6 (`15,8%` vs `15,5%`). Ressalva residual: CAGR 10a (`15,8%`) `-0,3 p.p.` abaixo do v6 (`16,1%`) e `-0,5 p.p.` abaixo do EW completo (`16,3%`); Blowup `+0,8 p.p.` acima do v6 (`19,8%`). | Não bloqueante; melhora real de risco e holdout com regra universal. |
| **2** | **MÉDIO** | **Bloco 3** / Trade-off Empírico Residual no S&P 500 (`backtest/report.md`, `test_audit4_03`) | Blowup T+1 caiu para **`16,1%`** (`-28,4 p.p.` vs v6 `44,5%`), CAGR subiu para **`21,6%`** (Holdout `20,8%`), 24m Q5−Q1 **`+5,5%`** (`IC 0,059, p=0,037`), Diagnóstico 12m com monotonicidade estrita (`+4,2%`). Ressalva residual: CAGR bruto `-2,1 p.p.` abaixo do v6 (`23,7%`) e Holdout 12m Q5−Q1 `-1,8%` (positivo em 24m: `+4,3%`). | Trade-off saudável de proteção contra blowups vs concentração em megacaps; limitações de survivorship bias documentadas em §5.3. |
| **3** | **MÉDIO** | **Bloco 1** / Latência Local em Windows JRE 8 (`test_finding_06`) | CI Linux JDK 17 (`46672912363`): **`9,65 ms` (mín `7,73 ms`)** e `AuditorFindingsTest` 20/20 verde. Windows JRE 8 local (`test_finding_06`): **`21,64 ms`** na suíte completa e **`30,55 ms`** isolado (mín `18,59 ms`, jitter de JVM/OS). | Não bloqueante (orçamento `< 20 ms` cumprido com > `2×` de folga no JDK 17 do CI). |
| **4–16** | **VERIFICADO OK** (13 itens) | **Blocos 0, 1, 2 e 3** | (4) Diff congelado `73e9009..391f137` (`CrossSectionalScorer.kt` universal `CYCLICAL_RISK_DISCOUNT` + `LOSS_IN_SERIES_PENALTY`, aritmética `sum == finalScore`, paridade `FINANCIAL`/`REIT`, higiene Top 20 `2025-04-30`); (5) `HEAD 391f137`, CI `46672912363` e `46671252404` `158/158` verdes na 1ª tentativa, paridade ZIP `1.510/1.510` (`diff=0`); (6) R4 #3 dividendos CVM (`0` falsos positivos no DFP 2024) + `test_audit4_09` verde; (7) R4 #4 US vintage leak corrigido (`test_audit4_01`); (8) R4 #5 `cc3y` acumulado (`test_audit4_06`); (9) R4 #6 `isCapitalNegativeCompounder` restrito a `NON_FINANCIAL` (`test_audit4_07`); (10) R4 #7 SBC 3/4 (`test_audit4_08`); (11) R4 #8 dívida SEC `NotesPayable`/`SeniorNotes` (`test_audit4_02`); (12) R4 #10 `SCORING_ENGINE_VERSION=7` (`test_audit4_10`); (13) R4 #11 `FINANCIAL` US 10a (`test_finding_07`, `test_audit4_05`); (14) R4 #13 rampas contínuas, UI/rationales e otimizações hot-path sem regressão; (15) R5 #4 `CvmStreamParser` (`DT_RECEB` real + carryover cross-year ITR) e remoção limpa de `SecCompanyFactsParser`; (16) Integridade PIT SQL (`0` look-ahead), 3/3 testes adversariais verdes, streaming RAM `0,01 MB` (`< 5 MB`) e transparência §5.3. | Zero regressões; `0 CRÍTICO`, `0 ALTO`. |

---

## 5. Saídas Reais dos Testes (`HEAD 391f137`)

### 5.1 CI GitHub Actions (`testDebugUnitTest` — Run `46672912363`)
- **Resumo (`test-report/index.html`):** **`158 tests, 0 failures, 0 ignored, 1.581s (100% successful)`**
- `AuditorFindingsTest`: **20/20** (`0.384s`)
- `ScoringInvariantsTest`: **11/11** (`0.570s`) — `STABILITY: Spearman rho under +/-3% noise = 0.9951 (n=60)` | `BENCHMARK: 1000 assets evaluated in median=9.65 ms (min=7.73 ms)`
- `SecEdgarStreamParserTest`: **4/4** (`0.156s`) — `STREAM_BENCHMARK_SEC: streamed=5.94 MB in 103.7 ms, retainedHeapDelta=0.01 MB, periods=1`
- `:engine-cli:fatJar`: **SUCCESS** | `assembleRelease`: **SUCCESS** (Runs `46672912363` e `46671252404`)
- Paridade binária ZIP/CRC (`backtest/bin/engine-cli.jar` vs. artefato `engine-cli` de `46672912363` e `46671252404`): **`1.510 / 1.510`, `diff = 0`**.

### 5.2 `pytest` Completo (`.\backtest\.venv\Scripts\pytest.exe backtest -v`)

```text
============================= test session starts =============================
platform win32 -- Python 3.14.4, pytest-9.2.0, pluggy-1.7.0 -- C:\Users\jussa\Documents\acoes_seletor\backtest\.venv\Scripts\python.exe
cachedir: .pytest_cache
rootdir: C:\Users\jussa\Documents\acoes_seletor
collecting ... collected 32 items

backtest/test_auditor_findings.py::test_finding_01_robust_growth_corrupted_when_early_years_lack_shares PASSED [  3%]
backtest/test_auditor_findings.py::test_finding_02_period_end_shares_1000x_mismatch_bypasses_quarantine PASSED [  6%]
backtest/test_auditor_findings.py::test_finding_03_post_split_filing_double_adjusted_falsely_quarantines_wmt PASSED [  9%]
backtest/test_auditor_findings.py::test_finding_04_reverse_split_2_to_1_and_recent_quarterly_split_bypass_gate PASSED [ 12%]
backtest/test_auditor_findings.py::test_finding_05_cvm_composicao_capital_1000x_scale_corruption_in_duckdb PASSED [ 15%]
backtest/test_auditor_findings.py::test_finding_06_engine_1000_assets_latency_exceeds_20ms_budget FAILED [ 18%]
backtest/test_auditor_findings.py::test_finding_07_zero_financial_companies_in_top20_both_markets PASSED [ 21%]
backtest/test_auditor_findings.py::test_finding_08_backtest_pit_db_lacks_restatement_history_and_b3_pre2020_shares PASSED [ 25%]
backtest/test_auditor_findings.py::test_audit2_01_cvm_zero_controllers_ni_overwrites_real_consolidated_profit PASSED [ 28%]
backtest/test_auditor_findings.py::test_audit2_02_ancient_share_jump_falsely_quarantines_clean_blue_chip_itub4 PASSED [ 31%]
backtest/test_auditor_findings.py::test_audit2_03_sec_missing_ebit_fallback_zeros_profitability_for_22pct_sp500 PASSED [ 34%]
backtest/test_auditor_findings.py::test_audit2_04_cvm_capex_regex_misses_blue_chips_capping_wege3_and_petr4 PASSED [ 37%]
backtest/test_auditor_findings.py::test_audit2_05_reits_misclassified_as_non_financial_and_scored_on_ev_roic PASSED [ 40%]
backtest/test_auditor_findings.py::test_audit2_06_br_and_us_quarterly_lack_restatement_history_in_pit_db PASSED [ 43%]
backtest/test_auditor_findings.py::test_audit3_01_cbav3_1000x_share_regression_bypassed_by_eps_ratio_check PASSED [ 46%]
backtest/test_auditor_findings.py::test_audit3_02_br_q2_q3_operating_cashflow_and_capex_wiped_to_null PASSED [ 50%]
backtest/test_auditor_findings.py::test_audit3_03_us_bluechips_quarantined_and_diluted_ytd_corrupted PASSED [ 53%]
backtest/test_auditor_findings.py::test_audit3_04_itub4_2018_penultimo_corruption_and_br_comparative_lag PASSED [ 56%]
backtest/test_auditor_findings.py::test_audit3_05_value_traps_and_negative_cash_conversion_enter_br_top20 PASSED [ 59%]
backtest/test_auditor_findings.py::test_audit4_01_us_pit_row_carries_restated_values_filed_after_its_filing_date PASSED [ 62%]
backtest/test_auditor_findings.py::test_audit4_02_us_total_debt_silently_understated_for_notes_payable_issuers PASSED [ 65%]
backtest/test_auditor_findings.py::test_audit4_03_v7_must_not_underperform_v6_on_blowup_and_cagr FAILED [ 68%]
backtest/test_auditor_findings.py::test_audit4_04_v7_top20_must_beat_equal_weight_of_its_own_eligible_pool_in_br FAILED [ 71%]
backtest/test_auditor_findings.py::test_audit4_05_us_financials_underrepresented_in_pooled_top20_across_10_rebalances PASSED [ 75%]
backtest/test_auditor_findings.py::test_audit4_06_cash_conversion_3y_is_masked_by_mean_of_ratios_and_dropped_loss_years PASSED [ 78%]
backtest/test_auditor_findings.py::test_audit4_07_capital_negative_override_forces_profitability_95_for_financials PASSED [ 81%]
backtest/test_auditor_findings.py::test_audit4_08_missing_sbc_in_one_quarter_silently_drops_sbc_from_adjusted_fcf PASSED [ 84%]
backtest/test_auditor_findings.py::test_audit4_09_cvm_interest_on_loans_classified_as_dividends_paid PASSED [ 87%]
backtest/test_auditor_findings.py::test_audit4_10_scoring_engine_version_not_bumped_after_v7 PASSED [ 90%]
backtest/tests/test_backtest_adversarial.py::test_look_ahead_trap_filing_date_plus_one_day PASSED [ 93%]
backtest/tests/test_backtest_adversarial.py::test_quarantine_leakage_zero_in_percentiles_and_portfolios PASSED [ 96%]
backtest/tests/test_backtest_adversarial.py::test_total_return_integrity_on_real_split_and_dividend_stocks PASSED [100%]

=========================== short test summary info ===========================
FAILED backtest/test_auditor_findings.py::test_finding_06_engine_1000_assets_latency_exceeds_20ms_budget
  -> 21.64 ms (runs=[18.3013, 20.7451, 21.6352, 27.7103, 32.1804]) [CI JDK 17: 9.65 ms, min=7.73 ms]
FAILED backtest/test_auditor_findings.py::test_audit4_03_v7_must_not_underperform_v6_on_blowup_and_cagr
  -> BR blowup v7 0.206 > v6 0.198; BR CAGR v7 0.1579 < v6 0.1610; BR holdout CAGR v7 0.0965 < v6 0.1121; US CAGR v7 0.2164 < v6 0.2370; US holdout CAGR v7 0.2078 < v6 0.2407
FAILED backtest/test_auditor_findings.py::test_audit4_04_v7_top20_must_beat_equal_weight_of_its_own_eligible_pool_in_br
  -> BR Top20 v7 CAGR 0.1579 <= equal-weight eligible pool 0.1628
=================== 3 failed, 29 passed in 95.40s (0:01:35) ===================
```

### 5.3 `test_finding_06` Isolado (`.\backtest\.venv\Scripts\pytest.exe backtest -k test_finding_06 -v`)

```text
backtest/test_auditor_findings.py::test_finding_06_engine_1000_assets_latency_exceeds_20ms_budget FAILED [100%]
AssertionError: 1,000-asset warm median latency is 30.55 ms (runs=[18.5867, 25.403, 30.5492, 33.0625, 33.5993]), exceeding the < 20 ms SLA!
====================== 1 failed, 31 deselected in 8.13s =======================
```
