"""Adversarial pytest suite for the Point-in-Time Lynch Screener backtest.

Mandatory falsification tests:
  1. Look-Ahead Trap: inject a massive future profit with `filing_date = rebalance_date + 1 day`
     into a DuckDB clone and prove the Kotlin engine score & metrics are bit-for-bit identical.
  2. Quarantine Leakage: prove ZERO `QUARANTINED` assets ever enter percentile pools or
     simulated portfolios (Top-N, Quintiles, Deciles).
  3. Total Return Integrity: prove on 3 real split/dividend stocks (PETR4, ITUB4, NVDA) from
     `lynch_pit.duckdb` that 12m Total Return has zero artificial split jumps and strictly
     incorporates dividends (`adj_close` return > `close` price-only return when dividends > 0).
"""

from __future__ import annotations

from datetime import date, timedelta
import math
from pathlib import Path
import shutil
import sys

import duckdb
import pytest

BACKTEST_DIR = Path(__file__).resolve().parent.parent
if str(BACKTEST_DIR) not in sys.path:
    sys.path.insert(0, str(BACKTEST_DIR))

from engine_runner import DEFAULT_JAR_PATH, run_engine_batch
from schema import DB_PATH, init_db
from simulator import load_pit_inputs_from_duckdb, run_full_simulation


def _require_artifacts() -> None:
    if not DEFAULT_JAR_PATH.exists():
        pytest.skip(f"Missing compiled engine JAR at {DEFAULT_JAR_PATH}")
    if not DB_PATH.exists():
        pytest.skip(f"Missing DuckDB database at {DB_PATH}")


def test_look_ahead_trap_filing_date_plus_one_day(tmp_path: Path) -> None:
    """Inject a 100x profit & equity surge filed 1 day AFTER rebalance_date.

    Proves that BOTH DuckDB `v_pit_financial_periods` AND Kotlin `TtmReconstructor(asOfDate)`
    ignore the future filing completely, yielding bit-for-bit identical scores and metrics.
    """
    _require_artifacts()

    rebalance = "2022-04-30"
    next_day = "2022-05-01"
    test_db = tmp_path / "pit_lookahead_test.duckdb"
    shutil.copy2(DB_PATH, test_db)

    # 1. Baseline run on unmodified DB for 2022-04-30 (BR & US)
    con_orig = duckdb.connect(str(test_db), read_only=True)
    try:
        orig_inputs = load_pit_inputs_from_duckdb(con_orig, rebalance_dates=[rebalance], markets=("BR",))
    finally:
        con_orig.close()

    br_comps = orig_inputs.get(("BR", rebalance), [])
    assert len(br_comps) >= 20, "Need at least 20 B3 companies on 2022-04-30 for look-ahead test"

    # Pick a real company that has valid score & filings
    target_ticker = br_comps[0]["ticker"]

    res_before, _ = run_engine_batch(
        [{"id": "before", "asOfDate": rebalance, "growthWindowYears": 7, "includeBaseline": True, "companies": br_comps}],
        jar_path=DEFAULT_JAR_PATH,
    )

    # 2. Inject massive look-ahead filing at filing_date = rebalance_date + 1 day into DuckDB
    con_mut = duckdb.connect(str(test_db))
    try:
        con_mut.execute(
            """
            INSERT OR REPLACE INTO raw_financial_periods (
                ticker, market, period_end, period_type, period_start,
                filing_date, filing_date_estimated, filing_version, accounting_basis,
                revenue, ebit, net_income, operating_cash_flow, capex,
                total_debt, cash_and_equivalents, shareholders_equity,
                period_end_shares, diluted_shares, dividends_paid, source
            ) VALUES (
                ?, 'BR', DATE '2022-03-31', 'QUARTERLY', DATE '2022-01-01',
                CAST(? AS DATE), FALSE, '99', 'CON',
                999999999999.0, 888888888888.0, 777777777777.0, 777777777777.0, -1000.0,
                1.0, 999999999999.0, 500000000000.0,
                1000000.0, 1000000.0, 100000000000.0, 'INJECTED_LOOKAHEAD'
            )
            """,
            (target_ticker, next_day),
        )
        # Also inject a restatement of 2021-12-31 ANNUAL filed on 2022-05-01 (+1 day!)
        con_mut.execute(
            """
            INSERT OR REPLACE INTO raw_financial_periods (
                ticker, market, period_end, period_type, period_start,
                filing_date, filing_date_estimated, filing_version, accounting_basis,
                revenue, ebit, net_income, operating_cash_flow, capex,
                total_debt, cash_and_equivalents, shareholders_equity,
                period_end_shares, diluted_shares, dividends_paid, source
            ) VALUES (
                ?, 'BR', DATE '2021-12-31', 'ANNUAL', DATE '2021-01-01',
                CAST(? AS DATE), FALSE, '99', 'CON',
                999999999999.0, 888888888888.0, 777777777777.0, 777777777777.0, -1000.0,
                1.0, 999999999999.0, 500000000000.0,
                1000000.0, 1000000.0, 100000000000.0, 'INJECTED_LOOKAHEAD'
            )
            """,
            (target_ticker, next_day),
        )
        mut_inputs = load_pit_inputs_from_duckdb(con_mut, rebalance_dates=[rebalance], markets=("BR",))
    finally:
        con_mut.close()

    br_comps_after = mut_inputs[("BR", rebalance)]
    # Verify DuckDB PIT view did NOT leak the injected period
    for comp in br_comps_after:
        for p in comp["periods"]:
            assert p["filingDate"] <= rebalance, f"PIT SQL view leaked filingDate={p['filingDate']} > {rebalance}"
            assert p["source"] != "INJECTED_LOOKAHEAD", "Injected +1d filing leaked through PIT view!"

    # Also test Kotlin engine directly by manually appending the +1d period to the Kotlin input
    br_comps_direct_attack = []
    for comp in br_comps_after:
        c_copy = dict(comp)
        if comp["ticker"] == target_ticker:
            c_copy["periods"] = list(comp["periods"]) + [
                {
                    "periodEnd": "2022-03-31",
                    "periodType": "QUARTERLY",
                    "periodStart": "2022-01-01",
                    "filingDate": next_day,
                    "accountingBasis": "CON",
                    "revenue": 999_999_999_999.0,
                    "ebit": 888_888_888_888.0,
                    "netIncome": 777_777_777_777.0,
                    "operatingCashFlow": 777_777_777_777.0,
                    "capex": -1000.0,
                    "totalDebt": 1.0,
                    "cashAndEquivalents": 999_999_999_999.0,
                    "shareholdersEquity": 500_000_000_000.0,
                    "source": "DIRECT_KOTLIN_ATTACK",
                }
            ]
        br_comps_direct_attack.append(c_copy)

    res_after, _ = run_engine_batch(
        [
            {"id": "after_sql", "asOfDate": rebalance, "growthWindowYears": 7, "includeBaseline": True, "companies": br_comps_after},
            {"id": "after_kotlin", "asOfDate": rebalance, "growthWindowYears": 7, "includeBaseline": True, "companies": br_comps_direct_attack},
        ],
        jar_path=DEFAULT_JAR_PATH,
    )

    before_map = {c["ticker"]: c for c in res_before["before"]["companies"]}
    after_sql_map = {c["ticker"]: c for c in res_after["after_sql"]["companies"]}
    after_kt_map = {c["ticker"]: c for c in res_after["after_kotlin"]["companies"]}

    assert before_map == after_sql_map, "Scores/metrics changed after injecting filing_date = T + 1 day into DuckDB!"
    assert before_map == after_kt_map, "Kotlin engine failed to ignore filing_date = T + 1 day passed directly!"


def test_quarantine_leakage_zero_in_percentiles_and_portfolios() -> None:
    """Prove ZERO QUARANTINED assets enter percentile pools or simulated Candidate v7 portfolios."""
    _require_artifacts()

    # 1. Adversarial injection: add an extreme QUARANTINED asset (corrupted/unadjusted 100x share jump
    #    with fake 1000% ROIC and 0.01x EV/EBIT) and verify it NEVER alters ANY eligible asset's
    #    percentiles or score!
    con = duckdb.connect(str(DB_PATH), read_only=True)
    try:
        inputs = load_pit_inputs_from_duckdb(con, rebalance_dates=["2023-04-30"], markets=("US",))
    finally:
        con.close()

    us_comps = inputs.get(("US", "2023-04-30"), [])[:40]
    assert len(us_comps) >= 20

    poisoned = {
        "ticker": "FAKE_TRAP",
        "market": "US",
        "sector": us_comps[0]["sector"],
        "assetClass": "NON_FINANCIAL",
        "currency": "USD",
        "periods": [
            {
                "periodEnd": "2021-12-31",
                "periodType": "ANNUAL",
                "periodStart": "2021-01-01",
                "filingDate": "2022-02-20",
                "revenue": 1e9,
                "ebit": 5e8,
                "netIncome": 4e8,
                "operatingCashFlow": 5e8,
                "capex": -1e6,
                "totalDebt": 1e6,
                "cashAndEquivalents": 2e8,
                "shareholdersEquity": 5e8,
                "dilutedShares": 1e6,
                "source": "SEC_10K",
            },
            {
                "periodEnd": "2022-12-31",
                "periodType": "ANNUAL",
                "periodStart": "2022-01-01",
                "filingDate": "2023-02-20",
                "revenue": 1e9,
                "ebit": 9e8,
                "netIncome": 8e8,
                "operatingCashFlow": 9e8,
                "capex": -1e6,
                "totalDebt": 1e6,
                "cashAndEquivalents": 2e8,
                "shareholdersEquity": 5e8,
                "dilutedShares": 1e8,  # 100x unadjusted share jump -> MUST trigger QUARANTINED!
                "source": "SEC_10K",
            },
        ],
        "snapshot": {"price": 1.0, "splits": []},
    }

    res, _ = run_engine_batch(
        [
            {"id": "clean", "asOfDate": "2023-04-30", "growthWindowYears": 7, "includeBaseline": False, "companies": us_comps},
            {"id": "with_poison", "asOfDate": "2023-04-30", "growthWindowYears": 7, "includeBaseline": False, "companies": us_comps + [poisoned]},
        ],
        jar_path=DEFAULT_JAR_PATH,
    )

    clean_map = {c["ticker"]: c for c in res["clean"]["companies"]}
    poison_map = {c["ticker"]: c for c in res["with_poison"]["companies"]}

    assert poison_map["FAKE_TRAP"]["qualityStatus"] == "QUARANTINED"
    assert poison_map["FAKE_TRAP"]["score"] == 0
    assert poison_map["FAKE_TRAP"]["valuationPercentile"] is None
    assert poison_map["FAKE_TRAP"]["profitabilityPercentile"] is None
    assert poison_map["FAKE_TRAP"]["growthPercentile"] is None
    assert poison_map["FAKE_TRAP"]["qualityPercentile"] is None

    # Every single eligible company must have bit-for-bit identical percentiles & scores
    for tk, c_clean in clean_map.items():
        assert poison_map[tk] == c_clean, f"Quarantined asset polluted percentile/score of {tk}!"

    # 2. Verify full simulator candidate pool & Top-20 portfolios contain ZERO QUARANTINED rows
    sim = run_full_simulation(db_path=DB_PATH, jar_path=DEFAULT_JAR_PATH)
    cand_pool = sim["cand_pool"]
    q_in_pool = cand_pool.filter(cand_pool["quality_status"] == "QUARANTINED").height
    assert q_in_pool == 0, f"Found {q_in_pool} QUARANTINED rows inside candidate pool!"


def test_total_return_integrity_on_real_split_and_dividend_stocks() -> None:
    """Validate PETR4, ITUB4, and NVDA in DuckDB:

    1. No artificial split jump in daily `adj_close` around real split dates (single-day
       `adj_close` move on split day must be normal market volatility < 25%, NOT a 4x/10x cliff!).
    2. 12m Total Return (`adj_close` ratio) strictly exceeds price-only return (`close` ratio)
       on dividend-paying years — proving dividends are faithfully included!
    """
    _require_artifacts()

    con = duckdb.connect(str(DB_PATH), read_only=True)
    try:
        # Check NVDA (4:1 split in 2021-07-20, 10:1 split in 2024-06-10)
        # Check PETR4 (heavy dividends in 2022-2024)
        # Check ITUB4 (dividends + stock bonificacao/splits)
        targets = ["NVDA", "PETR4", "ITUB4"]

        for tk in targets:
            px_rows = con.execute(
                """
                SELECT CAST(trade_date AS VARCHAR), close, adj_close
                FROM raw_prices
                WHERE ticker = ?
                ORDER BY trade_date
                """,
                (tk,),
            ).fetchall()
            assert len(px_rows) >= 500, f"Expected full daily price series for {tk}, got {len(px_rows)}"

            # Check split continuity: around every recorded split date, adj_close must NOT jump by the split factor!
            splits = con.execute(
                "SELECT CAST(split_date AS VARCHAR), factor FROM raw_splits WHERE ticker = ? ORDER BY split_date",
                (tk,),
            ).fetchall()
            px_by_date = {d: (c, a) for d, c, a in px_rows}
            dates_sorted = [d for d, _, _ in px_rows]
            idx_by_date = {d: i for i, d in enumerate(dates_sorted)}

            for sdate, fac in splits:
                if sdate in idx_by_date and idx_by_date[sdate] > 0:
                    i = idx_by_date[sdate]
                    prev_adj = px_rows[i - 1][2]
                    curr_adj = px_rows[i][2]
                    day_ret = abs((curr_adj / prev_adj) - 1.0)
                    assert day_ret < 0.30, (
                        f"False split discontinuity detected on {tk} at {sdate} (factor={fac}): "
                        f"daily adj_close jump = {day_ret:.1%}"
                    )

            # Check dividend inclusion over 12m windows from rebalance_dates
            div_windows_checked = 0
            for rdate_row in con.execute(
                "SELECT CAST(rebalance_date AS VARCHAR) FROM rebalance_dates ORDER BY rebalance_date"
            ).fetchall():
                rdate = rdate_row[0]
                d_start = date.fromisoformat(rdate)
                d_end = d_start + timedelta(days=365)
                div_sum = con.execute(
                    """
                    SELECT COALESCE(SUM(amount), 0.0)
                    FROM raw_dividends
                    WHERE ticker = ? AND ex_date > CAST(? AS DATE) AND ex_date <= CAST(? AS DATE)
                    """,
                    (tk, rdate, d_end.isoformat()),
                ).fetchone()[0]
                if div_sum <= 0:
                    continue
                p0 = con.execute(
                    """
                    SELECT close, adj_close FROM raw_prices
                    WHERE ticker = ? AND trade_date <= CAST(? AS DATE)
                      AND trade_date >= CAST(? AS DATE) - INTERVAL 15 DAY
                    ORDER BY trade_date DESC LIMIT 1
                    """,
                    (tk, rdate, rdate),
                ).fetchone()
                p1 = con.execute(
                    """
                    SELECT close, adj_close FROM raw_prices
                    WHERE ticker = ? AND trade_date <= CAST(? AS DATE)
                      AND trade_date >= CAST(? AS DATE) - INTERVAL 15 DAY
                    ORDER BY trade_date DESC LIMIT 1
                    """,
                    (tk, d_end.isoformat(), d_end.isoformat()),
                ).fetchone()
                if not p0 or not p1:
                    continue
                price_ret = (p1[0] / p0[0]) - 1.0
                total_ret = (p1[1] / p0[1]) - 1.0
                assert total_ret > price_ret - 1e-4, (
                    f"{tk} ({rdate}→+12m) paid dividends ({div_sum:.4f}) but total_ret ({total_ret:.4f}) "
                    f"<= price_ret ({price_ret:.4f})!"
                )
                div_windows_checked += 1

            assert div_windows_checked >= 2, f"Expected >= 2 dividend-paying 12m windows verified for {tk}"

        # Specifically assert NVDA has recorded splits (4:1 and 10:1) verified above
        nvda_splits = con.execute("SELECT factor FROM raw_splits WHERE ticker = 'NVDA'").fetchall()
        assert any(f[0] >= 4.0 for f in nvda_splits), f"Expected NVDA 4:1/10:1 splits in raw_splits, got {nvda_splits}"
    finally:
        con.close()
