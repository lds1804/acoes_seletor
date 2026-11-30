"""DuckDB schema for the Point-in-Time (PIT) Lynch Screener backtest database.

Strictly separates:
  1. RAW tables (`raw_*`) storing primary-source accounting filings, daily prices,
     splits, dividends, and benchmarks verbatim with real `filing_date`.
  2. POINT-IN-TIME SQL views (`v_pit_*`) that NEVER filter by `period_end` and
     always enforce `filing_date <= rebalance_date` to eliminate look-ahead bias.
"""

from __future__ import annotations

from pathlib import Path
import duckdb

DB_PATH = Path(__file__).resolve().parent / "lynch_pit.duckdb"

# Annual rebalance dates: April 30 of each year (CVM DFP due March 31, SEC 10-K due March).
# Split strictly into Diagnostic (2016–2020) and Locked Holdout (2021–2025).
REBALANCE_SCHEDULE: list[tuple[str, str]] = [
    ("2016-04-30", "DIAGNOSTIC_2016_2020"),
    ("2017-04-30", "DIAGNOSTIC_2016_2020"),
    ("2018-04-30", "DIAGNOSTIC_2016_2020"),
    ("2019-04-30", "DIAGNOSTIC_2016_2020"),
    ("2020-04-30", "DIAGNOSTIC_2016_2020"),
    ("2021-04-30", "HOLDOUT_2021_2025"),
    ("2022-04-30", "HOLDOUT_2021_2025"),
    ("2023-04-30", "HOLDOUT_2021_2025"),
    ("2024-04-30", "HOLDOUT_2021_2025"),
    ("2025-04-30", "HOLDOUT_2021_2025"),
]

RAW_DDL = """
CREATE TABLE IF NOT EXISTS raw_companies (
    ticker VARCHAR PRIMARY KEY,
    market VARCHAR NOT NULL,
    name VARCHAR,
    cik VARCHAR,
    cvm_code VARCHAR,
    cnpj VARCHAR,
    sector VARCHAR,
    industry VARCHAR,
    asset_class VARCHAR NOT NULL,
    currency VARCHAR NOT NULL,
    cvm_status VARCHAR,
    cancel_date DATE,
    has_price_series BOOLEAN DEFAULT FALSE,
    first_price_date DATE,
    last_price_date DATE
);

CREATE TABLE IF NOT EXISTS raw_financial_periods (
    ticker VARCHAR NOT NULL,
    market VARCHAR NOT NULL,
    period_end DATE NOT NULL,
    period_type VARCHAR NOT NULL,
    period_start DATE,
    filing_date DATE NOT NULL,
    filing_date_estimated BOOLEAN DEFAULT FALSE,
    filing_version VARCHAR,
    accounting_basis VARCHAR DEFAULT 'CON',
    revenue DOUBLE,
    ebit DOUBLE,
    net_income DOUBLE,
    operating_cash_flow DOUBLE,
    capex DOUBLE,
    stock_based_compensation DOUBLE,
    total_debt DOUBLE,
    cash_and_equivalents DOUBLE,
    shareholders_equity DOUBLE,
    minority_interest DOUBLE,
    period_end_shares DOUBLE,
    diluted_shares DOUBLE,
    dividends_paid DOUBLE,
    tax_expense DOUBLE,
    pretax_income DOUBLE,
    source VARCHAR NOT NULL,
    PRIMARY KEY (ticker, period_end, period_type, filing_date)
);

CREATE TABLE IF NOT EXISTS raw_prices (
    ticker VARCHAR NOT NULL,
    market VARCHAR NOT NULL,
    trade_date DATE NOT NULL,
    close DOUBLE,
    adj_close DOUBLE,
    volume DOUBLE,
    PRIMARY KEY (ticker, trade_date)
);

CREATE TABLE IF NOT EXISTS raw_splits (
    ticker VARCHAR NOT NULL,
    split_date DATE NOT NULL,
    factor DOUBLE NOT NULL,
    PRIMARY KEY (ticker, split_date)
);

CREATE TABLE IF NOT EXISTS raw_dividends (
    ticker VARCHAR NOT NULL,
    ex_date DATE NOT NULL,
    amount DOUBLE NOT NULL,
    PRIMARY KEY (ticker, ex_date)
);

CREATE TABLE IF NOT EXISTS raw_benchmarks (
    symbol VARCHAR NOT NULL,
    market VARCHAR NOT NULL,
    trade_date DATE NOT NULL,
    close DOUBLE,
    adj_close DOUBLE,
    PRIMARY KEY (symbol, trade_date)
);

CREATE TABLE IF NOT EXISTS rebalance_dates (
    rebalance_date DATE PRIMARY KEY,
    window_name VARCHAR NOT NULL
);

CREATE TABLE IF NOT EXISTS ingest_audit_log (
    source VARCHAR NOT NULL,
    item_key VARCHAR NOT NULL,
    status VARCHAR NOT NULL,
    rows_loaded INTEGER,
    detail VARCHAR,
    updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (source, item_key)
);
"""

PIT_VIEWS_DDL = """
-- Strict Point-in-Time view of financial periods.
-- NEVER filters by period_end: ONLY records with filing_date <= rebalance_date
-- are visible. If a period was restated later, only the latest version filed on
-- or before rebalance_date is exposed.
CREATE OR REPLACE VIEW v_pit_financial_periods AS
WITH eligible AS (
    SELECT
        r.rebalance_date,
        r.window_name,
        p.*,
        ROW_NUMBER() OVER (
            PARTITION BY r.rebalance_date, p.ticker, p.period_end, p.period_type
            ORDER BY p.filing_date DESC,
                     CASE WHEN p.accounting_basis = 'CON' THEN 0 ELSE 1 END ASC
        ) AS rn
    FROM rebalance_dates r
    JOIN raw_financial_periods p
      ON p.filing_date <= r.rebalance_date
)
SELECT
    rebalance_date,
    window_name,
    ticker,
    market,
    period_end,
    period_type,
    period_start,
    filing_date,
    filing_date_estimated,
    filing_version,
    accounting_basis,
    revenue,
    ebit,
    net_income,
    operating_cash_flow,
    capex,
    stock_based_compensation,
    total_debt,
    cash_and_equivalents,
    shareholders_equity,
    minority_interest,
    period_end_shares,
    diluted_shares,
    dividends_paid,
    tax_expense,
    pretax_income,
    source
FROM eligible
WHERE rn = 1;

-- Strict Point-in-Time market prices on or within 15 days prior to rebalance_date.
-- Also computes `future_split_product` to reconstruct exact unadjusted as-traded price
-- on `rebalance_date` (matching pre-split share counts in historical filings).
CREATE OR REPLACE VIEW v_pit_market_snapshots AS
WITH latest_px AS (
    SELECT
        r.rebalance_date,
        px.ticker,
        px.market,
        px.trade_date,
        px.close AS split_adj_close,
        px.adj_close AS total_return_adj_close,
        px.volume,
        ROW_NUMBER() OVER (
            PARTITION BY r.rebalance_date, px.ticker
            ORDER BY px.trade_date DESC
        ) AS rn
    FROM rebalance_dates r
    JOIN raw_prices px
      ON px.trade_date <= r.rebalance_date
     AND px.trade_date >= r.rebalance_date - INTERVAL 15 DAY
     AND px.close IS NOT NULL
     AND px.close > 0
),
future_splits AS (
    SELECT
        r.rebalance_date,
        s.ticker,
        EXP(SUM(LN(s.factor))) AS future_split_factor
    FROM rebalance_dates r
    JOIN raw_splits s
      ON s.split_date > r.rebalance_date
     AND s.factor > 0
    GROUP BY r.rebalance_date, s.ticker
),
ttm_divs AS (
    SELECT
        r.rebalance_date,
        d.ticker,
        SUM(d.amount) AS ttm_split_adj_dividends
    FROM rebalance_dates r
    JOIN raw_dividends d
      ON d.ex_date <= r.rebalance_date
     AND d.ex_date > r.rebalance_date - INTERVAL 365 DAY
     AND d.amount > 0
    GROUP BY r.rebalance_date, d.ticker
),
liq_60d AS (
    SELECT
        r.rebalance_date,
        px.ticker,
        AVG(px.close * px.volume) AS avg_daily_fin_vol_60d
    FROM rebalance_dates r
    JOIN raw_prices px
      ON px.trade_date <= r.rebalance_date
     AND px.trade_date > r.rebalance_date - INTERVAL 90 DAY
     AND px.close > 0
     AND px.volume IS NOT NULL
    GROUP BY r.rebalance_date, px.ticker
)
SELECT
    lp.rebalance_date,
    lp.ticker,
    lp.market,
    lp.trade_date,
    lp.split_adj_close,
    lp.total_return_adj_close,
    COALESCE(fs.future_split_factor, 1.0) AS future_split_factor,
    lp.split_adj_close * COALESCE(fs.future_split_factor, 1.0) AS as_traded_price,
    CASE
        WHEN td.ttm_split_adj_dividends IS NOT NULL AND lp.split_adj_close > 0
        THEN td.ttm_split_adj_dividends / lp.split_adj_close
        ELSE NULL
    END AS dividend_yield_ttm,
    lp.volume,
    lq.avg_daily_fin_vol_60d
FROM latest_px lp
LEFT JOIN future_splits fs
  ON fs.rebalance_date = lp.rebalance_date
 AND fs.ticker = lp.ticker
LEFT JOIN ttm_divs td
  ON td.rebalance_date = lp.rebalance_date
 AND td.ticker = lp.ticker
LEFT JOIN liq_60d lq
  ON lq.rebalance_date = lp.rebalance_date
 AND lq.ticker = lp.ticker
WHERE lp.rn = 1;

-- Forward 12m and 24m Total Return computed strictly from adj_close (splits + dividends).
CREATE OR REPLACE VIEW v_forward_total_returns AS
WITH base AS (
    SELECT
        rebalance_date,
        ticker,
        market,
        trade_date AS entry_date,
        total_return_adj_close AS entry_adj_close
    FROM v_pit_market_snapshots
    WHERE total_return_adj_close IS NOT NULL AND total_return_adj_close > 0
),
px_12m AS (
    SELECT
        b.rebalance_date,
        b.ticker,
        px.trade_date AS exit_12m_date,
        px.adj_close AS exit_12m_adj_close,
        ROW_NUMBER() OVER (
            PARTITION BY b.rebalance_date, b.ticker
            ORDER BY px.trade_date DESC
        ) AS rn
    FROM base b
    JOIN raw_prices px
      ON px.ticker = b.ticker
     AND px.trade_date <= b.rebalance_date + INTERVAL 365 DAY
     AND px.trade_date >= b.rebalance_date + INTERVAL 350 DAY
     AND px.adj_close IS NOT NULL
     AND px.adj_close > 0
),
px_24m AS (
    SELECT
        b.rebalance_date,
        b.ticker,
        px.trade_date AS exit_24m_date,
        px.adj_close AS exit_24m_adj_close,
        ROW_NUMBER() OVER (
            PARTITION BY b.rebalance_date, b.ticker
            ORDER BY px.trade_date DESC
        ) AS rn
    FROM base b
    JOIN raw_prices px
      ON px.ticker = b.ticker
     AND px.trade_date <= b.rebalance_date + INTERVAL 730 DAY
     AND px.trade_date >= b.rebalance_date + INTERVAL 715 DAY
     AND px.adj_close IS NOT NULL
     AND px.adj_close > 0
)
SELECT
    b.rebalance_date,
    b.ticker,
    b.market,
    b.entry_date,
    b.entry_adj_close,
    p1.exit_12m_date,
    p1.exit_12m_adj_close,
    CASE WHEN p1.exit_12m_adj_close IS NOT NULL
         THEN (p1.exit_12m_adj_close / b.entry_adj_close) - 1.0
         ELSE NULL END AS return_12m,
    p2.exit_24m_date,
    p2.exit_24m_adj_close,
    CASE WHEN p2.exit_24m_adj_close IS NOT NULL
         THEN (p2.exit_24m_adj_close / b.entry_adj_close) - 1.0
         ELSE NULL END AS return_24m
FROM base b
LEFT JOIN px_12m p1
  ON p1.rebalance_date = b.rebalance_date AND p1.ticker = b.ticker AND p1.rn = 1
LEFT JOIN px_24m p2
  ON p2.rebalance_date = b.rebalance_date AND p2.ticker = b.ticker AND p2.rn = 1;

-- Operational Blowup view directly from raw annual statements (independent of price series!).
-- For each issuer active at rebalance_date T, compares latest annual EBIT & Net Income visible
-- at T (filing_date <= T) against the NEXT fiscal year's annual filing (period_end ~1 year later).
-- Operational blowup = EBIT or Net Income drop > 30% in T+1 (when base > 0).
CREATE OR REPLACE VIEW v_operational_blowups AS
WITH latest_at_t AS (
    SELECT
        rebalance_date,
        ticker,
        market,
        period_end AS base_period_end,
        ebit AS base_ebit,
        net_income AS base_net_income,
        ROW_NUMBER() OVER (
            PARTITION BY rebalance_date, ticker
            ORDER BY period_end DESC
        ) AS rn
    FROM v_pit_financial_periods
    WHERE period_type = 'ANNUAL'
      AND period_end >= rebalance_date - INTERVAL 550 DAY
),
base_fy AS (
    SELECT * FROM latest_at_t WHERE rn = 1
),
latest_raw_annual AS (
    SELECT
        ticker,
        period_end,
        ebit,
        net_income,
        ROW_NUMBER() OVER (
            PARTITION BY ticker, period_end
            ORDER BY filing_date DESC,
                     CASE WHEN accounting_basis = 'CON' THEN 0 ELSE 1 END ASC
        ) AS rn
    FROM raw_financial_periods
    WHERE period_type = 'ANNUAL'
),
next_fy AS (
    SELECT
        b.rebalance_date,
        b.ticker,
        b.market,
        b.base_period_end,
        b.base_ebit,
        b.base_net_income,
        n.period_end AS next_period_end,
        n.ebit AS next_ebit,
        n.net_income AS next_net_income,
        ROW_NUMBER() OVER (
            PARTITION BY b.rebalance_date, b.ticker
            ORDER BY n.period_end ASC
        ) AS rn
    FROM base_fy b
    JOIN latest_raw_annual n
      ON n.ticker = b.ticker
     AND n.rn = 1
     AND n.period_end >= b.base_period_end + INTERVAL 300 DAY
     AND n.period_end <= b.base_period_end + INTERVAL 430 DAY
)
SELECT
    rebalance_date,
    ticker,
    market,
    base_period_end,
    next_period_end,
    base_ebit,
    next_ebit,
    base_net_income,
    next_net_income,
    CASE WHEN base_ebit IS NOT NULL AND base_ebit > 0 AND next_ebit IS NOT NULL
         THEN (next_ebit / base_ebit) - 1.0
         ELSE NULL END AS ebit_change_t1,
    CASE WHEN base_net_income IS NOT NULL AND base_net_income > 0 AND next_net_income IS NOT NULL
         THEN (next_net_income / base_net_income) - 1.0
         ELSE NULL END AS ni_change_t1,
    CASE
        WHEN (base_ebit IS NOT NULL AND base_ebit > 0 AND next_ebit IS NOT NULL AND next_ebit < base_ebit * 0.70)
          OR (base_net_income IS NOT NULL AND base_net_income > 0 AND next_net_income IS NOT NULL AND next_net_income < base_net_income * 0.70)
        THEN TRUE
        WHEN (base_ebit IS NOT NULL AND base_ebit > 0 AND next_ebit IS NOT NULL)
          OR (base_net_income IS NOT NULL AND base_net_income > 0 AND next_net_income IS NOT NULL)
        THEN FALSE
        ELSE NULL
    END AS is_operational_blowup
FROM next_fy
WHERE rn = 1;

-- Survivorship bias transparency view: issuers with raw filings <= T vs. issuers with price at T and T+12m.
CREATE OR REPLACE VIEW v_survivorship_coverage AS
WITH filed_issuers AS (
    SELECT DISTINCT
        rebalance_date,
        market,
        ticker
    FROM v_pit_financial_periods
    WHERE period_end >= rebalance_date - INTERVAL 550 DAY
)
SELECT
    f.rebalance_date,
    f.market,
    COUNT(*) AS issuers_with_filings,
    COUNT(s.ticker) AS issuers_with_entry_price,
    COUNT(*) - COUNT(s.ticker) AS missing_entry_price_count,
    COUNT(r.return_12m) AS issuers_with_12m_return,
    COUNT(s.ticker) - COUNT(r.return_12m) AS disappeared_during_12m_count,
    COUNT(b.is_operational_blowup) AS issuers_with_t1_filing_audit
FROM filed_issuers f
LEFT JOIN v_pit_market_snapshots s
  ON s.rebalance_date = f.rebalance_date AND s.ticker = f.ticker
LEFT JOIN v_forward_total_returns r
  ON r.rebalance_date = f.rebalance_date AND r.ticker = f.ticker
LEFT JOIN v_operational_blowups b
  ON b.rebalance_date = f.rebalance_date AND b.ticker = f.ticker
GROUP BY f.rebalance_date, f.market
ORDER BY f.market, f.rebalance_date;
"""


def init_db(db_path: Path = DB_PATH) -> duckdb.DuckDBPyConnection:
    """Create or open `lynch_pit.duckdb`, initialize tables, rebalance schedule, and PIT views."""
    db_path.parent.mkdir(parents=True, exist_ok=True)
    con = duckdb.connect(str(db_path))
    con.execute(RAW_DDL)
    con.executemany(
        "INSERT OR REPLACE INTO rebalance_dates (rebalance_date, window_name) VALUES (CAST(? AS DATE), ?)",
        REBALANCE_SCHEDULE,
    )
    con.execute(PIT_VIEWS_DDL)
    return con


if __name__ == "__main__":
    conn = init_db()
    tables = [r[0] for r in conn.execute("SHOW TABLES").fetchall()]
    print(f"Initialized {DB_PATH} with objects: {tables}")
    conn.close()
