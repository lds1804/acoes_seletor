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
    without ESCALA_MOEDA; neither CvmStreamParser nor backtest/ingest.py normalizes this,
    causing 78 B3 issuers on 2025-04-30 (including #1 BOBR4 and #3 MILS3) to have
    MarketCap/Revenue < 0.05 (1,000x understated MarketCap and fake EV/EBIT ~ 1x).
    """
    con = duckdb.connect(str(BACKTEST_DIR / "lynch_pit.duckdb"), read_only=True)
    try:
        corrupted = con.execute(
            """
            SELECT ticker, period_end_shares, revenue, as_traded_price, (as_traded_price * period_end_shares) AS mcap
            FROM (
                SELECT p.ticker, p.period_end_shares, p.revenue, s.as_traded_price,
                       ROW_NUMBER() OVER (PARTITION BY p.ticker ORDER BY p.period_end DESC) AS rn
                FROM v_pit_financial_periods p
                JOIN v_pit_market_snapshots s
                  ON s.rebalance_date = p.rebalance_date AND s.ticker = p.ticker
                WHERE p.rebalance_date = DATE '2025-04-30' AND p.market = 'BR'
                  AND p.period_type = 'ANNUAL' AND p.period_end >= DATE '2023-01-01'
                  AND p.period_end_shares IS NOT NULL AND p.revenue > 1e8
            )
            WHERE rn = 1 AND (as_traded_price * period_end_shares) / revenue < 0.05
            """
        ).fetchall()
    finally:
        con.close()
    assert len(corrupted) == 0, (
        f"Found {len(corrupted)} B3 issuers on 2025-04-30 with MarketCap/Revenue < 0.05 "
        f"(1000x composicao_capital share-scale bug), e.g. {corrupted[:5]}"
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
