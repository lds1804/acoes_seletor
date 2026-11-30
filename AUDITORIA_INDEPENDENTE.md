# Auditoria Independente e Hostil (Rodada 3) — Lynch Screener (`HEAD d35c29e`)

**Data da Auditoria:** 2026-11-30  
**Commit Auditado (`HEAD`):** `d35c29eb394ae0f3a0d23d7b5a75b457d9c50416` (`d35c29e`, após os commits de correção `76bcaca24ec22bc9086315f62965b02894a270ac` e `d35c29e`)  
**Escopo:** App Android (`app/src/main/**`), Motor Quantitativo (`engine/**`, `engine-cli/**`), Pipeline Point-in-Time e Backtest (`backtest/ingest.py`, `backtest/simulator.py`, `backtest/lynch_pit.duckdb`, `backtest/report.md`, `backtest/bin/engine-cli.jar`).  
**Regra de Ouro:** Nenhum arquivo de produção foi modificado. Apenas este relatório (`AUDITORIA_INDEPENDENTE.md`) e testes de reprodução (`backtest/test_auditor_findings.py`, `app/src/test/java/com/lynchscreener/AuditorFindingsTest.kt`) foram criados/atualizados.

---

## 0. Verificação de Integridade do `HEAD`, CI (`gh`) e Paridade de Binário

| Verificação | Evidência Direta | Status |
|---|---|---|
| **Commit `HEAD`** | `git rev-parse HEAD` -> `d35c29eb394ae0f3a0d23d7b5a75b457d9c50416` | **VERIFICADO OK** |
| **Diferença `76bcaca` -> `d35c29e`** | `git diff 76bcaca d35c29e --stat`: alterou apenas `backtest/ingest.py`, `backtest/report.md`, `backtest/run_audit.py`, `backtest/test_auditor_findings.py`. `diff` em `engine/`, `engine-cli/`, `app/` é vazio. | **VERIFICADO OK** |
| **CI GitHub Actions (`76bcaca`)** | Run `46488730363` (`2026-11-30T18:50:40Z`): `Rodar testes unitários` (`gradle testDebugUnitTest --no-daemon`), `Compilar Engine CLI (JVM 8 fatJar)`, `Compilar APK otimizado (R8 + Compose Release)` -> `conclusion: success`. | **VERIFICADO OK** |
| **CI GitHub Actions (`HEAD d35c29e`)** | Run `46491168163` (`2026-11-30T19:04:18Z`): `conclusion: success` (todos os 11 passos principais verdes; `:app:testDebugUnitTest` reutilizou o cache de `46488730363` pois código Kotlin/Android não mudou entre `76bcaca` e `d35c29e`). | **VERIFICADO OK** |
| **Inspeção do `test-report` do CI** | `test-report/index.html` (Gradle 8.11.1, `Nov 30, 2026, 6:52:08 PM`): **150 tests, 0 failures, 0 ignored (100%)**, duração `1.916s`. `AuditorFindingsTest`: **12/12 passed** (`finding01..08` + `audit2_01..04`); `CvmStreamParserTest`: **3/3 passed**; `SecEdgarStreamParserTest`: **4/4 passed** (`STREAM_BENCHMARK_SEC: streamed=5.94 MB in 103.2 ms, retainedHeapDelta=0.02 MB, periods=1`). | **VERIFICADO OK** |
| **Paridade `backtest/bin/engine-cli.jar` vs. CI** | Ambos têm **2.625.199 bytes** e **1.501 entradas ZIP**; comparação entrada-a-entrada de `(file_size, CRC)` retornou **`diffs= []`** (bytecode 100% idêntico). SHA256 externo difere apenas por timestamps de empacotamento ZIP (`10cf94a79e770e1c50116c41d926c01b8f58e6a7333ee2cc6a2c559f80547112` local vs. `1c8e84917025f9550fb8823f243ad7f56197125b5944d2033f83c1c09f73cc6c` no artefato `engine-cli-all.jar`). | **VERIFICADO OK** |
| **`pytest` local (`HEAD` + novos testes Rodada 3)** | `.\backtest\.venv\Scripts\pytest.exe backtest -v`: **8 failed, 14 passed in 66.01s** (`test_finding_05/06/07` + `test_audit3_01..05` falharam conforme reproduções abaixo). | **FALHAS REPRODUZIDAS** |
| **Novos testes Kotlin `audit3_01..04` em `AuditorFindingsTest.kt`** | Ambiente Windows local não possui `gradlew`/`gradle` (`Test-Path gradlew.bat` = `False`); assinaturas verificadas contra o código-fonte Kotlin, execução JUnit pendente no próximo push ao CI. | **NÃO VERIFICÁVEL LOCALMENTE (SEM GRADLE)** |

---

## 1. Tabela de Achados (Ordenada por Severidade)

| # | Sev. | Bloco / Componente | Evidência Objetiva | Impacto Real no Ranking ou no App | Correção Mínima Recomendada |
|---|---|---|---|---|---|
| **1** | **CRÍTICO** | **Bloco 1 & 3** / `CvmStreamParser.kt` (L694–696, L714–720) & `backtest/ingest.py` (L931–933, L945–951) & `TtmReconstructor.kt` (L290, L351–353) | Na leitura do ITR da CVM, a DRE isolada do 2ºT (`90d`, `ocf=null`) e 3ºT (`91d`, `ocf=null`) entra em `ytdByStart` porque `days in 68..112`. Ao iterar `ytdByStart`, a cláusula `if (currDays in 68..112)` **sobrescreve incondicionalmente** `decumulatedDfc[periodEnd]` com `(null, null, null)`. Em `lynch_pit.duckdb`, apenas **4/375** linhas BR em `2024-06-30` (empresas com ano fiscal em abril: `JALL3`, `RAIZ4`, `SMTO3`, `CTCA3`) e **2/377** em `2024-09-30` (ano fiscal em julho: `PTNT4`, `AGRO3`) têm OCF; `WEGE3` tem `6.01`/`6.02` válidos em `itr_cia_aberta_DFC_MI_con_2024.csv` (`3.078.816` e `4.670.283` mil), mas virou `NULL`. | Destrói ~99% do FCO/CapEx de 2ºT e 3ºT na B3 (e o Q4 sintetizado herda `null`). Em `2025-04-30`, `TtmReconstructor.sumQuarters` cai em fallback por campo para o FCO/CapEx **defasado de FY2024** enquanto usa Lucro Líquido TTM ao vivo do 1ºT/2025: em `WEGE3`, isso ocultou uma queda de ~R$ 1,31 bilhão no FCL TTM (+24% de superestimação em `AdjFCF`) e distorce `CashConversion` no Brasil inteiro. | Em `ytdByStart`, só alimentar `decumulatedDfc` quando a entrada vier de DFC (ou possuir `ocf/capex/div` não-nulos), **ou** nunca sobrescrever entrada existente não-nula em `decumulatedDfc` por DRE isolada sem DFC. Bloquear fallback parcial misturando janela de OCF FY com Lucro TTM. |
| **2** | **CRÍTICO** | **Bloco 1 & 2** / `SecEdgarStreamParser.kt` (L378–434, L477–488, L537–598), `backtest/ingest.py`, `DataQualityGate.kt` (L21), `FundamentalMetricsCalculator.kt` (L251–252, L441–469) | Quatro falhas acopladas no parser SEC/gate US: **(a)** montagem independente por `filingDate` mais recente por tag mistura `WeightedAverageNumberOfDilutedSharesOutstanding` pós-split de comparativo futuro (`NVDA` FY2023 `25.07B` em `2025-02-26`) com `EntityCommonStockSharesOutstanding` pré-split (`2.466B` em `2023-02-24`, `ratio = 10.17 >= 1.35`); **(b)** `resolveQuarterFlowSeries` subtrai `6M - Q1` em `DILUTED_SHARES_TAGS`, criando **489** linhas US corrompidas (`A` `355` vs `345M`, `AXP` `861` vs `860M`, `68` linhas com `dil < 100k` e `pe > 1M`); **(c)** `360` linhas em `68` tickers (`MCD`, `AAPL`, `ADSK`, `AMT`, `AMCR`) têm razão `pe/dil > 50` ou `< 0.02` por tag SEC reportada em milhões sob `"unit": "shares"` (`MCD = 721.9` vs `716.6M`); **(d)** limiar `1.35x` / `50%` pune M&As legítimos (`O` +64% VEREIT) e `deriveEbit = PretaxIncome` cria falsa queda de `-43.7%` no EBIT de `O` (e afeta `50` empresas US no FY2024). | **72/494 (14,6%)** das empresas do S&P 500 estão em quarentena em `2025-04-30` (**813/4.687 = 17,3%** no backtest, `500` por `UNADJUSTED_SHARE_JUMP`), expulsando `NVDA`, `AVGO`, `ANET`, `O`, `MCD`, `APH`, `CRWD`, `BA` (`score = 0`). | Jamais usar `resolveQuarterFlowSeries` (subtração YTD) em `WeightedAverageNumberOfDilutedSharesOutstanding`; usar séries alinhadas à mesma data de arquivamento (*filing vintage*) ou detectar salto exato de fator de split entre `periodEndShares` e `dilutedShares`; normalizar escala 10⁶ SEC quando `dil` é ~10⁻⁶ de `pe` ou `MCap/Rev` absurdo; exigir `splits` / identidade contábil em vez de punir emissões M&A. |
| **3** | **CRÍTICO** | **Bloco 1** / `CvmStreamParser.kt` (L546–550) & `backtest/ingest.py` (L307–312) — Regressão de `76bcaca` / `d35c29e` | `normalizeCvmShares` retorna imediatamente quando `0.5 <= epsAnchor / rawCapitalShares <= 2.0`, **antes** de verificar `eqPerShare > 500 || revPerShare > 1000`. Em `CBAV3` DFP 2024 (`dfp_cia_aberta_2024.zip`), `composicao_capital` reporta `651.073` (em milhares), `equity = R$ 3,784B` (`R$ 5.812/ação`) e `rev = R$ 8,174B` (`R$ 12.554/ação`), mas `DRE 3.99.01.01` reporta LPA por **lote de mil** (`-277.0`), produzindo `ratio = 1.0018` e bypassando a multiplicação por 1.000. | `CBAV3` (liquidez `R$ 25,3M/dia`) fica com `651.073` ações em vez de `651,07M`, `marketCap = R$ 2,56 milhões` (erro de **1.000×**), `P/S = 0,000313`, `P/VP = 0,000676` e `DY = 5.073%` em `2025-04-30` (só não entrou no Top 20 pelo teto de prejuízo TTM). *(Nota sobre `test_finding_05`: os outros 9/10 tickers são microcaps/RJ legítimos).* | Só aceitar `ratio in 0.5..2.0` como "unidade real" se `eqPerShare <= 500.0 && revPerShare <= 1000.0` (ou forçar `× 1000` sempre que `eqPerShare > 500` ou `revPerShare > 1000` na ausência de splits/preços compatíveis). |
| **4** | **ALTO** | **Bloco 1, 2 & 3** / `backtest/ingest.py` (L741, L876) & `FundamentalMetricsCalculator.kt` (L605) — Regressão de `d35c29e` | `d35c29e` passou a ingerir `ORDEM_EXERC = PENÚLTIMO` nos DFPs anuais BR sem restringir `composicao_capital` (que só existe para `DT_REFER = Y`, nunca `Y-1`). Como `PENÚLTIMO` tem `filing_date` do ano `Y+1` e cai no fallback `DRE 3.99`, `5.380/10.545` linhas anuais BR ficaram com `filing_date - period_end > 365 dias`, e `ITUB4` FY2018 (`2018-12-31`) foi sobrescrito pelo DFP 2019 `PENÚLTIMO` (`filing_date = 2020-02-10`) com apenas **`9.767.451` ações** (erro ~1.000× frente a `9,79B` em 2019). | Como `growthWindowYears = 7` inclui `2018..2024`, a regressão log-EPS de `ITUB4` desaba para **`robustGrowth = -48,17%/ano`**, derrubando `ITUB4` para **`score = 53`** (`growthPercentile = 26,3`, #91 na B3 em `2025-04-30` vs. `score_v6 = 83`), o que ajuda a manter `FINANCIAL` com `0/20` no Top 20 `ALL_ELIGIBLE` BR (`test_finding_07`). | Não usar `PENÚLTIMO` para sobrescrever DFP original do ano `Y-1` no mesmo nível que `ÚLTIMO` (só preencher ano sem `ÚLTIMO`, e nunca emparelhar `PENÚLTIMO` com `3.99` inconsistente sem validação por preço/`eqPerShare`). |
| **5** | **ALTO** | **Bloco 3** / Backtest PIT US (`CrossSectionalScorer.kt`, `DataQualityGate.kt`, `sp500_universe.json`) | No US (`backtest/report.md` e simulação reproduzida): **(a)** quintis são invertidos em 12m (`Q1 = 25,0% > Q5 = 20,3%`, spread **`-4,7%`**) e 24m (`Q1 = 50,3% > Q5 = 39,0%`, spread **`-11,4%`**) no consolidado e no holdout 2021–2025 (`Q1 = 23,1% > Q5 = 19,0%`, spread `-4,1%`); **(b)** IC 12m é estatisticamente nulo (`mean_ic = +0,0136`, `t = 0,66`, `p = 0,525`; **negativo `-0,0234`** em 2016–2020); **(c)** `Top 20 v7` perde para `v6` (`19,7%` vs `22,3%` CAGR) e, sem Top 3 outliers (`17,81%`), perde até para o **`Equal-Weight` (`18,83%`)**. Mérito positivo real no US: corte de *Blowup T+1* (`23,7%` vs `42,0%` no v6) e `pior ano` (`+0,5%` vs `-3,7%`). | Na bolsa americana, o score contínuo v7 não separa vencedores de perdedores ex-post: `market_cap` teve correlação `-0,142` (`p = 6,8e-19`) com retorno 12m enquanto `val/prof/grow/qual` tiveram `p > 0,27`. Isso decorre da combinação de: (i) viés de sobrevivência da lista atual do S&P 500 que infla turnarounds sobreviventes no Q1 (`LITE +1428%`, `CVNA +1107%`, `CIEN +686%`, `VRT +536%`), e (ii) bugs de quarentena/parser expulsando compounders pós-split (`NVDA`, `AVGO`, `ANET`) e penalização severa de recompra (`NEGATIVE_OR_TINY_EQUITY`). | Corrigir quarentenas indevidas no parser SEC (Achado #2), testar universo US livre de viés de sobrevivência (constituintes históricos) e revisar o peso/tratamento de `FCF Yield` vs. `P/L`/`EV/EBIT` em big techs de alto reinvestimento. |
| **6** | **ALTO** | **Bloco 2 & 3** / `CrossSectionalScorer.kt` (L265, L313–325) — Higiene do Top 20 e *Blowup Rate T+1* na B3 | Na B3, o *Blowup Rate T+1* do v7 **piorou frente ao v6**: **`24,1%` (`48/199`) contra `20,8%` (`41/197`) no v6**, e no Holdout 2021–2025 o v7 perdeu do v6 (`10,00%` vs `10,44%` CAGR; pior ano `-11,3%` vs `-4,9%`). O motor só limita nota por prejuízo TTM (`cap 35`) e dados faltantes (`cap 60`), **sem nenhum teto ou penalidade para `LOW_CASH_CONVERSION` (`cc < 0,60`), `VALUE_TRAP` ou `WARNING`**. Além disso, `avg3(pGrowth, pRevYoY, pMarginDelta)` permite que `AZEV4` (2022-04-30) com `robustGrowth = -0,60` e categoria `Value Trap` receba **`growthPercentile = 85,6`**! | Entraram no Top 20 B3 empresas em colapso operacional com baixa/negativa conversão de caixa: `TEND3` (`score=73, cc=52%, -77,4%`), `ALLD3` (`score=75, cc=11%, -63,3%`), `AZEV4` (`Value Trap, score=66, cc=-68%, -61,0%`). Em `2025-04-30`, **6/20** do Top 20 Investível BR têm `CashConversion < 0%` (`LAVV3 -57%`, `VIVA3 -4%`, `CYRE3 -58%`, `MDNE3 -21%`, `MILS3 -19%`, `TTEN3 -6%`), **11/20** têm `WARNING`, e em `ALL_ELIGIBLE` o **#2 geral (`AHEB3`, `score=92`) é `Value Trap` com `cc=24,9%`**. | Aplicar cap de pontuação (ex.: `<= 65`) quando `cashConversion3y < 0.40` ou `category == VALUE_TRAP`, exigir `robustGrowth > 0` para pontuar alto no pilar Crescimento (impedindo `MarginDeltaYoY`/`RevYoY` de dar percentil 85 com `robustGrowth = -60%`), e penalizar `LOSS_IN_SERIES` + `LOW_CASH_CONVERSION` combinados. |
| **7** | **ALTO** | **Bloco 1 & 2** / `CrossSectionalScorer.kt` (L357–360, L379–382), `DataQualityGate.kt` (L54), `StockRankCard.kt` (L190–192) | Três inconsistências com a nova classe `AssetClass.REIT`: **(a)** `CrossSectionalScorer` pontua `REIT` via `ROE` e `Payout/Volatilidade` (L261, L273), mas exibe no rationale `"ROIC TTM e ROIC médio 3 anos"` e `"FCF/Lucro 3a, diluição de ações e Dív.Líq/EBIT"`; **(b)** `DataQualityGate.kt` L54 exige `MISSING_EQUITY` apenas para `AssetClass.FINANCIAL`, omitindo `REIT` (que também depende 100% de `equity` para `P/VP` e `ROE`); **(c)** `StockRankCard.kt` L190 checa `isFinancial` e continua exibindo `ROIC` para REITs (`SPG` `ROIC = 8,5%` vs `ROE = 80,5%`). | Usuário recebe justificativas contraditórias com a nota real do REIT (`CCI` #5 US, `SPG` #8 US) e um REIT sem Patrimônio Líquido não dispara `MISSING_EQUITY`. | Incluir `AssetClass.REIT` nos `when (ac)` das linhas 357–360 e 379–382 de `CrossSectionalScorer.kt`, em `DataQualityGate.kt` L54, e na exibição de UI (`StockRankCard.kt`). |
| **8** | **ALTO** | **Bloco 1** / `CvmEarningsWorker.kt` (L77–123) & `CvmClient.kt` (L98–260) | `CvmEarningsWorker` executa a Fase 2 streaming (`streamFcaMapping` + `streamStatementZip` sobre o ZIP CVM de 60–80 MB) **e logo em seguida** executa a Fase 1 legada (`fetchTickerToCnpj` + `fetchCompanyData` -> `withZip`), que baixa os **mesmos** ZIPs de FCA e DFP/ITR uma segunda vez via `downloadTo`. | Consumo duplo de rede (~1,2+ GB em sincronização completa de 10 anos) e manutenção de dois caminhos de parsing divergentes no app Android. | Consolidar o worker para usar exclusivamente a Fase 2 (`streamFcaMapping` + `streamStatementZip`) ou alimentar os dados de cobertura legados a partir da mesma leitura em fluxo único. |
| **9** | **MÉDIO** | **Bloco 2** / `CrossSectionalScorer.kt` (`reRankPillarWithinClass`) + `test_finding_07` | Em `2025-04-30` no universo `ALL_ELIGIBLE` (pool do `engine-cli` / app), `FINANCIAL` (`n=20`, `max=72`) tem **`0` empresas no Top 20** (corte `#20 = 73`), enquanto `INVESTABLE_1M` (`n=12`) tem apenas **`1`** (`BRBI11` #18, `score=69`). A compressão intrínseca melhorou (`mean=50,0, std=18,37`), mas o corte de 2025 caiu em `0` na B3 principalmente porque `ITUB4` foi destruído pelo Achado #4 (`score=53`) e `IRBR3` está quarentenado. | `test_finding_07` segue falhando com `{'BR': 0, 'US': 2}`; grandes bancos rentáveis da B3 desaparecem do Top 20. | Corrigir Achado #4 (`ITUB4` FY2018) e avaliar distribuição pós-correção (`NON_FINANCIAL` tem `n=138` -> cauda extrema chega a 94 vs `n=20` em `FINANCIAL` chegando a 72). |
| **10** | **MÉDIO** | **Bloco 1** / Performance do Motor (`finding08` vs `test_finding_06`) | No CI Linux x64 / JDK 17 (`76bcaca`/`d35c29e`), `finding08_engine_1000AssetsBenchmark_mustCompleteUnder20ms` **PASSOU** (`0.320s` total do teste). Porém, localmente em Windows (`java version "1.8.0_311"`, `engine-cli.jar` `-Xmx1536m`), `test_finding_06` registrou mediana warm de **`23,25 ms`** (`runs=[22.28, 23.09, 23.25, 27.16, 28.67] ms` na execução atual; `26,33 ms` antes da adição dos testes), acima do SLA de `20 ms`. | Folga estreita contra `< 20 ms` em JVM 8 / dispositivos Android ARM mais lentos, embora aprovada no ambiente CI JDK 17. | Reduzir alocações residuais em `TtmReconstructor` / `FundamentalMetricsCalculator` (ex.: cachear parsing ISO de datas ou evitar re-ordenar listas já ordenadas) para ter margem < 15 ms mesmo em JVM 8. |
| **11** | **VERIFICADO OK** | **Bloco 1** / Streaming RAM (`CvmStreamParser`, `SecEdgarStreamParser`) & Zeros Silenciosos | `SecEdgarStreamParserTest` no CI confirmou `STREAM_BENCHMARK_SEC: streamed=5.94 MB in 103.2 ms, retainedHeapDelta=0.02 MB, periods=1` (`JsonReader` pull). Inspeção de `CvmStreamParser.kt` confirma `ZipInputStream` + `BufferedReader` linha-a-linha sem `readText()`/DOM, e preservação de `null` em campos contábeis ausentes (corrigido também o bug `3.11.01 = 0` em `audit2_01`). | Baixíssimo risco de `OutOfMemoryError` no Android durante download/parse e ausência de zeros silenciosos fabricando caixa/dívida/CapEx inexistentes. | Manter invariantes nos testes de CI (`retainedHeapDelta < 5 MB`). |
| **12** | **VERIFICADO OK** | **Bloco 3** / Look-Ahead SQL & Cobertura T+1 sem Preço (`v_operational_blowups`) | Consultas diretas em `backtest/lynch_pit.duckdb`: **0** registros em `v_pit_financial_periods` com `filing_date > rebalance_date`; **0** snapshots com `trade_date > rebalance_date`; **0** splits futuros vazando. `test_look_ahead_trap_filing_date_plus_one_day` PASSOU. `v_operational_blowups` audita `102–144` empresas/ano BR sem preço no Yahoo (`24–49` blowups/ano sem preço incluídos no universo). | Estrutura relacional do backtest PIT em DuckDB não vaza futuro de `filing_date` nem preços, e o denominador de *Blowup T+1* inclui balanços CVM mesmo sem série de preço. | Manter as views PIT e limiar de look-ahead; corrigir apenas a contaminação de `filing_date` via `PENÚLTIMO` (Achado #4). |

---

## 2. Análise Detalhada por Bloco

### Bloco 1 — Código Android: Integridade Contábil, Memória, Worker, Latência e Veredicto sobre `test_finding_05`

1. **Conclusão Explícita sobre `test_finding_05` (`CTNM4`, `RPMG3`, `AGXY3`, `MGEL4`, `AMOB3`, `CBAV3`, etc.):**
   Ao inspecionar diretamente `lynch_pit.duckdb` (`v_pit_financial_periods` em `2025-04-30`) e os CSVs brutos dentro de `backtest/raw_cache/cvm/dfp_cia_aberta_2024.zip`:
   - **9 de 10 tickers são falsos positivos do limiar `MarketCap / Revenue < 0.05` de `test_finding_05`**, representando empresas reais em recuperação judicial, patrimônio líquido negativo ou microcaps altamente alavancadas:
     - `PDGR3`: `sh=1.743.495`, `px=0.67`, `mcap=R$ 1,17M`, `rev=R$ 120,0M`, `eq=-R$ 3,26B` (`P/S=0,0097`).
     - `AGXY3`: `sh=251.147.897`, `px=0.48`, `mcap=R$ 120,6M`, `rev=R$ 4,61B`, `eq=-R$ 1,75B` (`P/S=0,0261`).
     - `RPMG3`: CVM `composicao_capital` `67.692 - 7 = 67.685` (milhares) -> normalizado corretamente para `67.685.000`, `px=2.82`, `mcap=R$ 190,9M`, `rev=R$ 6,98B`, `eq=-R$ 6,51B` (`SUSPENSO`, `P/S=0,0273`).
     - `VVEO3`: `sh=315.808.308`, `px=1.15`, `mcap=R$ 363,2M`, `rev=R$ 11,58B` (`P/S=0,0314`).
     - `CTNM4`: CVM `composicao_capital` 2024 = `6.127.291` (pós-grupamento; pré-rebalanceamento 2023-12-31 `30.636.457`), `px=0.86`, `mcap=R$ 26,3M`, `rev=R$ 774,5M`, `eq=-R$ 312,3M`, `cvm_status=CANCELADA` (`P/S=0,0340`).
     - `TEKA4`: CVM `composicao_capital` `503` (milhares) -> normalizado para `503.000`, `px=21.25`, `mcap=R$ 10,7M`, `rev=R$ 297,7M`, `eq=-R$ 2,07B` (`SUSPENSO`, `P/S=0,0359`).
     - `MGEL4`: CVM `composicao_capital` `5.783.212`, `px=5.93`, `mcap=R$ 34,3M`, `rev=R$ 948,0M`, `eq=R$ 553k` (`P/S=0,0362`).
     - `AMOB3`: CVM `composicao_capital` `1.894.302.852`, `px=0.27`, `mcap=R$ 511,5M`, `rev=R$ 12,24B` (`P/S=0,0418`).
     - `FHER3`: `sh=53.857.284`, `px=3.65`, `mcap=R$ 196,6M`, `rev=R$ 4,61B`, `eq=-R$ 1,15B` (`P/S=0,0427`).
   - **1 de 10 (`CBAV3`) É UM ERRO REAL DE ESCALA 1.000× INTRODUZIDO EM `76bcaca`/`d35c29e`:** CVM `dfp_cia_aberta_composicao_capital_2024.csv` traz `651.073` (em milhares -> `651,07M` reais), `equity = R$ 3,784B` (`R$ 5.812/ação`) e `rev = R$ 8,174B` (`R$ 12.554/ação`), mas `DRE 3.99.01.01 = -277.0` (LPA por lote de mil) gera `epsAnchor = 652.242`, `ratio = 1.0018 ∈ [0.5, 2.0]` e aciona o curto-circuito em `normalizeCvmShares`, deixando `CBAV3` com `mcap = R$ 2,56M` (`P/S = 0,000313`). Esse bug foi isolado no novo teste `test_audit3_01` e `audit3_02`.

2. **Sobrescrita silenciosa de DFC 2ºT/3ºT na CVM (`WEGE3` e ~99% da B3):**
   Confirmado tanto no código de produção (`CvmStreamParser.kt` L694–720, com ordem de buckets de `HashMap` em Java verificada: `'2024-01-01'` bucket `1` -> `'2024-07-01'` bucket `9` -> `'2024-04-01'` bucket `15`) quanto em `ingest.py` L931–951 e no `lynch_pit.duckdb`: em `2024-06-30` apenas **4/375** linhas e em `2024-09-30` apenas **2/377** têm FCO não-nulo.

3. **Defeitos no parser SEC EDGAR (`NVDA`, `O`, `MCD`, `A`, `AXP`):**
   Verificado diretamente nos JSONs em `backtest/raw_cache/sec/`: `NVDA` (`CIK0001045810.json`) tem `WeightedAverageNumberOfDilutedSharesOutstanding` para `2023-01-29` como `2.507B` (`filed 2023-02-24`) e `25.07B` (`filed 2025-02-26`), enquanto `EntityCommonStockSharesOutstanding` só existe em `2023-02-24` (`2.47B`); `MCD` (`CIK0000063908.json`) tem `"unit": "shares"` com `val = 711.1` (em milhões); `O` (`CIK0000726728.json`) não tem `OperatingIncomeLoss` nem `InterestExpense` em FY2024, caindo para `PretaxIncome = 933,9M` (vs. `1.659,4M` em 2023).

---

### Bloco 2 — Coerência Estrutural do Ranking Atual (`2025-04-30`, B3 e S&P 500)

#### 2.1 Estatísticas dos 4 Pilares (Desvio Padrão e Spearman $\rho$ vs. Nota Final)

| Mercado / Pool | Pilar | N Válido | Nulos | Desvio Padrão | Spearman $\rho$ c/ Nota Final |
|---|---|---:|---:|---:|---:|
| **BR `ALL_ELIGIBLE`** (`N=207`, `Quar=229/436`) | Valuation | 194 | 13 | 29.28 | **+0.668** |
| **BR `ALL_ELIGIBLE`** | Rentabilidade | 203 | 4 | 29.33 | **+0.676** |
| **BR `ALL_ELIGIBLE`** | Crescimento | 206 | 1 | 29.26 | **+0.567** |
| **BR `ALL_ELIGIBLE`** | Qualidade | 203 | 4 | 29.26 | **+0.627** |
| **BR `INVESTABLE_1M`** (`N=128`) | Valuation | 127 | 1 | 27.08 | **+0.608** |
| **BR `INVESTABLE_1M`** | Rentabilidade | 128 | 0 | 27.90 | **+0.728** |
| **BR `INVESTABLE_1M`** | Crescimento | 127 | 1 | 29.75 | **+0.632** |
| **BR `INVESTABLE_1M`** | Qualidade | 126 | 2 | 27.68 | **+0.684** |
| **US `ALL_ELIGIBLE` & `INVESTABLE_1M`** (`N=422`, `Quar=72/494`) | Valuation | 408 | 14 | 29.16 | **+0.494** |
| **US `ALL_ELIGIBLE` & `INVESTABLE_1M`** | Rentabilidade | 418 | 4 | 29.11 | **+0.785** |
| **US `ALL_ELIGIBLE` & `INVESTABLE_1M`** | Crescimento | 422 | 0 | 29.15 | **+0.481** |
| **US `ALL_ELIGIBLE` & `INVESTABLE_1M`** | Qualidade | 422 | 0 | 29.15 | **+0.701** |

*Diagnóstico:* O `reRankPillarWithinClass` equalizou bem as dispersões (`std ~ 29.1–29.3`), eliminando o antigo viés mecânico de variância. Contudo, no US, **Rentabilidade ($\rho = +0.785$) e Qualidade ($\rho = +0.701$)** ainda correlacionam muito mais fortemente com a nota final do que **Valuation ($\rho = +0.494$)** e **Crescimento ($\rho = +0.481$)** devido ao trade-off natural *value vs. growth* dentro do S&P 500.

#### 2.2 Distribuição entre Classes (`NON_FINANCIAL`, `CYCLICAL`, `FINANCIAL`, `REIT`) e Quarentenas

- **BR (`ALL_ELIGIBLE`, `N=207`):** `NON_FINANCIAL`: `n=138, mean=48.2, std=19.89, max=94, top20=16`; `CYCLICAL`: `n=48, mean=46.9, std=16.18, max=83, top20=4`; `FINANCIAL`: `n=20, mean=50.0, std=18.37, max=72, top20=0` (`ITUB4` caiu para `score=53` pelo bug de `PENÚLTIMO` 2018); `REIT`: `n=1, mean=42.0, top20=0`. Em `INVESTABLE_1M` (`N=128`): `FINANCIAL` tem `1` no Top 20 (`BRBI11` `#18`, `score=69`).
- **US (`N=422`):** `NON_FINANCIAL`: `n=295, mean=49.0, std=17.85, max=92, top20=16`; `CYCLICAL`: `n=36, mean=48.8, std=14.62, max=77, top20=0`; `FINANCIAL`: `n=66, mean=50.0, std=16.93, max=79, top20=2` (`JPM` `#17`, `BLK` `#19`); `REIT`: `n=25, mean=50.0, std=22.94, max=86, top20=2` (`CCI` `#5`, `SPG` `#8`).
- **Quarentenas acumuladas BR (`2.274 / 3.833 = 59,3%`):** Principais causas em `Main`: `MISSING_PRICE` (`1.657` obs CVM sem histórico no Yahoo), `LOSS_IN_SERIES` (presente em ativos já quarentenados), `UNADJUSTED_SHARE_JUMP` (`965` — combinação de reorganizações/splits sem ajuste + erros de `PENÚLTIMO`), `MISSING_CASHFLOW_DATA` (`447`). **0** ativos `QUARANTINED` entraram na distribuição de percentis (`test_quarantine_leakage_zero_in_percentiles_and_portfolios` PASSED).

#### 2.3 Higiene do Top 20 (`2025-04-30`)

- **BR `INVESTABLE_1M` Top 20:** `QUARANTINED = 0`; **`WARNING = 11/20` (55%)**; **`CC < 0,60 = 6/20` (todos negativos: `LAVV3 -57,3%`, `VIVA3 -3,7%`, `CYRE3 -58,1%`, `MDNE3 -21,2%`, `MILS3 -19,1%`, `TTEN3 -5,6%`)**; **`CC = null = 1`** (`BRBI11`); `robustGrowth < 0 = 1` (`RECV3 -38,4%`); `DECELERATING_MOMENTUM = 1` (`GOAU4`); `category = Value Trap = 3` (`RECV3 #4`, `MDNE3 #12`, `MILS3 #19`). Em `ALL_ELIGIBLE`, `#2` (`AHEB3`, `score=92`) também é `Value Trap` com `WARNING (LOW_CASH_CONVERSION, LOSS_IN_SERIES)`.
- **US `INVESTABLE_1M` Top 20:** `QUARANTINED = 0`; **`WARNING = 7/20`**; `CC < 0,60 = 0`; `CC = null = 1` (`JPM`); `robustGrowth < 0 = 2` (`VST -30,2%`, `MRK -8,6%`); `VALUE_TRAP = 0`; `DECELERATING_MOMENTUM = 2` (`MO`, `JPM`); `NEGATIVE_OR_TINY_EQUITY = 4` (`BKNG`, `MO`, `DVA`, `FTNT`).

#### 2.4 Spot Check Manual a partir das Linhas Brutas no DuckDB (`2025-04-30`)

| Mercado | Ativo (Papel) | Motor (`engine-cli`) | Reconstrução Manual do DuckDB Bruto | Diagnóstico |
|---|---|---|---|---|
| **BR Top 1** | `TGMA3` (`score=94`) | `MCap=2,351B`, `EV/EBIT=6,20`, `ROIC=32,4%`, `FCF Yield=8,83%`, `CC3y=94,1%`, `g=12,8%` | `65.937.772 × R$35,66 = R$2,351B`; `EV = 2,351B + 177,1M - 241,3M = 2,287B`; `2,287B / 368,7M = 6,203`; `FCF_24 = 258,7M - 56,8M = 201,9M` (`201,9/2287 = 8,83%`). | **OK** (Cálculos conferem; porém `Q2/Q3` 2024 estão `ocf=None`, usando FY24). |
| **BR Top 2 (ALL)** | `AHEB3` (`score=92`, `Value Trap`) | `MCap=384,3M`, `EV/EBIT=2,04`, `ROIC=134,6%`, `CC3y=24,9%`, `g=53,8%` | `8.541.000 × R$45,00 = R$384,3M`; `EV = 384,3M + 4,36M - 91,09M = 297,6M`; `297,6M / 145,7M = 2,042`; `FCF_24 = 34,68M - 0,26M = 34,4M / 150,2M LL = 22,9%` (média 3a `24,9%`). | **Numericamente exato**, mas ranking falha ao dar `score=92` (#2) para `Value Trap` com `vol=R$2.980/dia` e `cc=24,9%`. |
| **BR Top 3 (ALL)** | `DEXP4` (`score=86`) | `MCap=846,5M`, `EV/EBIT=3,11`, `ROIC=22,8%`, `CC3y=76,1%`, `g=46,2%` | `Q3'24 shares=108.949.278 × R$7,77 = R$846,5M`; `EV = 846,5M + 264,4M - 391,8M = 719,1M`; `ttmEbit (Q4'23+9M'24) = 231,3M`; `719,1/231,3 = 3,109`. | **OK** (Numericamente consistente). |
| **BR Queda 1** | `ITUB4` (`score=53`, `#91`) | `MCap=381,5B`, `ROE=19,5%`, `g=-48,2%`, `v6=83` | `FY2018` (`filing=2020-02-10` via `PENÚLTIMO`) tem `pe=9.767.451` vs `FY2019..24 ~ 9,75–9,87B`; `EPS_2018 = R$ 2.550/ação` -> regressão 7a gera `-48,2%/ano`. | **ARTEFATO (`PENÚLTIMO` Achado #4)**. |
| **BR Queda 2** | `WEGE3` (`score=70`, `#28`) | `MCap=187,3B`, `EV/EBIT=23,14`, `ROIC=37,9%`, `FCF Yield=2,91%`, `g=31,4%` | `ttmEbit = Q2'24+Q3'24+Q4'24+Q1'25 = 8,031B` (`EV/EBIT=23,14` exato). Porém `Q2/Q3'24 ocf=None`, então `AdjFCF` caiu em `FY24 = 5,402B` (`5,402/185,82 = 2,91%`) ignorando queda de `-1,31B` no 1ºT/25. | **ARTEFATO DFC Q2/Q3 (Achado #1)**. |
| **US Top 1** | `FIX` (`score=92`) | `MCap=14,04B`, `EV/EBIT=16,89`, `ROIC=43,4%`, `CC3y=133,7%`, `g=30,3%` | `Q2'24..Q1'25` `rev=7,322B`, `ebit=823,0M`; `EV = 14.036,7M + 67,8M - 204,8M = 13.899,8M`; `13.899,8 / 823,0 = 16,889`. | **OK** (Cálculos exatos). |
| **US Top 2** | `LRCX` (`score=89`) | `MCap=91,95B`, `EV/EBIT=17,07`, `ROIC=61,5%`, `CC3y=83,6%`, `g=19,7%` | Split `10:1` (`2024-10-03`); TTM `Q1'24..Q1'25` `ebit=5,286B`, `EV=90,23B`, `EV/EBIT=17,07`. | **OK** (Note: `Q 2024-03-31` teve `pe=130,7M` vs `dil=1,315B`, mas escapou de quarentena por ser anterior a `latestAnnEnd = 2024-06-30`). |
| **US Top 3** | `AOS` (`score=86`) | `MCap=9,80B`, `EV/EBIT=12,22`, `ROIC=33,2%`, `CC3y=116,9%`, `g=5,8%` | `ttmEbit=809,6M` (Q1'25+Q4'24..Q2'24), `EV=9.896,3M`, `9896,3/809,6 = 12,224`. | **OK**. |
| **US Queda 1** | `NVDA` (`score=0`, `QUAR`) | `UNADJUSTED_SHARE_JUMP`, `pegy=1,04`, `ROIC=111,1%` | `FY2023` mistura `pe=2,466B` (`2023-02-24`) com `dil=25,07B` (`2025-02-26`), `basisRatio = 10,17 >= 1,35`. | **ARTEFATO PARSER SEC (Achado #2a)**. |
| **US Queda 2** | `O` (`score=0`, `QUAR`) | `UNADJUSTED_SHARE_JUMP`, `DECELERATING_MOMENTUM` | Aquisição da VEREIT em 2021 (`pe/dil = 1,425 >= 1,35` + `+64%` ações); e `FY24 EBIT = PretaxIncome = 933,9M` vs `1,659B` em 2023 (`-43,7%`). | **ARTEFATO GATE/EBIT SEC (Achado #2d)**. |

---

### Bloco 3 — Auditoria Hostil do Backtest PIT (`backtest/report.md` após `d35c29e`)

1. **Paridade do Motor & Integridade PIT:** Confirmado que `simulator.py` invoca diretamente `backtest/bin/engine-cli.jar` (1.501 entradas idênticas ao CI do `HEAD`, tempo real reproduzido `20,12 s` / motor Kotlin `3.128 ms`), e **0** linhas violam `filing_date <= rebalance_date`, `trade_date <= rebalance_date` ou `split_date <= rebalance_date` (salvo contaminação indireta de datas comparativas `PENÚLTIMO` BR descrita no Achado #4). Todos os números de `backtest/report.md` batem com a execução independente de `simulator.run_full_simulation()`.
2. **Auditoria de Survivorship Bias (Limitações Documentadas vs. Méritos):**
   - **US (`sp500_universe.json`):** Composição atual do S&P 500 projetada retroativamente (apenas `0–2` emissores sem preço por ano). Isso gera viés de sobrevivência estrutural em retornos absolutos contra `^GSPC` e infla artificialmente o Q1 (empresas que passaram por estresse agudo e se recuperaram o suficiente para continuar no S&P 500 em 2025, como `LITE +1428%`, `CVNA +1107%`, `CIEN +686%`, `VRT +536%`).
   - **BR (`cad_cia_aberta` + `fca`):** Inclui empresas canceladas/deslistadas nos balanços (`323–401`/ano), das quais `126–162`/ano não têm série de preço no Yahoo Finance e apenas `2` somem durante os 12m (porque o Yahoo apaga a série inteira pós-deslistagem). Positivamente, **`v_operational_blowups` audita todas as empresas com balanço T+1 independentemente de terem preço** (`102–144` obs/ano BR sem preço e `24–49` blowups/ano sem preço computados).
3. **Veredito Quantitativo sobre Monotonicidade, Holdout, Outliers, Platô e Blowups:**
   - **BR (`ALL 2016–2025` e `HOLDOUT 2021–2025`):**
     - `IC 12m` subiu (`0,107, t=3,73, p=0,005` no total; `0,170, p=0,004` no holdout vs `0,145` no v6) e o CAGR 10a (`17,4%`) superou v6 (`15,5%`), Equal-Weight (`15,6%`) e `^BVSP` (`13,8%`), inclusive **sem os Top 3 vencedores** (`17,9%` CAGR vs `15,5%` v6) e formando **platô estável** em 7a (`17,1% / 17,4% / 17,6%` para Top 10/20/30).
     - **Porém**, os quintis não são monotonicamente crescentes (`Q1=8,2%, Q2=28,6%, Q3=12,7%, Q4=19,1%, Q5=18,9%`), no **Holdout 2021–2025 o v7 perdeu em CAGR para o v6 (`10,0%` vs `10,4%`, pior ano `-11,3%` vs `-4,9%`)**, e a **Taxa de Blowup T+1 piorou para `24,1%` vs `20,8%` no v6** (`+3,3 p.p.`, puxada por `TEND3`, `ALLD3`, `AZEV4`, `LJQQ3` sem bloqueio de `LOW_CASH_CONVERSION` / `VALUE_TRAP`).
   - **US (`ALL 2016–2025` e `HOLDOUT 2021–2025`):**
     - **Falhou na separação monotônica e no alfa líquido:** `Q1 = 25,0% > Q5 = 20,3%` (`spread -4,7%` em 12m; `-11,4%` em 24m), no Holdout `Q1 = 23,1% > Q5 = 19,0%` (`-4,1%` 12m; `-17,0%` 24m), IC `0,014 (p=0,525)`, e `Top 20 v7 ex-top-3 (17,8%)` perde tanto do `Equal-Weight (18,8%)` quanto do `Top 20 v6 ex-top-3 (20,3%)` — embora corte o *Blowup T+1* quase pela metade (`23,7%` vs `42,0%` no v6) e reduza o drawdown >30% (`3,0%` vs `5,0%`). No grid de platô US, Top 10 oscila entre `17,2%` (4a) e `22,4%` (5a) vs `18,1%` (7a).

---

## 3. Testes de Reprodução (`test_auditor_findings.py` / `AuditorFindingsTest.kt`) e Saídas Reais

### 3.1 Novos Testes Adicionados na Rodada 3
- **`backtest/test_auditor_findings.py`:**
  - `test_audit3_01_cbav3_1000x_share_regression_bypassed_by_eps_ratio_check` (**FALHOU**, reproduz Achado #3: `CBAV3 shares=651,073, eq_per_share=R$5,812.5, P/S=0.000313`).
  - `test_audit3_02_br_q2_q3_operating_cashflow_and_capex_wiped_to_null` (**FALHOU**, reproduz Achado #1: `WEGE3` Q2/Q3 `None`, universo `2024-06-30` OCF=`4/375`, CapEx=`3/375`).
  - `test_audit3_03_us_bluechips_quarantined_and_diluted_ytd_corrupted` (**FALHOU**, reproduz Achado #2: `NVDA`, `AVGO`, `ANET`, `O`, `MCD` quarentenados + `68` linhas com `dil < 100k`).
  - `test_audit3_04_itub4_2018_penultimo_corruption_and_br_comparative_lag` (**FALHOU**, reproduz Achado #4: `ITUB4 robustGrowth=-0.4817`, `5380` anuais BR com lag > 365d).
  - `test_audit3_05_value_traps_and_negative_cash_conversion_enter_br_top20` (**FALHOU**, reproduz Achado #6: `6` ativos no Top 20 BR Investível com `CC3y < 0`, entre `-58,1%` e `-3,7%`).
- **`app/src/test/java/com/lynchscreener/AuditorFindingsTest.kt`:**
  - `audit3_01_cvmStreamParser_itrQ2Q3DecumulatedDfcMustNotBeOverwrittenByIsolatedDreNulls`
  - `audit3_02_cvmStreamParser_cbav3ThousandSharesMustNotBypassPerSharePlausibilityCheck`
  - `audit3_03_secEdgarStreamParser_mustNotSubtractYtdDilutedSharesOrMixSplitVintages`
  - `audit3_04_crossSectionalScorerAndQualityGate_reitRationalesAndEquityCheck`

### 3.2 Saída Real do CI (`testDebugUnitTest` no `HEAD`)
- Workflow `Build APK` Run `46491168163` (`d35c29eb394ae0f3a0d23d7b5a75b457d9c50416`, `conclusion: success`, reusing test cache de `46488730363` `76bcaca`):
  - `Test Summary`: **`150 tests, 0 failures, 0 ignored, 1.916s (100% successful)`**
  - `AuditorFindingsTest`: **`12 tests, 0 failures`** (`finding01..08`, `audit2_01..04`)
  - `CvmStreamParserTest`: **`3 tests, 0 failures`**
  - `SecEdgarStreamParserTest`: **`4 tests, 0 failures`** (`STREAM_BENCHMARK_SEC: streamed=5.94 MB in 103.2 ms, retainedHeapDelta=0.02 MB, periods=1`)
  - `:engine-cli:fatJar` + `assembleRelease`: **`success`**

### 3.3 Saída Real Completa do `pytest` (`.\backtest\.venv\Scripts\pytest.exe backtest -v`)

```text
============================= test session starts =============================
platform win32 -- Python 3.14.4, pytest-9.2.0, pluggy-1.7.0 -- C:\Users\jussa\Documents\acoes_seletor\backtest\.venv\Scripts\python.exe
cachedir: .pytest_cache
rootdir: C:\Users\jussa\Documents\acoes_seletor
collecting ... collected 22 items

backtest/test_auditor_findings.py::test_finding_01_robust_growth_corrupted_when_early_years_lack_shares PASSED [  4%]
backtest/test_auditor_findings.py::test_finding_02_period_end_shares_1000x_mismatch_bypasses_quarantine PASSED [  9%]
backtest/test_auditor_findings.py::test_finding_03_post_split_filing_double_adjusted_falsely_quarantines_wmt PASSED [ 13%]
backtest/test_auditor_findings.py::test_finding_04_reverse_split_2_to_1_and_recent_quarterly_split_bypass_gate PASSED [ 18%]
backtest/test_auditor_findings.py::test_finding_05_cvm_composicao_capital_1000x_scale_corruption_in_duckdb FAILED [ 22%]
backtest/test_auditor_findings.py::test_finding_06_engine_1000_assets_latency_exceeds_20ms_budget FAILED [ 27%]
backtest/test_auditor_findings.py::test_finding_07_zero_financial_companies_in_top20_both_markets FAILED [ 31%]
backtest/test_auditor_findings.py::test_finding_08_backtest_pit_db_lacks_restatement_history_and_b3_pre2020_shares PASSED [ 36%]
backtest/test_auditor_findings.py::test_audit2_01_cvm_zero_controllers_ni_overwrites_real_consolidated_profit PASSED [ 40%]
backtest/test_auditor_findings.py::test_audit2_02_ancient_share_jump_falsely_quarantines_clean_blue_chip_itub4 PASSED [ 45%]
backtest/test_auditor_findings.py::test_audit2_03_sec_missing_ebit_fallback_zeros_profitability_for_22pct_sp500 PASSED [ 50%]
backtest/test_auditor_findings.py::test_audit2_04_cvm_capex_regex_misses_blue_chips_capping_wege3_and_petr4 PASSED [ 54%]
backtest/test_auditor_findings.py::test_audit2_05_reits_misclassified_as_non_financial_and_scored_on_ev_roic PASSED [ 59%]
backtest/test_auditor_findings.py::test_audit2_06_br_and_us_quarterly_lack_restatement_history_in_pit_db PASSED [ 63%]
backtest/test_auditor_findings.py::test_audit3_01_cbav3_1000x_share_regression_bypassed_by_eps_ratio_check FAILED [ 68%]
backtest/test_auditor_findings.py::test_audit3_02_br_q2_q3_operating_cashflow_and_capex_wiped_to_null FAILED [ 72%]
backtest/test_auditor_findings.py::test_audit3_03_us_bluechips_quarantined_and_diluted_ytd_corrupted FAILED [ 77%]
backtest/test_auditor_findings.py::test_audit3_04_itub4_2018_penultimo_corruption_and_br_comparative_lag FAILED [ 81%]
backtest/test_auditor_findings.py::test_audit3_05_value_traps_and_negative_cash_conversion_enter_br_top20 FAILED [ 86%]
backtest/tests/test_backtest_adversarial.py::test_look_ahead_trap_filing_date_plus_one_day PASSED [ 90%]
backtest/tests/test_backtest_adversarial.py::test_quarantine_leakage_zero_in_percentiles_and_portfolios PASSED [ 95%]
backtest/tests/test_backtest_adversarial.py::test_total_return_integrity_on_real_split_and_dividend_stocks PASSED [100%]

================================== FAILURES ===================================
FAILED backtest/test_auditor_findings.py::test_finding_05_cvm_composicao_capital_1000x_scale_corruption_in_duckdb
  -> AssertionError: Found 10 B3 issuers on 2025-04-30 with MarketCap/Revenue < 0.05 (9/10 microcaps/RJ reais; 1/10 regressão CBAV3)
FAILED backtest/test_auditor_findings.py::test_finding_06_engine_1000_assets_latency_exceeds_20ms_budget
  -> AssertionError: 1,000-asset warm median latency is 23.25 ms (runs=[22.2848, 23.0949, 23.2522, 27.1575, 28.6715]), exceeding the < 20 ms SLA!
FAILED backtest/test_auditor_findings.py::test_finding_07_zero_financial_companies_in_top20_both_markets
  -> AssertionError: FINANCIAL asset class has ZERO representation in Top 20: {'BR': 0, 'US': 2}
FAILED backtest/test_auditor_findings.py::test_audit3_01_cbav3_1000x_share_regression_bypassed_by_eps_ratio_check
  -> AssertionError: CBAV3 shares corrupted 1000x in 2024 DFP: shares=651,073, eq_per_share=R$5,812.5, mcap=R$2,558,717, P/S=0.000313!
FAILED backtest/test_auditor_findings.py::test_audit3_02_br_q2_q3_operating_cashflow_and_capex_wiped_to_null
  -> AssertionError: WEGE3 2024 Q2/Q3 OCF & CapEx wiped to NULL: [('2024-06-30', None, None), ('2024-09-30', None, None)] (universe 2024-06-30 non-null OCF=4/375, CapEx=3/375)
FAILED backtest/test_auditor_findings.py::test_audit3_03_us_bluechips_quarantined_and_diluted_ytd_corrupted
  -> AssertionError: US SEC parser/gate defects: falsely_quarantined={'NVDA': ['UNADJUSTED_SHARE_JUMP', 'NEGATIVE_OR_TINY_EQUITY'], 'AVGO': ['UNADJUSTED_SHARE_JUMP', 'DECELERATING_MOMENTUM'], 'ANET': ['UNADJUSTED_SHARE_JUMP', 'MISSING_DEBT_DATA'], 'O': ['UNADJUSTED_SHARE_JUMP', 'DECELERATING_MOMENTUM'], 'MCD': ['UNADJUSTED_SHARE_JUMP', 'NEGATIVE_OR_TINY_EQUITY']}, corrupted tiny diluted_shares rows=68
FAILED backtest/test_auditor_findings.py::test_audit3_04_itub4_2018_penultimo_corruption_and_br_comparative_lag
  -> AssertionError: ITUB4 7y growth corrupted by PENÚLTIMO 2018 9.77M share glitch: robustGrowth=-0.4816795018943346, BR annual rows with filing lag > 365d = 5380
FAILED backtest/test_auditor_findings.py::test_audit3_05_value_traps_and_negative_cash_conversion_enter_br_top20
  -> AssertionError: BR Investable Top 20 contains 6 negative cash-conversion picks: [('LAVV3', 85, -0.573), ('VIVA3', 76, -0.037), ('CYRE3', 73, -0.581), ('MDNE3', 73, -0.212), ('MILS3', 69, -0.191), ('TTEN3', 69, -0.056)]
=================== 8 failed, 14 passed in 66.01s (0:01:06) ===================
```

---

## 4. Veredito Final: **`REPROVADO`**

O repositório avançou substancialmente nas correções de streaming, remoção do fallback de EBIT ausente no SEC, classificação de `REIT` e re-ranqueamento por classe (`std ~ 29` em todos os pilares), **porém não atende os critérios de aprovação** pelos **3 achados CRÍTICOS** e **5 achados ALTOS** ainda abertos (incluindo duas regressões diretas de `76bcaca`/`d35c29e` em `CBAV3` e `ITUB4`, perda de ~99% do FCO/CapEx de 2ºT/3ºT na B3, falsas quarentenas de `NVDA`/`AVGO`/`ANET`/`O`/`MCD` nos EUA, e ausência de superioridade monotônica do motor v7 sobre o v6 no S&P 500 e na taxa de blowups T+1 da B3).

### As 3 Correções de Maior Impacto a Priorizar

1. **Corrigir os parsers CVM (`CvmStreamParser.kt` + `ingest.py`):**
   - **(a)** Impedir que a DRE isolada do 2ºT/3ºT (`ocf=null`) sobrescreva `decumulatedDfc` / `dec_dfc` com `(null, null, null)` (restaurando ~99% dos fluxos trimestrais de caixa/CapEx na B3 e impedindo mistura temporal em `TtmReconstructor`).
   - **(b)** Corrigir `normalizeCvmShares` para jamais aceitar `ratio in 0.5..2.0` quando `eqPerShare > 500 || revPerShare > 1000` (eliminando o bug `1000x` em `CBAV3`).
   - **(c)** Remover a sobreposição destrutiva de `PENÚLTIMO` DFP sobre anos já arquivados em DFP `ÚLTIMO` e impedir emparelhamento de `PENÚLTIMO` com `DRE 3.99` inconsistente (restaurando `ITUB4` FY2018 e eliminando o lag artificial >365d).
2. **Corrigir o parser SEC EDGAR e o portão de ações (`SecEdgarStreamParser.kt` + `ingest.py` + `DataQualityGate.kt` / `FundamentalMetricsCalculator.kt`):**
   - Alinhar `periodEndShares` e `dilutedShares` pela mesma data de arquivamento (*filing vintage*) em vez de misturar colunas comparativas pós-split (`2025`) com instantâneos pré-split (`2023`), remover subtração YTD de `WeightedAverageNumberOfDilutedSharesOutstanding` e normalizar tags reportadas em milhões (`MCD`), liberando `NVDA`, `AVGO`, `ANET`, `O`, `MCD` da falsa quarentena.
3. **Blindar o Ranking Contra *Value Traps* e Fluxo de Caixa Negativo (`CrossSectionalScorer.kt`):**
   - Introduzir teto de pontuação / penalização objetiva para `cashConversion3y < 0.40` (ou `< 0`) e `category == VALUE_TRAP`, e exigir `robustGrowth > 0` para que `growthPercentile` atinja o quartil superior (impedindo `AZEV4` com `-60%` de crescimento de pegar percentil `85,6`), atacando diretamente a piora do *Blowup T+1* na B3 (`24,1%` vs `20,8%`) e corrigindo os textos/checagens de `REIT` (`ROE`, `Payout`, `MISSING_EQUITY`).
