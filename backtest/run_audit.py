"""Single deterministic CLI entrypoint for the Lynch Screener PIT Falsification Audit.

Usage:
    python backtest/run_audit.py

Runs the full 10-year simulation (B3 + S&P 500, Diagnostic 2016–2020 vs. Locked Holdout
2021–2025, Baseline v6 vs. Candidate v7, Outlier Removal, Plateau Sensitivity, Operational
Blowup Rate, and Survivorship Bias Audit) directly against `backtest/lynch_pit.duckdb`
and the compiled Kotlin `:engine-cli` JAR, then writes `backtest/report.md`.
"""

from __future__ import annotations

from pathlib import Path
from typing import Any

from simulator import MARKETS, run_full_simulation

REPORT_PATH = Path(__file__).resolve().parent / "report.md"


def _pct(v: float | None, signed: bool = False) -> str:
    if v is None:
        return "n/d"
    return f"{v:+.1%}" if signed else f"{v:.1%}"


def _num(v: float | None, dec: int = 3) -> str:
    if v is None:
        return "n/d"
    return f"{v:.{dec}f}"


def _is_monotonic(buckets: dict[int, float | None]) -> str:
    vals = [buckets[k] for k in sorted(buckets) if buckets[k] is not None]
    if len(vals) < 3:
        return "n/d"
    diffs = [vals[i + 1] - vals[i] for i in range(len(vals) - 1)]
    strict = all(d > 0 for d in diffs)
    if strict:
        return "SIM (estrita)"
    pos_steps = sum(1 for d in diffs if d > 0)
    spread = vals[-1] - vals[0]
    if spread > 0 and pos_steps >= len(diffs) - 1:
        return f"PARCIAL ({pos_steps}/{len(diffs)} degraus +, spread {_pct(spread, True)})"
    return f"NÃO ({pos_steps}/{len(diffs)} degraus +, spread {_pct(spread, True)})"


def render_report(analysis: dict[str, Any]) -> str:
    t = analysis["timing"]
    lines: list[str] = []

    lines.append("# Auditoria de Falsificação Point-in-Time — Lynch Screener (v7 vs. Baseline v6)")
    lines.append("")
    lines.append("## 0. Protocolo Experimental e Tempo de Execução")
    lines.append("")
    lines.append("- **Motor executado:** Bytecode Kotlin de produção (`:engine` + `:engine-cli` JVM 8), **zero reimplementação de fórmulas em Python**.")
    lines.append("- **Disciplina Point-in-Time:** Todos os períodos contábeis filtrados exclusivamente por `filing_date <= rebalance_date` (`DT_RECEB` real da CVM e `filed` original da SEC EDGAR). Nenhum filtro por `period_end`. Preços históricos reconstruídos na base *as-traded* da data de corte (`close * prod(future_splits)`) e retornos calculados exclusivamente em *Total Return* (`adj_close`, incluindo dividendos e splits).")
    lines.append("- **Protocolo anti-overfitting:** Janela **Diagnóstico (`2016–2020`)** separada da janela **Holdout Travado (`2021–2025`)**; parâmetros idênticos entre **B3** e **S&P 500**; filtro de investibilidade simétrico (liquidez financeira média 60d PIT `>= 1M/dia` na moeda local aplicado igualmente ao v6 e v7); *shrinkage* bayesiano (`w = 0,5` para percentil neutro 50) em métricas ausentes e teto `60` para dados contábeis incompletos (`MISSING_CASHFLOW_DATA`, `MISSING_DEBT_DATA` ou cobertura `< 70%`).")
    lines.append(
        f"- **Desempenho da simulação (10 anos, B3 + S&P 500 + Grid de Platô):** "
        f"**`{t['total_sec']:.2f} s`** total "
        f"(DuckDB load: `{t['duckdb_load_sec']:.2f} s` | JVM batch + JSON: `{t['jvm_batch_sec']:.2f} s` | "
        f"Motor Kotlin puro somado em todas as 80 execuções: `{t['kotlin_pure_engine_ms']:.1f} ms`)."
    )
    lines.append("")

    # Executive Falsification Verdict Box
    lines.append("## Resumo Executivo de Falsificação (Sem Otimismo Artificial)")
    lines.append("")
    lines.append("| Mercado | Janela | IC 12m v6 | IC 12m v7 | Top 20 v6 (CAGR) | Top 20 v7 (CAGR) | Benchmark (CAGR) | Blowup T+1 v6 | Blowup T+1 v7 |")
    lines.append("|---|---|---:|---:|---:|---:|---:|---:|---:|")
    for mkt in MARKETS:
        m = analysis["markets"][mkt]
        for w_label, pretty_w in [
            ("DIAGNOSTIC_2016_2020", "Diagnóstico 16–20"),
            ("HOLDOUT_2021_2025", "Holdout 21–25"),
            ("ALL_2016_2025", "Total 16–25"),
        ]:
            w = m["windows"][w_label]
            lines.append(
                f"| **{mkt}** | {pretty_w} | {_num(w['ic_12m_v6']['mean_ic'])} | **{_num(w['ic_12m_v7']['mean_ic'])}** | "
                f"{_pct(w['top20_v6']['cagr'])} | **{_pct(w['top20_v7']['cagr'])}** | "
                f"{_pct(w['benchmark']['cagr'])} | {_pct(w['top20_v6']['blowup_rate'])} | **{_pct(w['top20_v7']['blowup_rate'])}** |"
            )
    lines.append("")

    # Section 1: Quintile / Decile Ladder + Spearman IC
    lines.append("---")
    lines.append("## 1. Escada de Quintis (Q1–Q5), Decis (D1–D10) e Spearman IC (12m e 24m)")
    lines.append("")
    lines.append("> **Simetria de pool (`v7 ∩ v6`):** Quintis, decis e Spearman IC comparativos avaliam **Baseline v6** e **Candidato v7** sobre exatamente o **mesmo pool simétrico** (ativos não-quarentenados, investíveis `>= 1M/dia` e com `score_v6 > 0`), eliminando a distorção em que empresas deficitárias (`score_v6 == 0`) eram excluídas do v6 mas concentradas no Q1 do v7 (`LOSS_CAP <= 35`). A coorte deficitária/excluída do v6 é auditada separadamente abaixo, e a seleção real do Top 20 v7 continua rodando sobre o pool elegível completo.")
    lines.append("")
    for mkt in MARKETS:
        m = analysis["markets"][mkt]
        lines.append(f"### Mercado: {mkt} (Benchmark: `{m['benchmark_symbol']}`)")
        lines.append("")
        for w_label, pretty_w in [
            ("DIAGNOSTIC_2016_2020", "Diagnóstico (2016–2020)"),
            ("HOLDOUT_2021_2025", "Holdout Travado (2021–2025)"),
            ("ALL_2016_2025", "Consolidado (2016–2025)"),
        ]:
            w = m["windows"][w_label]
            q7_12 = w["quintiles_12m_v7"]
            q6_12 = w["quintiles_12m_v6"]
            q7_24 = w["quintiles_24m_v7"]
            q6_24 = w["quintiles_24m_v6"]
            ic7_12 = w["ic_12m_v7"]
            ic6_12 = w["ic_12m_v6"]
            ic7_24 = w["ic_24m_v7"]
            ic6_24 = w["ic_24m_v6"]
            lc = w["loss_cap_audit"]

            lines.append(f"#### {mkt} — {pretty_w} (pool simétrico `n={w['sym_pool_n']}` | pool elegível completo `n={w['full_pool_n']}`)")
            lines.append("")
            lines.append("| Motor / Horizonte | Q1 (Pior) | Q2 | Q3 | Q4 | Q5 (Melhor) | Spread Q5−Q1 | Monotonicidade | IC Médio | % Anos IC>0 | p-valor IC |")
            lines.append("|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---:|")
            for lbl, qd, icd in [
                ("Baseline v6 (12m, simétrico)", q6_12, ic6_12),
                ("**Candidato v7 (12m, simétrico)**", q7_12, ic7_12),
                ("Candidato v7 (12m, pool completo c/ deficitárias)", w["quintiles_12m_v7_full_pool"], w["ic_12m_v7_full_pool"]),
                ("Baseline v6 (24m, simétrico)", q6_24, ic6_24),
                ("**Candidato v7 (24m, simétrico)**", q7_24, ic7_24),
            ]:
                sp = (qd[5] - qd[1]) if (qd[5] is not None and qd[1] is not None) else None
                lines.append(
                    f"| {lbl} | {_pct(qd[1])} | {_pct(qd[2])} | {_pct(qd[3])} | {_pct(qd[4])} | {_pct(qd[5])} | "
                    f"{_pct(sp, True)} | {_is_monotonic(qd)} | {_num(icd['mean_ic'])} | "
                    f"{_pct(icd['pos_pct'])} | {_num(icd['p_val'])} |"
                )
            lines.append(
                f"- *Auditoria `LOSS_CAP` / excluídas do v6 (`score_v6 == 0`):* `n = {lc['n_obs']}` obs "
                f"(média 12m: `{_pct(lc['mean_12m'])}`, Blowup T+1: `{_pct(lc['blowup_rate'])}` em `n={lc['blowup_n']}`)."
            )
            lines.append("")

        # Decile ladder on full decade (12m)
        w_all = m["windows"]["ALL_2016_2025"]
        d6 = w_all["deciles_12m_v6"]
        d7 = w_all["deciles_12m_v7"]
        lines.append(f"**Decis 12m ({mkt}, 2016–2025):**")
        lines.append("")
        lines.append("| Motor | D1 | D2 | D3 | D4 | D5 | D6 | D7 | D8 | D9 | D10 | Spread D10−D1 |")
        lines.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for lbl, dd in [("Baseline v6", d6), ("**Candidato v7**", d7)]:
            sp = (dd[10] - dd[1]) if (dd[10] is not None and dd[1] is not None) else None
            row_vals = " | ".join(_pct(dd[k]) for k in range(1, 11))
            lines.append(f"| {lbl} | {row_vals} | {_pct(sp, True)} |")
        lines.append("")

    # Section 2: Outlier Removal Test
    lines.append("---")
    lines.append("## 2. Teste de Remoção de Outliers (Excluindo os 3 Maiores Vencedores da Década)")
    lines.append("")
    for mkt in MARKETS:
        m = analysis["markets"][mkt]
        w = m["windows"]["ALL_2016_2025"]
        winners_str = ", ".join(f"`{tk}` ({_pct(ret, True)} em {yrs}a)" for tk, ret, yrs in m["top3_decade_winners"])
        lines.append(f"### {mkt} — Top 3 vencedores removidos: {winners_str}")
        lines.append("")
        lines.append("| Carteira (2016–2025) | CAGR | Retorno Acumulado | Média Anual | Pior Ano |")
        lines.append("|---|---:|---:|---:|---:|")
        for lbl, p in [
            ("Baseline v6 Top 20 (completo)", w["top20_v6"]),
            ("Baseline v6 Top 20 (sem Top 3 outliers)", w["top20_v6_ex_top3"]),
            ("**Candidato v7 Top 20 (completo)**", w["top20_v7"]),
            ("**Candidato v7 Top 20 (sem Top 3 outliers)**", w["top20_v7_ex_top3"]),
            ("Universo Equal-Weight (pool simétrico v6∩v7)", w["universe_ew_sym"]),
            ("Universo Equal-Weight (todos elegíveis v7)", w["universe_ew"]),
            (f"Benchmark (`{m['benchmark_symbol']}`)", w["benchmark"]),
        ]:
            lines.append(
                f"| {lbl} | {_pct(p.get('cagr'))} | {_pct(p.get('cum_return'))} | "
                f"{_pct(p.get('mean_annual'))} | {_pct(p.get('worst_year'))} |"
            )
        lines.append("")

    # Section 3: Plateau Sensitivity Test
    lines.append("---")
    lines.append("## 3. Teste de Platô (Sensibilidade a Top N ∈ {10, 20, 30} e Janela de Crescimento ∈ {4, 5, 6, 7} anos)")
    lines.append("")
    lines.append("> Critério de robustez: um motor genuíno exibe um **platô estável** entre vizinhos de `Top N` e janela de crescimento; quedas abruptas em parâmetros adjacentes indicam fragilidade/overfitting.")
    lines.append("")
    for mkt in MARKETS:
        m = analysis["markets"][mkt]
        lines.append(f"### {mkt} — Matriz de Sensibilidade (Candidato v7)")
        lines.append("")
        lines.append("| Janela Cresc. | Top N | CAGR (16–25) | Média 12m (16–25) | CAGR Holdout (21–25) | IC 12m | Blowup T+1 |")
        lines.append("|---:|---:|---:|---:|---:|---:|---:|")
        for r in m["plateau"]:
            lines.append(
                f"| {r['growth_window']} anos | Top {r['top_n']} | {_pct(r['cagr_all'])} | "
                f"{_pct(r['mean_12m_all'])} | {_pct(r['cagr_holdout'])} | "
                f"{_num(r['ic_12m'])} | {_pct(r['blowup_rate'])} |"
            )
        lines.append("")

    # Section 4: Value Trap / Operational Blowup Rate
    lines.append("---")
    lines.append("## 4. Taxa de Value Trap e Blowup Operacional (Queda de EBIT ou Lucro > 30% em T+1)")
    lines.append("")
    lines.append("> Calculada **diretamente nos balanços contábeis do ano T+1** (CVM DFP / SEC 10-K), de modo que empresas que fecharam capital ou ficaram sem preço na série ainda são auditadas se reportaram o exercício seguinte.")
    lines.append("")
    lines.append("| Mercado | Janela | Universo Base (Blowup T+1) | Baseline v6 Top 20 (Blowup T+1) | **Candidato v7 Top 20 (Blowup T+1)** | Redução (v7 − v6) | Drawdown >30% (12m) v6 | **Drawdown >30% (12m) v7** |")
    lines.append("|---|---|---:|---:|---:|---:|---:|---:|")
    for mkt in MARKETS:
        m = analysis["markets"][mkt]
        for w_label, pretty_w in [
            ("DIAGNOSTIC_2016_2020", "Diagnóstico 16–20"),
            ("HOLDOUT_2021_2025", "Holdout 21–25"),
            ("ALL_2016_2025", "Total 16–25"),
        ]:
            w = m["windows"][w_label]
            b_u = w["universe_ew"]["blowup_rate"]
            b_6 = w["top20_v6"]["blowup_rate"]
            b_7 = w["top20_v7"]["blowup_rate"]
            delta = (b_7 - b_6) if (b_7 is not None and b_6 is not None) else None
            lines.append(
                f"| **{mkt}** | {pretty_w} | {_pct(b_u)} (n={w['universe_ew']['blowup_n']}) | "
                f"{_pct(b_6)} (n={w['top20_v6']['blowup_n']}) | **{_pct(b_7)}** (n={w['top20_v7']['blowup_n']}) | "
                f"{_pct(delta, True)} | {_pct(w['top20_v6']['dd30_rate'])} | **{_pct(w['top20_v7']['dd30_rate'])}** |"
            )
    lines.append("")

    # Section 5: Failure Report, Worst 5 Picks, and Radical Survivorship Bias Transparency
    lines.append("---")
    lines.append("## 5. Relatório de Falhas, Piores Escolhas e Lacunas de Viés de Sobrevivência")
    lines.append("")

    for mkt in MARKETS:
        m = analysis["markets"][mkt]
        lines.append(f"### 5.1 Anos em que o Candidato v7 PERDEU para o Baseline v6 ({mkt})")
        lines.append("")
        losses = m["loss_years_v7_vs_v6"]
        if not losses:
            lines.append(f"- Nenhum ano com derrota de v7 frente a v6 em {mkt}.")
        else:
            lines.append("| Data Rebalanceamento | Janela | Top 20 v7 (12m) | Top 20 v6 (12m) | Spread (v7 − v6) | Benchmark |")
            lines.append("|---|---|---:|---:|---:|---:|")
            for row in losses:
                lines.append(
                    f"| `{row['rebalance_date']}` | {row['window']} | {_pct(row['v7_ret'])} | "
                    f"{_pct(row['v6_ret'])} | {_pct(row['spread_v7_minus_v6'], True)} | {_pct(row['bm_ret'])} |"
                )
        lines.append("")

        lines.append(f"### 5.2 As 5 Piores Empresas Colocadas no Top 20 pelo Candidato v7 ({mkt})")
        lines.append("")
        lines.append("| Data | Ticker | Classe | Score v7 | Categoria | EV/EBIT | ROIC | FCF/L 3a | Ret. 12m | Δ EBIT T+1 | Δ LL T+1 | Diagnóstico da Falha |")
        lines.append("|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|")
        for w in m["worst_5_top20_v7"]:
            lines.append(
                f"| `{w['rebalance_date']}` | **{w['ticker']}** | {w['asset_class']} | {w['score_v7']} | {w['category_v7']} | "
                f"{_num(w.get('ev_to_ebit'), 1)} | {_pct(w.get('roic'))} | {_pct(w.get('cash_conv_3y'))} | "
                f"**{_pct(w.get('return_12m'), True)}** | {_pct(w.get('ebit_change_t1'), True)} | "
                f"{_pct(w.get('ni_change_t1'), True)} | {w['diagnosis']} |"
            )
        lines.append("")

    lines.append("### 5.3 Auditoria Explícita de Viés de Sobrevivência (*Survivorship Bias*) e Lacunas de Dados")
    lines.append("")
    lines.append("> **Transparência obrigatória:**")
    lines.append("> 1. **B3 (CVM):** A ingestão usa `cad_cia_aberta.csv` + `fca_cia_aberta_2015..2025.zip` (incluindo empresas **canceladas/deslistadas**). A tabela abaixo contabiliza exatamente quantas empresas com balanços arquivados na CVM em cada ano ficaram **sem série de preço** no Yahoo Finance (ex.: deslistagens, OPAs, fusões, falências) ou desapareceram durante a janela de 12 meses.")
    lines.append("> 2. **EUA (S&P 500 / SEC EDGAR):** O universo US parte de `app/src/main/assets/sp500_universe.json` (composição **atual** do S&P 500, deduplicada por CIK). **Isso introduz viés de sobrevivência estrutural nos retornos históricos do S&P 500** (empresas removidas do índice ou falidas entre 2016 e 2025, como SVB/SIVB, Signature Bank, First Republic, Bed Bath & Beyond, etc., não estão na lista de constituintes atuais). Portanto, retornos absolutos do universo US contra o `^GSPC` devem ser lidos com forte desconto; a comparação mais limpa contra o viés de sobrevivência no US é o **ranking relativo interno** (IC de Spearman, spread Q5−Q1 e diferença **Candidato v7 vs. Baseline v6** sobre exatamente o mesmo pool de ativos).")
    lines.append("> 3. **Quarentena (`DataQualityGate`) e Lacuna `composicao_capital` pré-2020 na CVM:** Observações colocadas em quarentena (`QUARANTINED`) foram rigorosamente excluídas dos percentis e de todas as carteiras simuladas do Candidato v7 "
                 f"(B3: `{analysis['markets']['BR']['quarantined_total_obs']}`/`{analysis['markets']['BR']['total_obs']}` obs; "
                 f"US: `{analysis['markets']['US']['quarantined_total_obs']}`/`{analysis['markets']['US']['total_obs']}` obs). "
                 "Na B3, quando o CSV `composicao_capital` está ausente em ZIPs históricos da CVM anteriores a 2020, o parser recorre ao número de ações implícito da linha DRE `3.99` (Lucro por Ação); emissores sem ambos permanecem corretamente em quarentena `MISSING_SHARES_OR_MARKET_CAP` "
                 f"(`n = {analysis['markets']['BR']['windows']['DIAGNOSTIC_2016_2020']['top20_v7']['blowup_n']}` obs auditáveis no Top 20 B3 Diagnóstico vs. `n = {analysis['markets']['BR']['windows']['HOLDOUT_2021_2025']['top20_v7']['blowup_n']}` no Holdout `2021–2025`).")
    lines.append("")
    lines.append("| Mercado | Data Corte | Emissores c/ Balanço <= T | Com Preço em T | **Sem Preço em T (Viés)** | Com Retorno 12m | **Sumiram em T→T+12m** | Auditáveis via Balanço T+1 |")
    lines.append("|---|---|---:|---:|---:|---:|---:|---:|")
    for c in analysis["survivorship"]:
        lines.append(
            f"| {c['market']} | `{c['rebalance_date']}` | {c['issuers_with_filings']} | "
            f"{c['issuers_with_entry_price']} | **{c['missing_entry_price_count']}** | "
            f"{c['issuers_with_12m_return']} | **{c['disappeared_during_12m_count']}** | "
            f"{c['issuers_with_t1_filing_audit']} |"
        )
    lines.append("")

    return "\n".join(lines)


def main() -> None:
    analysis = run_full_simulation()
    md = render_report(analysis)
    REPORT_PATH.write_text(md, encoding="utf-8")
    t = analysis["timing"]
    print(f"Audit completed in {t['total_sec']:.2f}s (DuckDB={t['duckdb_load_sec']:.2f}s, JVM={t['jvm_batch_sec']:.2f}s, KotlinPure={t['kotlin_pure_engine_ms']:.1f}ms)")
    print(f"Report written to: {REPORT_PATH}")


if __name__ == "__main__":
    main()
