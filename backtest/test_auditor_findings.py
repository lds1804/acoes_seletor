"""Independent Hostile Auditor Reproduction Suite for Lynch Screener.

Every test in this module asserts the CORRECT financial/engineering invariant and
is designed to FAIL against the current production implementation (`engine-cli.jar`
and `backtest/lynch_pit.duckdb`), providing executable proof of each audit finding.
"""

from __future__ import annotations

import json
import math
import os
from pathlib import Path
import subprocess
import sys
import tempfile

import duckdb
import pytest

BACKTEST_DIR = Path(__file__).resolve().parent
if str(BACKTEST_DIR) not in sys.path:
    sys.path.insert(0, str(BACKTEST_DIR))

from engine_runner import DEFAULT_JAR_PATH, run_engine_batch
from simulator import load_pit_inputs_from_duckdb


def _score_single_request(companies: list[dict], as_of: str = "2025-04-30") -> dict[str, dict]:
    res, _ = run_engine_batch(
        [
            {
                "id": "audit",
                "asOfDate": as_of,
                "growthWindowYears": 7,
                "includeBaseline": False,
                "companies": companies,
            }
        ],
        jar_path=DEFAULT_JAR_PATH,
    )
    return {c["ticker"]: c for c in res["audit"]["companies"]}


def test_finding_01_robust_growth_corrupted_when_early_years_lack_shares() -> None:
    """CRÍTICO: FundamentalMetricsCalculator.computeRobustGrowth mixes raw netIncome
    (billions) with EPS (ni/shares) in the same log-linear regression when early
    annual periods have shares=null (affecting 370 B3 tickers including TGMA3/ABEV3/WEGE3).
    """
    # Steady +15%/yr net income growth, shares only available from 2020 onward (exact CVM pattern)
    periods = []
    for i, yr in enumerate(range(2018, 2025)):
        ni = 100_000_000.0 * (1.15 ** i)
        sh = 50_000_000.0 if yr >= 2020 else None
        periods.append(
            {
                "periodEnd": f"{yr}-12-31",
                "periodType": "ANNUAL",
                "periodStart": f"{yr}-01-01",
                "filingDate": f"{yr+1}-03-15",
                "revenue": ni * 5.0,
                "ebit": ni * 1.4,
                "netIncome": ni,
                "operatingCashFlow": ni * 1.1,
                "capex": -ni * 0.1,
                "totalDebt": ni * 0.5,
                "cashAndEquivalents": ni * 0.8,
                "shareholdersEquity": ni * 4.0,
                "periodEndShares": sh,
                "dilutedShares": sh,
                "source": "CVM_DFP",
            }
        )
    comp = {
        "ticker": "TGMA_SYN",
        "market": "BR",
        "sector": "Logística",
        "assetClass": "NON_FINANCIAL",
        "periods": periods,
        "snapshot": {"price": 30.0},
    }
    out = _score_single_request([comp])["TGMA_SYN"]
    g = out["robustGrowth"]
    assert g is not None and 0.10 <= g <= 0.20, (
        f"Expected robustGrowth ~ +0.15 for a +15%/yr grower with constant shares, "
        f"got {g:.4f} (mixed raw netIncome and EPS in log-linear regression!)"
    )


def test_finding_02_period_end_shares_1000x_mismatch_bypasses_quarantine() -> None:
    """CRÍTICO: DataQualityGate checks share jumps on dilutedShares, while MarketCap
    uses periodEndShares (WAT bug). A 1,000x XBRL scale error in periodEndShares
    produces EV/EBIT ~ 1.6x and bypasses QUARANTINED completely.
    """
    periods = []
    for yr in range(2020, 2025):
        # 2024 periodEndShares is 1000x understated (59,388 instead of 59,388,000), exact WAT bug
        sh_end = 59_388.0 if yr == 2024 else 59_500_000.0
        periods.append(
            {
                "periodEnd": f"{yr}-12-31",
                "periodType": "ANNUAL",
                "periodStart": f"{yr}-01-01",
                "filingDate": f"{yr+1}-02-25",
                "revenue": 3_000_000_000.0,
                "ebit": 825_000_000.0,
                "netIncome": 640_000_000.0,
                "operatingCashFlow": 760_000_000.0,
                "capex": 140_000_000.0,
                "stockBasedCompensation": 45_000_000.0,
                "totalDebt": 1_626_000_000.0,
                "cashAndEquivalents": 325_000_000.0,
                "shareholdersEquity": 1_828_000_000.0,
                "periodEndShares": sh_end,
                "dilutedShares": 59_552_000.0,
                "source": "SEC_10K",
            }
        )
    comp = {
        "ticker": "WAT_SYN",
        "market": "US",
        "sector": "Health Care",
        "assetClass": "NON_FINANCIAL",
        "periods": periods,
        "snapshot": {"price": 347.73},
    }
    out = _score_single_request([comp])["WAT_SYN"]
    assert out["qualityStatus"] == "QUARANTINED", (
        f"Expected QUARANTINED for 1000x mismatch between periodEndShares (59,388) and "
        f"dilutedShares (59.55M); got status={out['qualityStatus']}, EV/EBIT={out['evToEbit']}, "
        f"marketCap={out['marketCap']}"
    )


def test_finding_03_post_split_filing_double_adjusted_falsely_quarantines_wmt() -> None:
    """CRÍTICO: TtmReconstructor.cumulativeSplitFactor checks split.date > periodEnd
    instead of filingDate, double-multiplying shares for filings published AFTER a split
    (e.g., WMT FY2024 ended 2024-01-31, split 3:1 on 2024-02-26, 10-K filed 2024-03-15
    already reporting post-split 8.1B shares) and falsely quarantining blue-chip WMT.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        inputs = load_pit_inputs_from_duckdb(con, rebalance_dates=["2025-04-30"], markets=("US",))
    finally:
        con.close()
    wmt_list = [c for c in inputs[("US", "2025-04-30")] if c["ticker"] == "WMT"]
    assert len(wmt_list) == 1
    out = _score_single_request(wmt_list, as_of="2025-04-30")["WMT"]
    assert out["qualityStatus"] != "QUARANTINED", (
        f"Blue-chip WMT was falsely QUARANTINED with flags={out['qualityFlags']} due to "
        f"double-adjusting its 2024-02-26 3:1 split on FY2024 10-K filed 2024-03-15!"
    )


def test_finding_04_reverse_split_2_to_1_and_recent_quarterly_split_bypass_gate() -> None:
    """ALTO: DataQualityGate misses (a) exact 2:1 reverse split (abs(0.5 - 1.0) == 0.50,
    not > 0.50) and (b) unadjusted 10:1 split in the latest quarter / snapshot after latest annual.
    """
    # Case (a): 2:1 reverse split between FY2023 (200M) and FY2024 (100M), no split event
    periods_rev = []
    for yr in range(2021, 2025):
        sh = 100_000_000.0 if yr == 2024 else 200_000_000.0
        periods_rev.append(
            {
                "periodEnd": f"{yr}-12-31",
                "periodType": "ANNUAL",
                "periodStart": f"{yr}-01-01",
                "filingDate": f"{yr+1}-03-01",
                "revenue": 1e9,
                "ebit": 2e8,
                "netIncome": 1.5e8,
                "operatingCashFlow": 1.8e8,
                "capex": -3e7,
                "totalDebt": 2e8,
                "cashAndEquivalents": 1e8,
                "shareholdersEquity": 8e8,
                "periodEndShares": sh,
                "dilutedShares": sh,
                "source": "SYN",
            }
        )
    # Case (b): 10:1 unadjusted split in Q1 2025 (1B shares vs 100M in FY2021..2024)
    periods_q = [dict(p, periodEndShares=100_000_000.0, dilutedShares=100_000_000.0) for p in periods_rev]
    periods_q.append(
        {
            "periodEnd": "2025-03-31",
            "periodType": "QUARTERLY",
            "periodStart": "2025-01-01",
            "filingDate": "2025-04-20",
            "revenue": 2.5e8,
            "ebit": 5e7,
            "netIncome": 3.75e7,
            "operatingCashFlow": 4.5e7,
            "capex": -7.5e6,
            "totalDebt": 2e8,
            "cashAndEquivalents": 1e8,
            "shareholdersEquity": 8.2e8,
            "periodEndShares": 1_000_000_000.0,  # 10x jump in Q1!
            "dilutedShares": 1_000_000_000.0,
            "source": "SYN",
        }
    )

    out = _score_single_request(
        [
            {"ticker": "REVSPLIT", "market": "US", "sector": "Tech", "assetClass": "NON_FINANCIAL", "periods": periods_rev, "snapshot": {"price": 20.0}},
            {"ticker": "QSPLIT", "market": "US", "sector": "Tech", "assetClass": "NON_FINANCIAL", "periods": periods_q, "snapshot": {"price": 2.0}},
        ]
    )
    assert out["REVSPLIT"]["qualityStatus"] == "QUARANTINED", (
        f"2:1 reverse split (200M->100M) bypassed DataQualityGate: status={out['REVSPLIT']['qualityStatus']}, flags={out['REVSPLIT']['qualityFlags']}"
    )
    assert out["QSPLIT"]["qualityStatus"] == "QUARANTINED", (
        f"10:1 unadjusted split in latest quarter (100M->1B) bypassed DataQualityGate: status={out['QSPLIT']['qualityStatus']}, flags={out['QSPLIT']['qualityFlags']}"
    )


def test_finding_05_cvm_composicao_capital_1000x_scale_corruption_in_duckdb() -> None:
    """CRÍTICO: CVM composicao_capital reports shares in thousands for many issuers
    without ESCALA_MOEDA; CvmStreamParser and backtest/ingest.py must normalize 1,000x
    scale errors (like BOBR4, MILS3, CBAV3) while preserving genuine distressed/RJ microcaps
    whose composicao_capital shares & negative/tiny equity are authentic in CVM CSVs.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        corrupted = con.execute(
            """
            SELECT ticker, period_end_shares, revenue, shareholders_equity, as_traded_price,
                   (as_traded_price * period_end_shares) AS mcap
            FROM (
                SELECT p.ticker, p.period_end_shares, p.revenue, p.shareholders_equity, s.as_traded_price,
                       ROW_NUMBER() OVER (PARTITION BY p.ticker ORDER BY p.period_end DESC) AS rn
                FROM v_pit_financial_periods p
                JOIN v_pit_market_snapshots s
                  ON s.rebalance_date = p.rebalance_date AND s.ticker = p.ticker
                WHERE p.rebalance_date = DATE '2025-04-30' AND p.market = 'BR'
                  AND p.period_type = 'ANNUAL' AND p.period_end >= DATE '2023-01-01'
                  AND p.period_end_shares IS NOT NULL AND p.period_end_shares > 0 AND p.revenue > 1e8
            )
            WHERE rn = 1 AND (
                (as_traded_price * period_end_shares) / revenue < 0.002
                OR (
                    (as_traded_price * period_end_shares) / revenue < 0.05
                    AND (
                        revenue / period_end_shares > 1000.0
                        OR (shareholders_equity > 0 AND shareholders_equity / period_end_shares > 500.0)
                    )
                )
            )
            """
        ).fetchall()
    finally:
        con.close()
    assert len(corrupted) == 0, (
        f"Found {len(corrupted)} B3 issuers on 2025-04-30 with 1000x composicao_capital "
        f"share-scale bug, e.g. {corrupted[:5]}"
    )


def test_finding_06_engine_1000_assets_latency_exceeds_20ms_budget() -> None:
    """MÉDIO: Production SLA requires recalculating 1,000 assets in < 20 ms;
    benchmarking the compiled Kotlin engine-cli.jar on 1,000 multi-year assets
    shows median warm latency > 20 ms even on desktop HotSpot JVM.
    """
    companies = []
    for i in range(1000):
        mkt = "US" if i % 2 == 0 else "BR"
        ac = ["NON_FINANCIAL", "FINANCIAL", "CYCLICAL"][i % 3]
        sec = ["Technology", "Banks", "Materials", "Healthcare", "Consumer"][i % 5]
        periods = []
        for y in range(2018, 2026):
            rev = 1e9 * (1.08 ** (y - 2018)) * (1 + (i % 10) * 0.1)
            periods.append(
                {
                    "periodEnd": f"{y}-12-31",
                    "periodType": "ANNUAL",
                    "periodStart": f"{y}-01-01",
                    "filingDate": f"{y+1}-03-15",
                    "revenue": rev,
                    "ebit": rev * 0.22,
                    "netIncome": rev * 0.15,
                    "operatingCashFlow": rev * 0.20,
                    "capex": -rev * 0.04,
                    "stockBasedCompensation": rev * 0.01,
                    "totalDebt": rev * 0.4,
                    "cashAndEquivalents": rev * 0.25,
                    "shareholdersEquity": rev * 0.8,
                    "periodEndShares": 1e8,
                    "dilutedShares": 1e8,
                    "dividendsPaid": rev * 0.03,
                    "taxExpense": rev * 0.05,
                    "pretaxIncome": rev * 0.20,
                    "source": "BENCH",
                }
            )
        companies.append(
            {
                "ticker": f"T{i:04d}",
                "market": mkt,
                "sector": sec,
                "assetClass": ac,
                "periods": periods,
                "snapshot": {"price": 25.0 + (i % 50), "sharesOutstanding": 1e8},
            }
        )

    reqs = [
        {"id": f"run_{r}", "asOfDate": "2026-04-30", "growthWindowYears": 7, "includeBaseline": False, "companies": companies}
        for r in range(8)
    ]
    res, _ = run_engine_batch(reqs, jar_path=DEFAULT_JAR_PATH)
    warm_ms = sorted(res[f"run_{r}"]["elapsedMs"] for r in range(3, 8))
    median_ms = warm_ms[len(warm_ms) // 2]
    assert median_ms < 20.0, (
        f"1,000-asset warm median latency is {median_ms:.2f} ms (runs={warm_ms}), exceeding the < 20 ms SLA!"
    )


def test_finding_07_zero_financial_companies_in_top20_both_markets() -> None:
    """ALTO: AssetClass.FINANCIAL is systematically compressed (std ~11.5 vs 14.5 for
    NON_FINANCIAL) and gets 0/20 representation in Top 20 in BOTH B3 and US on 2025-04-30.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        inputs = load_pit_inputs_from_duckdb(con, rebalance_dates=["2025-04-30"], markets=("BR", "US"))
    finally:
        con.close()
    res, _ = run_engine_batch(
        [
            {"id": mkt, "asOfDate": "2025-04-30", "growthWindowYears": 7, "includeBaseline": False, "companies": inputs[(mkt, "2025-04-30")]}
            for mkt in ("BR", "US")
        ],
        jar_path=DEFAULT_JAR_PATH,
    )
    fin_counts = {}
    for mkt in ("BR", "US"):
        elig = [c for c in res[mkt]["companies"] if c["qualityStatus"] != "QUARANTINED"]
        top20 = sorted(elig, key=lambda x: (-x["score"], x["ticker"]))[:20]
        fin_counts[mkt] = sum(1 for c in top20 if c["assetClass"] == "FINANCIAL")
    assert fin_counts["BR"] > 0 and fin_counts["US"] > 0, (
        f"FINANCIAL asset class has ZERO representation in Top 20: {fin_counts}"
    )


def test_finding_08_backtest_pit_db_lacks_restatement_history_and_b3_pre2020_shares() -> None:
    """CRÍTICO: Backtest DuckDB (a) has 0/325..358 B3 issuers with shares in 2016-2020
    (starving the B3 Diagnostic window to n=12), and (b) stores 0 multi-version restatement
    keys, with 504 US annual rows stamped filing_date > period_end + 400d.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        b3_2019_sh = con.execute(
            """
            SELECT COUNT(DISTINCT ticker) FROM v_pit_financial_periods
            WHERE rebalance_date = DATE '2019-04-30' AND market = 'BR'
              AND period_type = 'ANNUAL' AND period_end_shares IS NOT NULL
            """
        ).fetchone()[0]
        multi_ver = con.execute(
            """
            SELECT COUNT(*) FROM (
                SELECT ticker, period_end, period_type, COUNT(*) AS cnt
                FROM raw_financial_periods
                GROUP BY ticker, period_end, period_type
                HAVING COUNT(*) > 1
            )
            """
        ).fetchone()[0]
    finally:
        con.close()
    assert b3_2019_sh >= 50, f"B3 2019-04-30 has only {b3_2019_sh} issuers with shares (Diagnostic window starved!)"
    assert multi_ver > 0, f"raw_financial_periods has {multi_ver} multi-version restatement keys (no as-reported vs restated history!)"


# =============================================================================
# Hostile Audit Round 2 — Independent Verification Findings
# =============================================================================


def test_audit2_01_cvm_zero_controllers_ni_overwrites_real_consolidated_profit() -> None:
    """CRÍTICO: When CVM DFP reports a zero placeholder in 3.11.01 (controllers)
    alongside a real consolidated net income in 3.11 (e.g., SBSP3 FY2024 with
    R$ 15.5B EBIT and R$ 13.6B pretax), resolved_ni() / CvmStreamParser overwrites
    net_income with 0.0, corrupting 20+ B3 issuers and capping SBSP3 at score 35.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        corrupted = con.execute(
            """
            SELECT ticker, revenue, pretax_income, net_income
            FROM v_pit_financial_periods
            WHERE rebalance_date = DATE '2025-04-30' AND market = 'BR'
              AND period_type = 'ANNUAL' AND period_end >= DATE '2024-01-01'
              AND net_income = 0.0 AND ABS(COALESCE(pretax_income, 0.0)) > 1e8
            ORDER BY revenue DESC NULLS LAST
            """
        ).fetchall()
    finally:
        con.close()
    assert len(corrupted) == 0, (
        f"Found {len(corrupted)} B3 FY2024 issuers with net_income == 0.0 despite |pretax_income| > R$ 100M "
        f"(3.11.01=0.0 overwriting 3.11!), e.g. {corrupted[:5]}"
    )


def test_audit2_02_ancient_share_jump_falsely_quarantines_clean_blue_chip_itub4() -> None:
    """CRÍTICO: FundamentalMetricsCalculator scans maxConsecutiveShareJump across
    ALL historical periods (even 6-10 years old), falsely quarantining ITUB4
    (5 consecutive clean years 2020-2024 at ~9.76B shares) and doubling B3/US
    share-jump quarantines (BR: 109->218, US: 59->123).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        from simulator import load_pit_inputs_from_duckdb

        grouped = load_pit_inputs_from_duckdb(con, rebalance_dates=["2025-04-30"], markets=("BR",))
    finally:
        con.close()

    itub_in = [c for c in grouped[("BR", "2025-04-30")] if c["ticker"] == "ITUB4"]
    assert itub_in, "ITUB4 missing from 2025-04-30 BR universe"
    res, _ = run_engine_batch(
        [{"id": "itub", "asOfDate": "2025-04-30", "growthWindowYears": 7, "includeBaseline": False, "companies": itub_in}],
        jar_path=DEFAULT_JAR_PATH,
    )
    itub = res["itub"]["companies"][0]
    assert itub["qualityStatus"] != "QUARANTINED", (
        f"ITUB4 falsely QUARANTINED (flags={itub['qualityFlags']}) due to a 2019 pre-window EPS share glitch "
        f"despite 5 consecutive clean annuals (2020-2024)!"
    )


def test_audit2_03_sec_missing_ebit_fallback_zeros_profitability_for_22pct_sp500() -> None:
    """CRÍTICO: SecEdgarStreamParser only checks a single EBIT tag (OperatingIncomeLoss)
    with no fallback, and CrossSectionalScorer assigns 0/25 pts (with status=VALID!)
    when profitabilityPercentile is null — zeroing Profitability for 76/349 (21.8%)
    eligible S&P 500 companies (including PFE, CVX, BMY, ADP, EMR, ETN).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        from simulator import load_pit_inputs_from_duckdb

        grouped = load_pit_inputs_from_duckdb(con, rebalance_dates=["2025-04-30"], markets=("US",))
    finally:
        con.close()

    res, _ = run_engine_batch(
        [{"id": "us", "asOfDate": "2025-04-30", "growthWindowYears": 7, "includeBaseline": False, "companies": grouped[("US", "2025-04-30")]}],
        jar_path=DEFAULT_JAR_PATH,
    )
    elig = [c for c in res["us"]["companies"] if c["qualityStatus"] != "QUARANTINED"]
    null_prof = [c for c in elig if c["profitabilityPercentile"] is None]
    null_rate = len(null_prof) / len(elig)
    assert null_rate < 0.05, (
        f"{len(null_prof)}/{len(elig)} ({100*null_rate:.1f}%) eligible S&P 500 companies have "
        f"profitabilityPercentile=None (0/25 pts), e.g. {[c['ticker'] for c in null_prof[:10]]}"
    )


def test_audit2_04_cvm_capex_regex_misses_blue_chips_capping_wege3_and_petr4() -> None:
    """ALTO: CVM DFC CapEx keyword matching misses 107/325 (32.9%) non-financial/cyclical
    B3 FY2024 statements (including WEGE3, PETR4, RENT3, EQTL3) despite valid OCF,
    falsely triggering MISSING_CASHFLOW_DATA and capping WEGE3 & PETR4 at score 60.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        missing = con.execute(
            """
            SELECT p.ticker, p.operating_cash_flow, p.capex
            FROM v_pit_financial_periods p
            WHERE p.rebalance_date = DATE '2025-04-30' AND p.market = 'BR'
              AND p.period_type = 'ANNUAL' AND p.period_end >= DATE '2024-01-01'
              AND p.ticker IN ('WEGE3', 'PETR4', 'RENT3', 'EQTL3')
              AND p.operating_cash_flow IS NOT NULL AND p.capex IS NULL
            """
        ).fetchall()
    finally:
        con.close()
    assert len(missing) == 0, (
        f"Blue chips with valid OCF are missing CapEx (falsely capped at 60): {[r[0] for r in missing]}"
    )


def test_audit2_05_reits_misclassified_as_non_financial_and_scored_on_ev_roic() -> None:
    """ALTO: S&P 500 Real Estate / REITs (e.g. AMT, PLD, O, EQIX) are classified as
    NON_FINANCIAL and scored on EV/EBIT & ROIC instead of a dedicated REIT/FFO regime
    or exclusion of EV/ROIC, dragging Real Estate to 2nd-worst sector mean (39.7).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        reits = con.execute(
            """
            SELECT ticker, sector, asset_class
            FROM raw_companies
            WHERE market = 'US' AND sector = 'Real Estate' AND asset_class = 'NON_FINANCIAL'
            """
        ).fetchall()
    finally:
        con.close()
    assert len(reits) == 0, (
        f"{len(reits)} S&P 500 Real Estate / REIT issuers are misclassified as NON_FINANCIAL "
        f"(scored on EV/EBIT & ROIC): {[r[0] for r in reits[:8]]}"
    )


def test_audit2_06_br_and_us_quarterly_lack_restatement_history_in_pit_db() -> None:
    """ALTO: raw_financial_periods has ZERO multi-version restatement history for
    BR ANNUAL (0/5300), BR QUARTERLY (0/12820), and US QUARTERLY (0/22176), plus
    136 BR annual rows with filing_date - period_end > 365 days (e.g. ITUB4 FY2011 filed 2020-03-18).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        br_ann_multi = con.execute(
            """
            SELECT COUNT(*) FROM (
                SELECT ticker, period_end FROM raw_financial_periods
                WHERE market = 'BR' AND period_type = 'ANNUAL'
                GROUP BY ticker, period_end HAVING COUNT(DISTINCT filing_date) > 1
            )
            """
        ).fetchone()[0]
        us_q_multi = con.execute(
            """
            SELECT COUNT(*) FROM (
                SELECT ticker, period_end FROM raw_financial_periods
                WHERE market = 'US' AND period_type = 'QUARTERLY'
                GROUP BY ticker, period_end HAVING COUNT(DISTINCT filing_date) > 1
            )
            """
        ).fetchone()[0]
    finally:
        con.close()
    assert br_ann_multi > 0 and us_q_multi > 0, (
        f"Missing restatement history in lynch_pit.duckdb: BR_ANNUAL multi-version={br_ann_multi}, "
        f"US_QUARTERLY multi-version={us_q_multi} (both 0!)"
    )


# ---------------------------------------------------------------------
# Hostile Audit Round 3 — Post-76bcaca / Post-d35c29e Findings
# ---------------------------------------------------------------------


def test_audit3_01_cbav3_1000x_share_regression_bypassed_by_eps_ratio_check() -> None:
    """CRÍTICO (Regressão 76bcaca/d35c29e): _normalize_cvm_shares short-circuits on
    `0.5 <= eps_anchor / raw_cap_shares <= 2.0` BEFORE checking `eq_ps > 500 or rev_ps > 1000`.
    In CBAV3 DFP 2024, composicao_capital reports thousands (651,073 -> 651.07M shares),
    equity = R$ 3.78B (eq_ps = R$ 5,812/share!), rev = R$ 8.17B (rev_ps = R$ 12,554/share!),
    but DRE 3.99.01.01 reports EPS per thousand shares (-277.0), causing marketCap to shrink
    1000x to R$ 2.56M (P/S = 0.000313) on a R$ 25.3M/day liquid stock.
    Note on test_finding_05: 9/10 tickers failing F05 (PDGR3, AGXY3, RPMG3, VVEO3, CTNM4,
    TEKA4, MGEL4, AMOB3, FHER3) are genuine distressed/RJ microcaps with P/S < 0.05; ONLY
    CBAV3 is a true 1000x parser regression introduced in 76bcaca/d35c29e.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        row = con.execute(
            """
            SELECT fp.period_end_shares, fp.shareholders_equity, fp.revenue, ms.as_traded_price
            FROM v_pit_financial_periods fp
            JOIN v_pit_market_snapshots ms
              ON ms.ticker = fp.ticker AND ms.rebalance_date = fp.rebalance_date
            WHERE fp.ticker = 'CBAV3'
              AND fp.rebalance_date = DATE '2025-04-30'
              AND fp.period_type = 'ANNUAL'
            ORDER BY fp.period_end DESC
            LIMIT 1
            """
        ).fetchone()
    finally:
        con.close()
    assert row is not None
    shares, eq, rev, px = row
    eq_ps = eq / shares
    mcap = shares * px
    ps = mcap / rev
    assert eq_ps <= 500.0 and ps >= 0.05, (
        f"CBAV3 shares corrupted 1000x in 2024 DFP: shares={shares:,.0f}, "
        f"eq_per_share=R${eq_ps:,.1f}, mcap=R${mcap:,.0f}, P/S={ps:.6f}!"
    )


def test_audit3_02_br_q2_q3_operating_cashflow_and_capex_wiped_to_null() -> None:
    """CRÍTICO: CvmStreamParser & ingest.py place Q2/Q3 isolated DRE rows (68..112d, ocf=None)
    into ytd_by_start alongside Q1..9M YTD DFC rows, then unconditionally overwrite
    dec_dfc[period_end] with (None, None, None) when iterating Q2/Q3 period_start!
    As a result, ~99% of B3 Q2 & Q3 filings in lynch_pit.duckdb (including WEGE3) have
    operating_cash_flow=NULL & capex=NULL despite valid 6.01/6.02 YTD in CVM ITR ZIPs,
    forcing TtmReconstructor to fall back to stale FY2024 OCF/CapEx on 2025-04-30.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        wege = con.execute(
            """
            SELECT CAST(period_end AS VARCHAR), operating_cash_flow, capex
            FROM raw_financial_periods
            WHERE ticker = 'WEGE3' AND market = 'BR'
              AND period_end IN (DATE '2024-06-30', DATE '2024-09-30')
            ORDER BY period_end
            """
        ).fetchall()
        q2_stats = con.execute(
            """
            SELECT COUNT(*), COUNT(operating_cash_flow), COUNT(capex)
            FROM raw_financial_periods
            WHERE market = 'BR' AND period_type = 'QUARTERLY' AND period_end = DATE '2024-06-30'
            """
        ).fetchone()
    finally:
        con.close()
    assert len(wege) == 2
    assert all(r[1] is not None and r[2] is not None for r in wege), (
        f"WEGE3 2024 Q2/Q3 OCF & CapEx wiped to NULL: {wege} "
        f"(universe 2024-06-30 non-null OCF={q2_stats[1]}/{q2_stats[0]}, CapEx={q2_stats[2]}/{q2_stats[0]})"
    )


def test_audit3_03_us_bluechips_quarantined_and_diluted_ytd_corrupted() -> None:
    """CRÍTICO: SecEdgarStreamParser & ingest.py assemble tags independently by newest
    filingDate (mixing post-split comparative dilutedShares 25.07B with pre-split
    periodEndShares 2.47B on NVDA FY2023), quarantine legitimate M&A issuances (O),
    fail to normalize million-unit dilutedShares (MCD=721.9), and apply YTD subtraction
    to WeightedAverageNumberOfDilutedSharesOutstanding (A=355, AXP=861).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        inputs = load_pit_inputs_from_duckdb(con, ["2025-04-30"], markets=("US",))[("US", "2025-04-30")]
        broken_dil = con.execute(
            """
            SELECT ticker, CAST(period_end AS VARCHAR), period_type, period_end_shares, diluted_shares
            FROM raw_financial_periods
            WHERE market = 'US' AND period_end_shares > 1000000
              AND diluted_shares > 0 AND diluted_shares < 100000
            """
        ).fetchall()
    finally:
        con.close()

    scored = _score_single_request(inputs, as_of="2025-04-30")
    falsely_quarantined = {
        tk: scored[tk]["qualityFlags"]
        for tk in ("NVDA", "AVGO", "ANET", "O", "MCD")
        if scored.get(tk, {}).get("qualityStatus") == "QUARANTINED"
    }
    assert not falsely_quarantined and len(broken_dil) == 0, (
        f"US SEC parser/gate defects: falsely_quarantined={falsely_quarantined}, "
        f"corrupted tiny diluted_shares rows={len(broken_dil)} (sample={broken_dil[:5]})"
    )


def test_audit3_04_itub4_2018_penultimo_corruption_and_br_comparative_lag() -> None:
    """ALTO (Regressão d35c29e): Adding PENÚLTIMO rows to BR DFP without restricting
    composicao_capital/EPS contamination overwrote ITUB4 FY2018 with DFP 2019 PENÚLTIMO
    (filed 2020-02-10, 9.77M shares instead of ~9.77B), collapsing ITUB4 7y robustGrowth
    to -48.2%/yr (score 53) and injecting thousands of BR annual rows with lag > 365d.
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        itub_inputs = load_pit_inputs_from_duckdb(con, ["2025-04-30"], markets=("BR",))[("BR", "2025-04-30")]
        gt_365 = con.execute(
            """
            SELECT COUNT(*) FROM raw_financial_periods
            WHERE market = 'BR' AND period_type = 'ANNUAL'
              AND DATE_DIFF('day', period_end, filing_date) > 365
            """
        ).fetchone()[0]
    finally:
        con.close()

    itub_only = [c for c in itub_inputs if c["ticker"] == "ITUB4"]
    out = _score_single_request(itub_only, as_of="2025-04-30")["ITUB4"]
    g = out["robustGrowth"]
    assert g is not None and g > -0.15 and gt_365 < 200, (
        f"ITUB4 7y growth corrupted by PENÚLTIMO 2018 9.77M share glitch: robustGrowth={g}, "
        f"BR annual rows with filing lag > 365d = {gt_365}"
    )


def test_audit3_05_value_traps_and_negative_cash_conversion_enter_br_top20() -> None:
    """ALTO (Backtest Bloco 3): Candidate v7 has no cap/penalty for LOW_CASH_CONVERSION or
    VALUE_TRAP, allowing stocks with negative 3y FCF conversion and VALUE_TRAP label
    (e.g. LAVV3 -57%, CYRE3 -58%, MDNE3 -21%, AHEB3 #2 ALL_ELIGIBLE score 92, AZEV4 2022)
    into the Top 20, worsening BR T+1 Operational Blowup Rate from 20.8% (v6) to 24.1% (v7).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        br25 = load_pit_inputs_from_duckdb(con, ["2025-04-30"], markets=("BR",))[("BR", "2025-04-30")]
        snaps = dict(
            con.execute(
                """
                SELECT ticker, avg_daily_fin_vol_60d
                FROM v_pit_market_snapshots
                WHERE rebalance_date = DATE '2025-04-30' AND market = 'BR'
                """
            ).fetchall()
        )
    finally:
        con.close()

    scored = _score_single_request(br25, as_of="2025-04-30")
    inv_elig = sorted(
        [
            c for c in scored.values()
            if c["qualityStatus"] != "QUARANTINED"
            and (snaps.get(c["ticker"]) or 0.0) >= 1_000_000.0
        ],
        key=lambda x: (-x["score"], x["ticker"]),
    )[:20]
    neg_cc = [
        (c["ticker"], c["score"], round(c["cashConversion3y"], 3))
        for c in inv_elig
        if c.get("cashConversion3y") is not None and c["cashConversion3y"] < 0.0
    ]
    assert len(neg_cc) == 0, (
        f"BR Investable Top 20 contains {len(neg_cc)} negative cash-conversion picks: {neg_cc}"
    )



# =============================================================================
# Hostile Audit Round 4 — HEAD 0e9a7f4 (post e26cc6e..0e9a7f4)
# Every test below asserts the CORRECT invariant and is designed to FAIL on HEAD.
# =============================================================================

import functools


def _ann(y, ni=50.0, ocf=60.0, ebit=100.0, capex=-10.0, debt=100.0, cash=10.0, eq=200.0, rev=1000.0, sbc=None):
    p = {
        "periodEnd": f"{y}-12-31", "periodType": "ANNUAL", "periodStart": f"{y}-01-01",
        "filingDate": f"{y+1}-03-15", "revenue": rev, "ebit": ebit, "netIncome": ni,
        "operatingCashFlow": ocf, "capex": capex, "totalDebt": debt, "cashAndEquivalents": cash,
        "shareholdersEquity": eq, "periodEndShares": 100.0, "dilutedShares": 100.0, "source": "AUDIT4",
    }
    if sbc is not None:
        p["stockBasedCompensation"] = sbc
    return p


def _comp(ticker, periods, ac="NON_FINANCIAL", market="US", price=10.0):
    return {"ticker": ticker, "market": market, "sector": "Technology", "assetClass": ac,
            "periods": periods, "snapshot": {"price": price}}


@functools.lru_cache(maxsize=1)
def _full_sim():
    from simulator import run_full_simulation

    return run_full_simulation()


def test_audit4_01_us_pit_row_carries_restated_values_filed_after_its_filing_date() -> None:
    """MÉDIO (look-ahead de vintage): ADP FY2013 (period_end 2013-06-30) stamped filing_date
    2014-08-08 carries revenue 9,442M, the value RESTATED in the 10-K filed 2015-08-07
    (discontinued ops). The 10-K actually filed 2014-08-08 reported 11,287.6M (SEC companyfacts)."""
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        row = con.execute(
            "SELECT revenue FROM raw_financial_periods WHERE ticker='ADP' AND market='US' AND period_type='ANNUAL' "
            "AND period_end = DATE '2013-06-30' AND filing_date = DATE '2014-08-08'"
        ).fetchone()
    finally:
        con.close()
    assert row is not None
    assert abs(row[0] - 11_287_600_000.0) / 11_287_600_000.0 < 0.01, (
        f"ADP FY2013 row filed 2014-08-08 holds revenue {row[0]:,.0f} (value only published on 2015-08-07); "
        f"knowable on 2014-08-08 was 11,287,600,000"
    )


def test_audit4_02_us_total_debt_silently_understated_for_notes_payable_issuers() -> None:
    """MÉDIO: SEC debt resolver ignores NotesPayable/SeniorNotes/UnsecuredDebt/DebtInstrumentCarryingAmount,
    so Realty Income (O: NotesPayable 22.66B) shows total_debt 67.3M -> netDebt/EBIT = -0.19 (net cash!),
    EXR 0.5B vs 7.76B senior notes, APD 83.5M vs 14.49B. No quality flag is emitted."""
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        got = {}
        for tk in ("O", "EXR", "APD"):
            got[tk] = con.execute(
                "SELECT total_debt FROM v_pit_financial_periods WHERE rebalance_date = DATE '2025-04-30' "
                "AND ticker = ? AND period_type = 'ANNUAL' ORDER BY period_end DESC LIMIT 1", [tk]
            ).fetchone()[0]
    finally:
        con.close()
    expected = {"O": 22.6e9, "EXR": 7.7e9, "APD": 14.4e9}
    bad = {tk: (got[tk], expected[tk]) for tk in expected if got[tk] is None or got[tk] < 0.5 * expected[tk]}
    assert not bad, f"US total_debt understated vs SEC NotesPayable/SeniorNotes/DebtInstrumentCarryingAmount: {bad}"


def test_audit4_03_v7_must_not_underperform_v6_on_blowup_and_cagr() -> None:
    """ALTO (critério empírico do motor v7): BR Blowup T+1 v7 26.6% (53/199) > v6 19.8% (39/197);
    Top20 CAGR v7 < v6 in BR (15.7 vs 16.1) and US (20.9 vs 23.4), and in both holdouts."""
    sim = _full_sim()
    fails = []
    for mkt in ("BR", "US"):
        w = sim["markets"][mkt]["windows"]["ALL_2016_2025"]
        h = sim["markets"][mkt]["windows"]["HOLDOUT_2021_2025"]
        b7, b6 = w["top20_v7"]["blowup_rate"], w["top20_v6"]["blowup_rate"]
        c7, c6 = w["top20_v7"]["cagr"], w["top20_v6"]["cagr"]
        h7, h6 = h["top20_v7"]["cagr"], h["top20_v6"]["cagr"]
        if b7 > b6 + 1e-9:
            fails.append(f"{mkt} blowup v7 {b7:.3f} > v6 {b6:.3f}")
        if c7 < c6:
            fails.append(f"{mkt} CAGR v7 {c7:.4f} < v6 {c6:.4f}")
        if h7 < h6:
            fails.append(f"{mkt} holdout CAGR v7 {h7:.4f} < v6 {h6:.4f}")
    assert not fails, "; ".join(fails)


def test_audit4_04_v7_top20_must_beat_equal_weight_of_its_own_eligible_pool_in_br() -> None:
    """ALTO: BR Top20 v7 CAGR (15.7%) < equal-weight of the SAME eligible investable pool (16.3%) and the
    Top20 blowup rate (26.6%) is statistically the pool base rate (27.4%): no demonstrated selection skill."""
    import numpy as np
    import polars as pl

    cand = _full_sim()["cand_pool"].filter((pl.col("market") == "BR") & pl.col("return_12m").is_not_null())
    top_r, ew_r = [], []
    for (_,), g in cand.sort("rebalance_date").group_by(["rebalance_date"], maintain_order=True):
        ew_r.append(g["return_12m"].mean())
        top_r.append(g.sort(["score_v7", "ticker"], descending=[True, False]).head(20)["return_12m"].mean())
    cagr = lambda r: float(np.prod(1 + np.array(r)) ** (1 / len(r)) - 1)
    assert cagr(top_r) > cagr(ew_r), f"BR Top20 v7 CAGR {cagr(top_r):.4f} <= equal-weight eligible pool {cagr(ew_r):.4f}"


def test_audit4_05_us_financials_underrepresented_in_pooled_top20_across_10_rebalances() -> None:
    """MÉDIO: FINANCIAL is 15.4% of the US eligible pool but only 6.5% (13/200) of pooled Top-20 slots over
    10 rebalances (ratio 0.42; binomial z ~ -3.5). Class re-ranking equalises pillars, not tails."""
    import polars as pl

    cand = _full_sim()["cand_pool"].filter(pl.col("market") == "US")
    fin_top, n_top, fin_pool, n_pool = 0, 0, 0, 0
    for (_,), g in cand.group_by(["rebalance_date"], maintain_order=True):
        t = g.sort(["score_v7", "ticker"], descending=[True, False]).head(20)
        fin_top += int((t["asset_class"] == "FINANCIAL").sum()); n_top += t.height
        fin_pool += int((g["asset_class"] == "FINANCIAL").sum()); n_pool += g.height
    ratio = (fin_top / n_top) / (fin_pool / n_pool)
    assert ratio >= 0.5, f"US FINANCIAL top20 share {fin_top}/{n_top} vs pool share {fin_pool}/{n_pool} (ratio {ratio:.2f})"


def test_audit4_06_cash_conversion_3y_is_masked_by_mean_of_ratios_and_dropped_loss_years() -> None:
    """MÉDIO: cashConversion3y = mean(FCF_t/NI_t) over positive-NI years only. NI=[1,100,100],
    OCF=[510,-190,-190] burns cash in 2 of 3 years but yields cc3y=+165 (no cap/flag)."""
    a = [_ann(2022, ni=1.0, ocf=510.0), _ann(2023, ni=100.0, ocf=-190.0), _ann(2024, ni=100.0, ocf=-190.0)]
    out = _score_single_request([_comp("CCMASK", a)], as_of="2025-04-30")["CCMASK"]
    cc = out["cashConversion3y"]
    assert cc is not None and cc < 0.40, f"cashConversion3y={cc} although cumulative FCF/NI over the window is ~0 (-2 FCF vs 201 NI)"


def test_audit4_07_capital_negative_override_forces_profitability_95_for_financials() -> None:
    """MÉDIO: CrossSectionalScorer forces profitabilityPercentile=95 for any class with
    isCapitalNegativeCompounder (debt+equity-cash<=0 and EBIT>0), incl. FINANCIAL (cash-rich insurers/brokers)."""
    ps = [_ann(y, debt=100.0, cash=1000.0, eq=200.0, ni=5.0, ocf=6.0, ebit=100.0) for y in (2022, 2023, 2024)]
    out = _score_single_request([_comp("FINCAP", ps, ac="FINANCIAL")], as_of="2025-04-30")["FINCAP"]
    assert out["profitabilityPercentile"] != 95.0, f"FINANCIAL got forced profitabilityPercentile={out['profitabilityPercentile']} (ROE 2.5%)"


def test_audit4_08_missing_sbc_in_one_quarter_silently_drops_sbc_from_adjusted_fcf() -> None:
    """MÉDIO: TtmReconstructor.sum4 returns null SBC if ONE of 4 quarters is null and FMC uses `?: 0.0`,
    so AdjFCF/FCF yield (25% weight) equals un-adjusted FCF for big-tech SEC filers with one missing YTD fact."""
    def q(end, start, sbc):
        p = {"periodEnd": end, "periodType": "QUARTERLY", "periodStart": start, "filingDate": "2025-02-01",
             "revenue": 250.0, "ebit": 25.0, "netIncome": 25.0, "operatingCashFlow": 100.0, "capex": -10.0,
             "totalDebt": 1.0, "cashAndEquivalents": 1.0, "shareholdersEquity": 100.0,
             "periodEndShares": 100.0, "dilutedShares": 100.0, "source": "AUDIT4"}
        if sbc is not None:
            p["stockBasedCompensation"] = sbc
        return p
    spec = [("2024-03-31", "2024-01-01"), ("2024-06-30", "2024-04-01"), ("2024-09-30", "2024-07-01"), ("2024-12-31", "2024-10-01")]
    full = [q(e, s, 100.0) for e, s in spec]
    holey = [q(e, s, None if e == "2024-09-30" else 100.0) for e, s in spec]
    none = [q(e, s, None) for e, s in spec]
    fy = lambda ps: _score_single_request([_comp("SBCQ", ps)], as_of="2025-04-30")["SBCQ"]["fcfYield"]
    y_full, y_holey, y_none = fy(full), fy(holey), fy(none)
    assert y_holey is not None and y_none is not None and y_holey < y_none - 1e-12, (
        f"fcfYield with 3/4 SBC quarters ({y_holey}) equals no-SBC yield ({y_none}); full-SBC yield is {y_full}"
    )


def test_audit4_09_cvm_interest_on_loans_classified_as_dividends_paid() -> None:
    """MÉDIO: `_cvm_is_dividend` (and CvmStreamParser.isDividendDescription) must reject interest on
    loans/leases/debentures in 6.03.*, yield 0 false positives across the real CVM DFP 2024 DFC_MI CSV,
    and show low Yahoo-missing rate among issuers with active Yahoo market snapshots (INNER JOIN)."""
    import io
    import zipfile
    import ingest

    assert not ingest._cvm_is_dividend("pagamento de juros sobre empréstimos e financiamentos")
    assert not ingest._cvm_is_dividend("juros sobre passivo de arrendamento")
    assert not ingest._cvm_is_dividend("juros pagos sobre debêntures")

    # Verify directly on the real CVM DFP 2024 DFC_MI CSV: 0 financial-interest lines pass _cvm_is_dividend
    dfp_zip = BACKTEST_DIR / "raw_cache" / "cvm" / "dfp_cia_aberta_2024.zip"
    if dfp_zip.exists():
        bad_lines = []
        with zipfile.ZipFile(dfp_zip) as zf:
            for name in zf.namelist():
                if name.lower().endswith("dfp_cia_aberta_dfc_mi_con_2024.csv"):
                    with zf.open(name) as raw:
                        text = io.TextIOWrapper(raw, encoding="latin-1")
                        header = text.readline().strip().split(";")
                        idx_cd = header.index("CD_CONTA")
                        idx_ds = header.index("DS_CONTA")
                        for line in text:
                            parts = line.split(";")
                            if len(parts) <= max(idx_cd, idx_ds):
                                continue
                            cd = parts[idx_cd].strip()
                            ds = parts[idx_ds].strip().lower()
                            if cd.startswith("6.03.") and ingest._cvm_is_dividend(ds):
                                if any(k in ds for k in ("empréstimo", "emprestimo", "financiamento", "arrendamento", "debênture", "debenture", "mútuo", "mutuo")):
                                    bad_lines.append((cd, ds))
        assert len(bad_lines) == 0, f"CVM DFP 2024 DFC_MI has {len(bad_lines)} financial-interest lines accepted as dividends: {bad_lines[:5]}"

    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        n, nodiv = con.execute(
            """
            WITH a AS (SELECT ticker, dividends_paid FROM (
                SELECT *, ROW_NUMBER() OVER (PARTITION BY ticker ORDER BY period_end DESC) rn
                FROM v_pit_financial_periods WHERE rebalance_date = DATE '2025-04-30' AND market = 'BR' AND period_type = 'ANNUAL')
                WHERE rn = 1 AND dividends_paid > 0)
            SELECT COUNT(*), SUM(CASE WHEN s.dividend_yield_ttm IS NULL OR s.dividend_yield_ttm = 0 THEN 1 ELSE 0 END)
            FROM a INNER JOIN v_pit_market_snapshots s ON s.ticker = a.ticker AND s.rebalance_date = DATE '2025-04-30'
            """
        ).fetchone()
    finally:
        con.close()
    assert n > 0 and nodiv / n <= 0.15, (
        f"{nodiv}/{n} ({100*nodiv/n:.1f}%) Yahoo-covered B3 issuers report dividends_paid>0 while Yahoo shows no TTM dividend"
    )


def test_audit4_10_scoring_engine_version_not_bumped_after_v7() -> None:
    """MÉDIO: SCORING_ENGINE_VERSION is still 6 although the scoring changed in v7/e15c320;
    LynchScreenerApp.migrateScoringIfNeeded skips rescoreAll when stored version >= 6."""
    import re

    src = (BACKTEST_DIR.parent / "engine" / "src" / "main" / "kotlin" / "com" / "lynchscreener" / "domain" / "LynchScoringEngine.kt").read_text(encoding="utf-8")
    ver = int(re.search(r"SCORING_ENGINE_VERSION\s*=\s*(\d+)", src).group(1))
    assert ver >= 7, f"SCORING_ENGINE_VERSION={ver}: installed apps keep v6 scores after upgrading to the v7 engine"
