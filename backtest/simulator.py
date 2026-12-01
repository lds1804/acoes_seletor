"""Point-in-Time Backtest & Falsification Simulator for Lynch Screener.

Runs Candidate v7 (DataQualityGate + 4-pillar continuous percentile CrossSectionalScorer)
side-by-side against Baseline v6 (legacy PEGY/ROE threshold engine) using the EXACT
compiled Kotlin production bytecode via `engine_runner.run_engine_batch`.

Anti-overfitting discipline:
  - Fixed Diagnostic (2016–2020) vs. Locked Holdout (2021–2025) split.
  - Identical parameters across B3 and S&P 500 (zero market-specific tuning).
  - Zero post-hoc weight/threshold tuning.
"""

from __future__ import annotations

from collections import defaultdict
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
import math
from pathlib import Path
import time
from typing import Any

import duckdb
import numpy as np
import polars as pl
from scipy import stats

from engine_runner import DEFAULT_JAR_PATH, run_engine_batch
from schema import DB_PATH, REBALANCE_SCHEDULE

MARKETS = ("BR", "US")
BENCHMARK_BY_MARKET = {
    "BR": ("^BVSP", "BOVA11.SA"),
    "US": ("^GSPC", "SPY"),
}
PLATEAU_WINDOWS = (4, 5, 6, 7)
PLATEAU_TOP_NS = (10, 20, 30)
MIN_DAILY_FIN_VOL = 1_000_000.0  # Investability floor: >= 1M/day in local currency (BRL or USD), 60d avg PIT


def _clean_float(v: Any) -> float | None:
    if v is None:
        return None
    fv = float(v)
    return fv if math.isfinite(fv) else None


def load_pit_inputs_from_duckdb(
    con: duckdb.DuckDBPyConnection,
    rebalance_dates: list[str] | None = None,
    markets: tuple[str, ...] = MARKETS,
) -> dict[tuple[str, str], list[dict[str, Any]]]:
    """Build strict Point-in-Time `CompanyInputDto` lists from DuckDB PIT views.

    STRICT PIT GUARANTEE:
      - Periods are queried ONLY from `v_pit_financial_periods` (`filing_date <= rebalance_date`).
      - Prices & DY are queried ONLY from `v_pit_market_snapshots` (`trade_date <= rebalance_date`).
      - Splits passed to the engine are filtered strictly to `split_date <= rebalance_date`.
    """
    dates = rebalance_dates or [d for d, _ in REBALANCE_SCHEDULE]
    date_set = set(dates)
    mkt_set = set(markets)

    # 1. Company metadata
    comp_meta: dict[str, dict[str, Any]] = {}
    for row in con.execute(
        "SELECT ticker, market, name, sector, industry, asset_class, currency FROM raw_companies"
    ).fetchall():
        tk, mkt, name, sector, industry, ac, curr = row
        if mkt in mkt_set:
            comp_meta[tk] = {
                "ticker": tk,
                "market": mkt,
                "name": name,
                "sector": sector,
                "industry": industry,
                "assetClass": ac,
                "currency": curr,
            }

    # 2. All splits (filtered strictly <= rebalance_date per date below)
    splits_by_ticker: dict[str, list[tuple[str, float]]] = defaultdict(list)
    for tk, sdate, fac in con.execute(
        "SELECT ticker, CAST(split_date AS VARCHAR), factor FROM raw_splits ORDER BY ticker, split_date"
    ).fetchall():
        if fac and math.isfinite(fac) and fac > 0:
            splits_by_ticker[tk].append((sdate, float(fac)))

    # 3. PIT market snapshots (trade_date <= rebalance_date, as_traded_price adjusted for future splits)
    snaps: dict[tuple[str, str], dict[str, Any]] = {}
    for row in con.execute(
        """
        SELECT CAST(rebalance_date AS VARCHAR), ticker, market,
               as_traded_price, dividend_yield_ttm
        FROM v_pit_market_snapshots
        """
    ).fetchall():
        rdate, tk, mkt, px, dy = row
        if rdate in date_set and mkt in mkt_set:
            snaps[(rdate, tk)] = {
                "price": _clean_float(px),
                "dividendYieldTtm": _clean_float(dy),
            }

    # 4. PIT financial periods (STRICTLY filing_date <= rebalance_date via v_pit_financial_periods)
    # Strip None fields so JSON payload is ~65% smaller (Kotlin DTOs default optional fields to null).
    periods_by_date_tk: dict[tuple[str, str], list[dict[str, Any]]] = defaultdict(list)
    _OPT_FIELDS = (
        ("periodStart", 5),
        ("filingVersion", 7),
        ("revenue", 9),
        ("ebit", 10),
        ("netIncome", 11),
        ("operatingCashFlow", 12),
        ("capex", 13),
        ("stockBasedCompensation", 14),
        ("totalDebt", 15),
        ("cashAndEquivalents", 16),
        ("shareholdersEquity", 17),
        ("minorityInterest", 18),
        ("periodEndShares", 19),
        ("dilutedShares", 20),
        ("dividendsPaid", 21),
        ("taxExpense", 22),
        ("pretaxIncome", 23),
    )
    for row in con.execute(
        """
        SELECT
            CAST(rebalance_date AS VARCHAR),
            ticker,
            market,
            CAST(period_end AS VARCHAR),
            period_type,
            CAST(period_start AS VARCHAR),
            CAST(filing_date AS VARCHAR),
            filing_version,
            accounting_basis,
            revenue, ebit, net_income, operating_cash_flow, capex,
            stock_based_compensation, total_debt, cash_and_equivalents,
            shareholders_equity, minority_interest, period_end_shares,
            diluted_shares, dividends_paid, tax_expense, pretax_income, source
        FROM v_pit_financial_periods
        WHERE (period_type = 'ANNUAL' AND period_end >= rebalance_date - INTERVAL 11 YEAR)
           OR (period_type = 'QUARTERLY' AND period_end >= rebalance_date - INTERVAL 4 YEAR)
        ORDER BY rebalance_date, ticker, period_end
        """
    ).fetchall():
        rdate = row[0]
        tk = row[1]
        mkt = row[2]
        if rdate not in date_set or mkt not in mkt_set:
            continue
        p_dict: dict[str, Any] = {
            "periodEnd": row[3],
            "periodType": row[4],
            "filingDate": row[6],
            "accountingBasis": row[8] or "CON",
            "source": row[24] or "UNKNOWN",
        }
        for key_name, col_idx in _OPT_FIELDS:
            val = row[col_idx]
            if val is not None:
                if col_idx >= 9:
                    fv = _clean_float(val)
                    if fv is not None:
                        p_dict[key_name] = fv
                else:
                    p_dict[key_name] = val
        periods_by_date_tk[(rdate, tk)].append(p_dict)

    # Assemble per (market, rebalance_date)
    grouped: dict[tuple[str, str], list[dict[str, Any]]] = defaultdict(list)
    for (rdate, tk), plist in periods_by_date_tk.items():
        meta = comp_meta.get(tk)
        if not meta:
            continue
        mkt = meta["market"]
        snap = snaps.get((rdate, tk), {})
        pit_splits = [
            {"date": sd, "factor": fac}
            for sd, fac in splits_by_ticker.get(tk, ())
            if sd <= rdate
        ]
        grouped[(mkt, rdate)].append(
            {
                "ticker": tk,
                "market": mkt,
                "sector": meta["sector"],
                "industry": meta["industry"],
                "assetClass": meta["assetClass"],
                "currency": meta["currency"],
                "periods": plist,
                "snapshot": {
                    "price": snap.get("price"),
                    "dividendYieldTtm": snap.get("dividendYieldTtm"),
                    "splits": pit_splits,
                },
            }
        )

    return grouped


def load_outcomes_and_benchmarks(con: duckdb.DuckDBPyConnection) -> tuple[pl.DataFrame, pl.DataFrame, pl.DataFrame, pl.DataFrame]:
    """Load forward Total Returns, Operational Blowups, Survivorship Coverage, and Benchmarks."""
    ret_rows = con.execute(
        """
        SELECT CAST(r.rebalance_date AS VARCHAR) AS rebalance_date,
               r.ticker, r.market, r.return_12m, r.return_24m,
               CAST(r.entry_date AS VARCHAR) AS entry_date,
               r.entry_adj_close, r.exit_12m_adj_close,
               s.avg_daily_fin_vol_60d
        FROM v_forward_total_returns r
        LEFT JOIN v_pit_market_snapshots s
          ON s.rebalance_date = r.rebalance_date AND s.ticker = r.ticker
        """
    ).fetchall()
    ret_df = pl.DataFrame(
        ret_rows,
        schema={
            "rebalance_date": pl.Utf8,
            "ticker": pl.Utf8,
            "market": pl.Utf8,
            "return_12m": pl.Float64,
            "return_24m": pl.Float64,
            "entry_date": pl.Utf8,
            "entry_adj_close": pl.Float64,
            "exit_12m_adj_close": pl.Float64,
            "avg_daily_fin_vol_60d": pl.Float64,
        },
        orient="row",
    )

    blow_rows = con.execute(
        """
        SELECT CAST(rebalance_date AS VARCHAR) AS rebalance_date,
               ticker, market, ebit_change_t1, ni_change_t1, is_operational_blowup
        FROM v_operational_blowups
        """
    ).fetchall()
    blow_df = pl.DataFrame(
        blow_rows,
        schema={
            "rebalance_date": pl.Utf8,
            "ticker": pl.Utf8,
            "market": pl.Utf8,
            "ebit_change_t1": pl.Float64,
            "ni_change_t1": pl.Float64,
            "is_operational_blowup": pl.Boolean,
        },
        orient="row",
    )

    cov_rows = con.execute(
        """
        SELECT CAST(rebalance_date AS VARCHAR) AS rebalance_date,
               market, issuers_with_filings, issuers_with_entry_price,
               missing_entry_price_count, issuers_with_12m_return,
               disappeared_during_12m_count, issuers_with_t1_filing_audit
        FROM v_survivorship_coverage
        """
    ).fetchall()
    cov_df = pl.DataFrame(
        cov_rows,
        schema=[
            "rebalance_date",
            "market",
            "issuers_with_filings",
            "issuers_with_entry_price",
            "missing_entry_price_count",
            "issuers_with_12m_return",
            "disappeared_during_12m_count",
            "issuers_with_t1_filing_audit",
        ],
        orient="row",
    )

    # Benchmark 12m & 24m Total Returns per rebalance_date
    bm_rows = con.execute(
        """
        WITH base AS (
            SELECT r.rebalance_date, b.symbol, b.market, b.adj_close AS entry_px,
                   ROW_NUMBER() OVER (PARTITION BY r.rebalance_date, b.symbol ORDER BY b.trade_date DESC) AS rn
            FROM rebalance_dates r
            JOIN raw_benchmarks b
              ON b.trade_date <= r.rebalance_date
             AND b.trade_date >= r.rebalance_date - INTERVAL 15 DAY
             AND b.adj_close > 0
        ),
        b0 AS (SELECT * FROM base WHERE rn = 1),
        b12 AS (
            SELECT b0.rebalance_date, b0.symbol, b.adj_close AS px12,
                   ROW_NUMBER() OVER (PARTITION BY b0.rebalance_date, b0.symbol ORDER BY b.trade_date DESC) AS rn
            FROM b0
            JOIN raw_benchmarks b
              ON b.symbol = b0.symbol
             AND b.trade_date <= b0.rebalance_date + INTERVAL 365 DAY
             AND b.trade_date >= b0.rebalance_date + INTERVAL 350 DAY
             AND b.adj_close > 0
        ),
        b24 AS (
            SELECT b0.rebalance_date, b0.symbol, b.adj_close AS px24,
                   ROW_NUMBER() OVER (PARTITION BY b0.rebalance_date, b0.symbol ORDER BY b.trade_date DESC) AS rn
            FROM b0
            JOIN raw_benchmarks b
              ON b.symbol = b0.symbol
             AND b.trade_date <= b0.rebalance_date + INTERVAL 730 DAY
             AND b.trade_date >= b0.rebalance_date + INTERVAL 715 DAY
             AND b.adj_close > 0
        )
        SELECT CAST(b0.rebalance_date AS VARCHAR) AS rebalance_date,
               b0.market, b0.symbol,
               CASE WHEN b12.px12 IS NOT NULL THEN (b12.px12 / b0.entry_px) - 1.0 ELSE NULL END AS return_12m,
               CASE WHEN b24.px24 IS NOT NULL THEN (b24.px24 / b0.entry_px) - 1.0 ELSE NULL END AS return_24m
        FROM b0
        LEFT JOIN b12 ON b12.rebalance_date = b0.rebalance_date AND b12.symbol = b0.symbol AND b12.rn = 1
        LEFT JOIN b24 ON b24.rebalance_date = b0.rebalance_date AND b24.symbol = b0.symbol AND b24.rn = 1
        ORDER BY b0.market, b0.symbol, b0.rebalance_date
        """
    ).fetchall()
    bm_df = pl.DataFrame(
        bm_rows,
        schema={
            "rebalance_date": pl.Utf8,
            "market": pl.Utf8,
            "symbol": pl.Utf8,
            "return_12m": pl.Float64,
            "return_24m": pl.Float64,
        },
        orient="row",
    )

    return ret_df, blow_df, cov_df, bm_df


def _compound_cagr(annual_returns: list[float]) -> tuple[float | None, float | None]:
    clean = [r for r in annual_returns if r is not None and math.isfinite(r)]
    if not clean:
        return None, None
    cum = 1.0
    for r in clean:
        cum *= (1.0 + r)
    if cum <= 0:
        return -1.0, cum - 1.0
    cagr = (cum ** (1.0 / len(clean))) - 1.0
    return cagr, cum - 1.0


def _spearman_safe(scores: np.ndarray, rets: np.ndarray) -> tuple[float | None, float | None]:
    if len(scores) < 5 or np.std(scores) == 0 or np.std(rets) == 0:
        return None, None
    res = stats.spearmanr(scores, rets)
    rho = float(res.statistic)
    pval = float(res.pvalue)
    return (rho if math.isfinite(rho) else None), (pval if math.isfinite(pval) else None)


def _compute_bucket_ladder(
    df: pl.DataFrame,
    score_col: str,
    ret_col: str,
    n_buckets: int,
) -> dict[int, float | None]:
    """Compute equal-weight average return per score bucket (1=lowest .. n_buckets=highest) across years."""
    per_bucket_annual: dict[int, list[float]] = defaultdict(list)
    for (rdate,), grp in df.group_by(["rebalance_date"], maintain_order=True):
        sub = grp.filter(pl.col(score_col).is_not_null() & pl.col(ret_col).is_not_null())
        if sub.height < n_buckets * 2:
            continue
        # Rank ascending with deterministic ticker tiebreak
        ordered = sub.sort([score_col, "ticker"])
        n = ordered.height
        rets = ordered[ret_col].to_list()
        for b in range(n_buckets):
            lo = int(b * n / n_buckets)
            hi = int((b + 1) * n / n_buckets)
            chunk = rets[lo:hi]
            if chunk:
                per_bucket_annual[b + 1].append(float(np.mean(chunk)))
    return {
        b: (float(np.mean(per_bucket_annual[b])) if per_bucket_annual[b] else None)
        for b in range(1, n_buckets + 1)
    }


def _compute_ic_stats(df: pl.DataFrame, score_col: str, ret_col: str) -> dict[str, Any]:
    ics: list[float] = []
    per_year: dict[str, float | None] = {}
    for (rdate,), grp in df.sort("rebalance_date").group_by(["rebalance_date"], maintain_order=True):
        sub = grp.filter(pl.col(score_col).is_not_null() & pl.col(ret_col).is_not_null())
        if sub.height < 10:
            per_year[rdate] = None
            continue
        rho, _ = _spearman_safe(sub[score_col].to_numpy(), sub[ret_col].to_numpy())
        per_year[rdate] = rho
        if rho is not None:
            ics.append(rho)
    if not ics:
        return {"mean_ic": None, "median_ic": None, "pos_pct": None, "t_stat": None, "p_val": None, "n_years": 0, "per_year": per_year}
    arr = np.array(ics, dtype=float)
    mean_ic = float(np.mean(arr))
    med_ic = float(np.median(arr))
    pos_pct = float(np.mean(arr > 0.0))
    if len(arr) >= 2 and np.std(arr, ddof=1) > 0:
        t_stat, p_val = stats.ttest_1samp(arr, 0.0)
        t_stat = float(t_stat)
        p_val = float(p_val)
    else:
        t_stat, p_val = None, None
    return {
        "mean_ic": mean_ic,
        "median_ic": med_ic,
        "pos_pct": pos_pct,
        "t_stat": t_stat,
        "p_val": p_val,
        "n_years": len(ics),
        "per_year": per_year,
    }


def _select_top_n_yearly(
    df: pl.DataFrame,
    score_col: str,
    top_n: int,
    exclude_tickers: set[str] | None = None,
) -> pl.DataFrame:
    """Select Top-N stocks per rebalance_date deterministically (higher score, tiebreak ticker)."""
    work = df.filter(pl.col(score_col).is_not_null())
    if exclude_tickers:
        work = work.filter(~pl.col("ticker").is_in(list(exclude_tickers)))
    parts = []
    for (_,), grp in work.sort("rebalance_date").group_by(["rebalance_date"], maintain_order=True):
        parts.append(grp.sort([score_col, "ticker"], descending=[True, False]).head(top_n))
    return pl.concat(parts) if parts else work.head(0)


def _portfolio_summary(top_df: pl.DataFrame, ret_col: str = "return_12m") -> dict[str, Any]:
    annual_rets: list[tuple[str, float, int]] = []
    for (rdate,), grp in top_df.sort("rebalance_date").group_by(["rebalance_date"], maintain_order=True):
        valid = grp.filter(pl.col(ret_col).is_not_null())
        if valid.height == 0:
            continue
        annual_rets.append((rdate, float(valid[ret_col].mean()), valid.height))
    vals = [r for _, r, _ in annual_rets]
    cagr, cum = _compound_cagr(vals)
    blow_sub = top_df.filter(pl.col("is_operational_blowup").is_not_null())
    blow_rate = float(blow_sub["is_operational_blowup"].mean()) if blow_sub.height > 0 else None
    dd30_sub = top_df.filter(pl.col(ret_col).is_not_null())
    dd30_rate = float((dd30_sub[ret_col] < -0.30).mean()) if dd30_sub.height > 0 else None
    return {
        "n_years": len(vals),
        "cagr": cagr,
        "cum_return": cum,
        "mean_annual": float(np.mean(vals)) if vals else None,
        "worst_year": min(vals) if vals else None,
        "best_year": max(vals) if vals else None,
        "blowup_rate": blow_rate,
        "blowup_n": blow_sub.height,
        "dd30_rate": dd30_rate,
        "by_year": {d: r for d, r, _ in annual_rets},
    }


def run_full_simulation(
    db_path: Path = DB_PATH,
    jar_path: Path = DEFAULT_JAR_PATH,
) -> dict[str, Any]:
    """Run complete 10-year PIT backtest & falsification audit (target: < 10s)."""
    t_start = time.perf_counter()
    con = duckdb.connect(str(db_path), read_only=True)
    try:
        t0 = time.perf_counter()
        grouped_inputs = load_pit_inputs_from_duckdb(con)
        ret_df, blow_df, cov_df, bm_df = load_outcomes_and_benchmarks(con)
        comp_names = dict(con.execute("SELECT ticker, name FROM raw_companies").fetchall())
        t_load = time.perf_counter() - t0
    finally:
        con.close()

    window_by_date = dict(REBALANCE_SCHEDULE)

    # Partition by market (BR and US in 2 parallel JVMs, each parsing its 10y JSON ONCE
    # and running all 4 growth windows in-memory) so total audit finishes in < 10 seconds.
    requests_by_mkt: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for mkt in MARKETS:
        for rdate, _ in REBALANCE_SCHEDULE:
            comps = grouped_inputs.get((mkt, rdate), [])
            if not comps:
                continue
            requests_by_mkt[mkt].append(
                {
                    "id": f"{mkt}|{rdate}",
                    "asOfDate": rdate,
                    "growthWindowYears": 7,
                    "extraGrowthWindows": [4, 5, 6],
                    "includeBaseline": True,
                    "companies": comps,
                }
            )

    t_jvm_0 = time.perf_counter()
    results_by_id: dict[str, dict[str, Any]] = {}
    with ThreadPoolExecutor(max_workers=2) as pool:
        futs = [pool.submit(run_engine_batch, reqs, jar_path) for reqs in requests_by_mkt.values()]
        for fut in futs:
            part_res, _ = fut.result()
            results_by_id.update(part_res)
    t_jvm = time.perf_counter() - t_jvm_0

    # Flatten results into Polars DataFrames (main w=7 and plateau w=4..7)
    main_rows: list[dict[str, Any]] = []
    plateau_rows: list[dict[str, Any]] = []
    kotlin_ms_total = 0.0

    for req_id, resp in results_by_id.items():
        parts = req_id.split("|")
        mkt, rdate = parts[0], parts[1]
        win = int(resp.get("growthWindowYears", 7))
        kotlin_ms_total += float(resp.get("elapsedMs", 0.0))
        wname = window_by_date[rdate]
        for c in resp.get("companies", []):
            if win == 7:
                main_rows.append(
                    {
                        "rebalance_date": rdate,
                        "window_name": wname,
                        "market": mkt,
                        "ticker": c["ticker"],
                        "name": comp_names.get(c["ticker"], ""),
                        "sector": c.get("sector"),
                        "asset_class": c.get("assetClass"),
                        "score_v7": c["score"],
                        "category_v7": c["category"],
                        "quality_status": c["qualityStatus"],
                        "quality_flags": ",".join(c.get("qualityFlags") or []),
                        "val_pct": c.get("valuationPercentile"),
                        "prof_pct": c.get("profitabilityPercentile"),
                        "grow_pct": c.get("growthPercentile"),
                        "qual_pct": c.get("qualityPercentile"),
                        "metric_coverage": c.get("metricCoverage"),
                        "pe": c.get("pe"),
                        "pb": c.get("pb"),
                        "ev_to_ebit": c.get("evToEbit"),
                        "fcf_yield": c.get("fcfYield"),
                        "roic": c.get("roic"),
                        "roe": c.get("roe"),
                        "cash_conv_3y": c.get("cashConversion3y"),
                        "robust_growth": c.get("robustGrowth"),
                        "pegy": c.get("pegy"),
                        "dy_ttm": c.get("dividendYieldTtm"),
                        "net_debt_to_ebit": c.get("netDebtToEbit"),
                        "market_cap": c.get("marketCap"),
                        "score_v6": c.get("baselineScore"),
                        "category_v6": c.get("baselineCategory"),
                        "v6_disqualified": c.get("baselineDisqualified"),
                    }
                )
            plateau_rows.append(
                {
                    "rebalance_date": rdate,
                    "window_name": wname,
                    "market": mkt,
                    "growth_window": win,
                    "ticker": c["ticker"],
                    "score_v7": c["score"],
                    "quality_status": c["qualityStatus"],
                }
            )

    main_schema = {
        "rebalance_date": pl.Utf8,
        "window_name": pl.Utf8,
        "market": pl.Utf8,
        "ticker": pl.Utf8,
        "name": pl.Utf8,
        "sector": pl.Utf8,
        "asset_class": pl.Utf8,
        "score_v7": pl.Int64,
        "category_v7": pl.Utf8,
        "quality_status": pl.Utf8,
        "quality_flags": pl.Utf8,
        "val_pct": pl.Float64,
        "prof_pct": pl.Float64,
        "grow_pct": pl.Float64,
        "qual_pct": pl.Float64,
        "metric_coverage": pl.Float64,
        "pe": pl.Float64,
        "pb": pl.Float64,
        "ev_to_ebit": pl.Float64,
        "fcf_yield": pl.Float64,
        "roic": pl.Float64,
        "roe": pl.Float64,
        "cash_conv_3y": pl.Float64,
        "robust_growth": pl.Float64,
        "pegy": pl.Float64,
        "dy_ttm": pl.Float64,
        "net_debt_to_ebit": pl.Float64,
        "market_cap": pl.Float64,
        "score_v6": pl.Int64,
        "category_v6": pl.Utf8,
        "v6_disqualified": pl.Boolean,
    }
    main_df = pl.DataFrame(main_rows, schema=main_schema)
    main_df = main_df.join(ret_df, on=["rebalance_date", "ticker", "market"], how="left")
    main_df = main_df.join(blow_df, on=["rebalance_date", "ticker", "market"], how="left")

    plateau_schema = {
        "rebalance_date": pl.Utf8,
        "window_name": pl.Utf8,
        "market": pl.Utf8,
        "growth_window": pl.Int64,
        "ticker": pl.Utf8,
        "score_v7": pl.Int64,
        "quality_status": pl.Utf8,
    }
    plateau_df = pl.DataFrame(plateau_rows, schema=plateau_schema)
    plateau_df = plateau_df.join(
        ret_df.select(["rebalance_date", "ticker", "market", "return_12m", "return_24m", "avg_daily_fin_vol_60d"]),
        on=["rebalance_date", "ticker", "market"],
        how="left",
    )
    plateau_df = plateau_df.join(
        blow_df.select(["rebalance_date", "ticker", "market", "is_operational_blowup"]),
        on=["rebalance_date", "ticker", "market"],
        how="left",
    )

    # STRICT QUARANTINE + INVESTABLE LIQUIDITY GUARD:
    # Both Candidate v7 and Baseline v6 are evaluated on the EXACT same investable liquidity
    # universe (`avg_daily_fin_vol_60d >= 1M` in local currency, strictly PIT <= rebalance_date).
    # Candidate v7 ALSO strictly excludes all QUARANTINED assets.
    investable_mask = (
        pl.col("entry_adj_close").is_not_null()
        & pl.col("avg_daily_fin_vol_60d").is_not_null()
        & (pl.col("avg_daily_fin_vol_60d") >= MIN_DAILY_FIN_VOL)
    )
    cand_pool = main_df.filter((pl.col("quality_status") != "QUARANTINED") & investable_mask)
    base_pool = main_df.filter(
        pl.col("score_v6").is_not_null()
        & (pl.col("score_v6") > 0)
        & investable_mask
    )
    # SYMMETRIC COMPARATIVE POOL (v7 ∩ v6):
    # Baseline v6 assigns score_v6 == 0 to 100% of loss-making companies, excluding them from base_pool,
    # whereas Candidate v7 keeps them in cand_pool with LOSS_CAP <= 35 (all falling into Q1).
    # Comparative quintiles, deciles, and Spearman IC MUST evaluate v7 and v6 on the EXACT same
    # symmetric pool (sym_pool), while loss-making observations (loss_pool) are audited separately.
    sym_pool = cand_pool.filter(pl.col("score_v6").is_not_null() & (pl.col("score_v6") > 0))
    loss_pool = cand_pool.filter(pl.col("score_v6").is_null() | (pl.col("score_v6") <= 0))

    # Compute all 5 mandatory verdicts
    analysis: dict[str, Any] = {
        "timing": {
            "total_sec": None,
            "duckdb_load_sec": t_load,
            "jvm_batch_sec": t_jvm,
            "kotlin_pure_engine_ms": kotlin_ms_total,
        },
        "markets": {},
        "survivorship": cov_df.to_dicts(),
        "benchmarks": bm_df.to_dicts(),
        "main_df": main_df,
        "cand_pool": cand_pool,
        "base_pool": base_pool,
        "sym_pool": sym_pool,
    }

    windows_to_eval = [
        ("ALL_2016_2025", None),
        ("DIAGNOSTIC_2016_2020", "DIAGNOSTIC_2016_2020"),
        ("HOLDOUT_2021_2025", "HOLDOUT_2021_2025"),
    ]

    for mkt in MARKETS:
        m_all = main_df.filter(pl.col("market") == mkt)
        m_cand = cand_pool.filter(pl.col("market") == mkt)
        m_base = base_pool.filter(pl.col("market") == mkt)
        m_sym = sym_pool.filter(pl.col("market") == mkt)
        m_loss = loss_pool.filter(pl.col("market") == mkt)
        m_bm = bm_df.filter((pl.col("market") == mkt) & (pl.col("symbol") == BENCHMARK_BY_MARKET[mkt][0]))
        bm_by_year = {r["rebalance_date"]: r["return_12m"] for r in m_bm.to_dicts() if r["return_12m"] is not None}

        # Identify top 3 absolute decade winners in this market (cumulative compound 12m return across years appearing)
        # More cleanly: highest compounded multi-year wealth ratio across the decade in the investable universe
        ticker_wealth: dict[str, float] = defaultdict(lambda: 1.0)
        ticker_years: dict[str, int] = defaultdict(int)
        for row in m_all.filter(pl.col("return_12m").is_not_null()).iter_rows(named=True):
            tk = row["ticker"]
            ticker_wealth[tk] *= (1.0 + float(row["return_12m"]))
            ticker_years[tk] += 1
        top3_winners = sorted(
            [(tk, w - 1.0, ticker_years[tk]) for tk, w in ticker_wealth.items()],
            key=lambda x: x[1],
            reverse=True,
        )[:3]
        top3_set = {x[0] for x in top3_winners}

        mkt_res: dict[str, Any] = {
            "benchmark_symbol": BENCHMARK_BY_MARKET[mkt][0],
            "benchmark_by_year": bm_by_year,
            "top3_decade_winners": top3_winners,
            "quarantined_total_obs": m_all.filter(pl.col("quality_status") == "QUARANTINED").height,
            "total_obs": m_all.height,
            "windows": {},
            "plateau": [],
            "worst_5_top20_v7": [],
            "loss_years_v7_vs_v6": [],
        }

        for w_label, w_filter in windows_to_eval:
            wc = m_cand if w_filter is None else m_cand.filter(pl.col("window_name") == w_filter)
            wb = m_base if w_filter is None else m_base.filter(pl.col("window_name") == w_filter)
            wsym = m_sym if w_filter is None else m_sym.filter(pl.col("window_name") == w_filter)
            wloss = m_loss if w_filter is None else m_loss.filter(pl.col("window_name") == w_filter)
            wa = m_all if w_filter is None else m_all.filter(pl.col("window_name") == w_filter)

            top20_v7 = _select_top_n_yearly(wc, "score_v7", 20)
            top20_v6 = _select_top_n_yearly(wb, "score_v6", 20)
            top20_v7_ex3 = _select_top_n_yearly(wc, "score_v7", 20, exclude_tickers=top3_set)
            top20_v6_ex3 = _select_top_n_yearly(wb, "score_v6", 20, exclude_tickers=top3_set)

            # Equal-weight universe (full eligible wc AND symmetric wsym) & benchmark over same dates
            univ_by_year = {}
            for (rdate,), grp in wc.sort("rebalance_date").group_by(["rebalance_date"], maintain_order=True):
                v = grp.filter(pl.col("return_12m").is_not_null())
                if v.height > 0:
                    univ_by_year[rdate] = float(v["return_12m"].mean())
            sym_ew_by_year = {}
            for (rdate,), grp in wsym.sort("rebalance_date").group_by(["rebalance_date"], maintain_order=True):
                v = grp.filter(pl.col("return_12m").is_not_null())
                if v.height > 0:
                    sym_ew_by_year[rdate] = float(v["return_12m"].mean())
            dates_in_win = sorted(univ_by_year.keys())
            bm_vals = [bm_by_year[d] for d in dates_in_win if d in bm_by_year]
            bm_cagr, bm_cum = _compound_cagr(bm_vals)
            univ_cagr, univ_cum = _compound_cagr([univ_by_year[d] for d in dates_in_win])
            sym_ew_vals = [sym_ew_by_year[d] for d in sorted(sym_ew_by_year.keys())]
            sym_ew_cagr, sym_ew_cum = _compound_cagr(sym_ew_vals)

            # Separate audit of loss-making / v6-excluded observations (LOSS_CAP <= 35)
            wloss_ret = wloss.filter(pl.col("return_12m").is_not_null())
            wloss_blow = wloss.filter(pl.col("is_operational_blowup").is_not_null())
            loss_cap_audit = {
                "n_obs": wloss.height,
                "n_with_12m": wloss_ret.height,
                "mean_12m": float(wloss_ret["return_12m"].mean()) if wloss_ret.height > 0 else None,
                "blowup_rate": float(wloss_blow["is_operational_blowup"].mean()) if wloss_blow.height > 0 else None,
                "blowup_n": wloss_blow.height,
            }

            # Universe operational blowup base rate (ALL issuers with T+1 filings, EVEN without prices!)
            wa_blow = wa.filter(pl.col("is_operational_blowup").is_not_null())
            univ_blow_rate = float(wa_blow["is_operational_blowup"].mean()) if wa_blow.height > 0 else None

            mkt_res["windows"][w_label] = {
                "sym_pool_n": wsym.height,
                "full_pool_n": wc.height,
                "quintiles_12m_v7": _compute_bucket_ladder(wsym, "score_v7", "return_12m", 5),
                "quintiles_12m_v6": _compute_bucket_ladder(wsym, "score_v6", "return_12m", 5),
                "quintiles_24m_v7": _compute_bucket_ladder(wsym, "score_v7", "return_24m", 5),
                "quintiles_24m_v6": _compute_bucket_ladder(wsym, "score_v6", "return_24m", 5),
                "deciles_12m_v7": _compute_bucket_ladder(wsym, "score_v7", "return_12m", 10),
                "deciles_12m_v6": _compute_bucket_ladder(wsym, "score_v6", "return_12m", 10),
                "ic_12m_v7": _compute_ic_stats(wsym, "score_v7", "return_12m"),
                "ic_12m_v6": _compute_ic_stats(wsym, "score_v6", "return_12m"),
                "ic_24m_v7": _compute_ic_stats(wsym, "score_v7", "return_24m"),
                "ic_24m_v6": _compute_ic_stats(wsym, "score_v6", "return_24m"),
                "quintiles_12m_v7_full_pool": _compute_bucket_ladder(wc, "score_v7", "return_12m", 5),
                "ic_12m_v7_full_pool": _compute_ic_stats(wc, "score_v7", "return_12m"),
                "loss_cap_audit": loss_cap_audit,
                "top20_v7": _portfolio_summary(top20_v7, "return_12m"),
                "top20_v6": _portfolio_summary(top20_v6, "return_12m"),
                "top20_v7_ex_top3": _portfolio_summary(top20_v7_ex3, "return_12m"),
                "top20_v6_ex_top3": _portfolio_summary(top20_v6_ex3, "return_12m"),
                "universe_ew": {
                    "cagr": univ_cagr,
                    "cum_return": univ_cum,
                    "mean_annual": float(np.mean(list(univ_by_year.values()))) if univ_by_year else None,
                    "worst_year": min(univ_by_year.values()) if univ_by_year else None,
                    "blowup_rate": univ_blow_rate,
                    "blowup_n": wa_blow.height,
                },
                "universe_ew_sym": {
                    "cagr": sym_ew_cagr,
                    "cum_return": sym_ew_cum,
                    "mean_annual": float(np.mean(sym_ew_vals)) if sym_ew_vals else None,
                    "worst_year": min(sym_ew_vals) if sym_ew_vals else None,
                },
                "benchmark": {
                    "cagr": bm_cagr,
                    "cum_return": bm_cum,
                    "mean_annual": float(np.mean(bm_vals)) if bm_vals else None,
                    "n_years": len(bm_vals),
                },
            }

        # Plateau sensitivity grid (Top 10/20/30 x growthWindow 4/5/6/7)
        m_plat = plateau_df.filter(
            (pl.col("market") == mkt)
            & (pl.col("quality_status") != "QUARANTINED")
            & pl.col("return_12m").is_not_null()
            & pl.col("avg_daily_fin_vol_60d").is_not_null()
            & (pl.col("avg_daily_fin_vol_60d") >= MIN_DAILY_FIN_VOL)
        )
        for gw in PLATEAU_WINDOWS:
            sub_gw = m_plat.filter(pl.col("growth_window") == gw)
            ic_gw = _compute_ic_stats(sub_gw, "score_v7", "return_12m")
            for tn in PLATEAU_TOP_NS:
                sel = _select_top_n_yearly(sub_gw, "score_v7", tn)
                summ = _portfolio_summary(sel, "return_12m")
                sel_hold = sel.filter(pl.col("window_name") == "HOLDOUT_2021_2025")
                summ_hold = _portfolio_summary(sel_hold, "return_12m")
                mkt_res["plateau"].append(
                    {
                        "growth_window": gw,
                        "top_n": tn,
                        "cagr_all": summ["cagr"],
                        "mean_12m_all": summ["mean_annual"],
                        "cagr_holdout": summ_hold["cagr"],
                        "blowup_rate": summ["blowup_rate"],
                        "ic_12m": ic_gw["mean_ic"],
                    }
                )

        # Year-by-year where v7 lost to v6
        v7_yr = mkt_res["windows"]["ALL_2016_2025"]["top20_v7"]["by_year"]
        v6_yr = mkt_res["windows"]["ALL_2016_2025"]["top20_v6"]["by_year"]
        for d in sorted(set(v7_yr) & set(v6_yr)):
            diff = v7_yr[d] - v6_yr[d]
            if diff < 0:
                mkt_res["loss_years_v7_vs_v6"].append(
                    {
                        "rebalance_date": d,
                        "window": window_by_date[d],
                        "v7_ret": v7_yr[d],
                        "v6_ret": v6_yr[d],
                        "bm_ret": bm_by_year.get(d),
                        "spread_v7_minus_v6": diff,
                    }
                )

        # 5 worst companies placed in Top 20 by Candidate v7 (with root-cause diagnosis)
        all_top20_v7 = _select_top_n_yearly(m_cand, "score_v7", 20).filter(pl.col("return_12m").is_not_null())
        worst5 = all_top20_v7.sort("return_12m").head(5).to_dicts()
        for w in worst5:
            w["diagnosis"] = _diagnose_top20_failure(w)
        mkt_res["worst_5_top20_v7"] = worst5

        analysis["markets"][mkt] = mkt_res

    analysis["timing"]["total_sec"] = time.perf_counter() - t_start
    return analysis


def _diagnose_top20_failure(row: dict[str, Any]) -> str:
    """Data-driven root-cause classification for a Top-20 Candidate v7 blowup."""
    reasons = []
    if row.get("is_operational_blowup") is True:
        eb_ch = row.get("ebit_change_t1")
        ni_ch = row.get("ni_change_t1")
        eb_s = f"EBIT {eb_ch:+.0%}" if eb_ch is not None else "EBIT n/d"
        ni_s = f"LL {ni_ch:+.0%}" if ni_ch is not None else "LL n/d"
        reasons.append(f"Colapso operacional em T+1 ({eb_s}, {ni_s})")
    if row.get("asset_class") == "CYCLICAL":
        reasons.append("Ativo cíclico possivelmente pontuado próximo ao topo de ciclo/margem")
    if row.get("cash_conv_3y") is None:
        reasons.append("DFC/CapEx ausente (sem filtro efetivo de conversão de caixa)")
    elif row["cash_conv_3y"] < 0.70:
        reasons.append(f"Conversão FCF/Lucro moderada/baixa ({row['cash_conv_3y']:.0%}) compensada por outros pilares")
    if row.get("net_debt_to_ebit") is not None and row["net_debt_to_ebit"] > 2.0:
        reasons.append(f"Alavancagem elevada (Dív.Líq/EBIT {row['net_debt_to_ebit']:.1f}x) amplificou queda")
    if row.get("quality_status") == "WARNING":
        reasons.append(f"Entrou com alerta WARNING ({row.get('quality_flags')})")
    if row.get("metric_coverage") is not None and row["metric_coverage"] < 0.75:
        reasons.append(f"Cobertura parcial de métricas ({row['metric_coverage']:.0%}) — percentis de poucos indicadores")
    if not reasons:
        reasons.append("De-rating de múltiplo / choque macro-setorial sem deterioração prévia nos balanços até T")
    return "; ".join(reasons)
