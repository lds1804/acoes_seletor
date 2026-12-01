"""Primary-source Point-in-Time data ingestion for `backtest/lynch_pit.duckdb`.

Sources (100% raw primary filings + Total Return prices, zero pre-computed aggregator multiples):
  1. B3 / CVM Dados Abertos:
     - `cad_cia_aberta.csv` (issuer registry, sector, active/cancelled status & cancel date)
     - `fca_cia_aberta_{2015..2025}.zip` (`valor_mobiliario` mapping CNPJ -> B3 tickers, Units included, BDRs excluded)
     - `dfp_cia_aberta_{2011..2025}.zip` (annual DRE/BPA/BPP/DFC_MI/DFC_MD/composicao_capital + root `DT_RECEB` filing dates!)
     - `itr_cia_aberta_{2014..2025}.zip` (quarterly DRE/BPA/BPP/DFC + YTD de-cumulation + root `DT_RECEB` filing dates!)
  2. US / SEC EDGAR:
     - `app/src/main/assets/sp500_universe.json` (503 S&P 500 CIKs + GICS sectors)
     - `https://data.sec.gov/api/xbrl/companyfacts/CIK{cik10}.json` (stream-cached, <= 8 req/s, real `filed` dates,
       as-originally-reported earliest `filed` per period to avoid comparative-column restatement look-ahead leakage,
       zero debt double-counting, YTD cash-flow de-cumulation, min_end_year=2011).
  3. Total Return Prices, Splits, Dividends & Benchmarks (Yahoo Finance `/v8/finance/chart`):
     - Daily `close`, `adj_close` (Total Return), `splits`, `dividends` (`2014-01-01` to present).
     - Benchmarks: `^BVSP`, `BOVA11.SA`, `^GSPC`, `SPY`.
     - Explicit survivorship transparency: every CVM/SEC issuer without Yahoo price history is kept in
       `raw_companies` + `raw_financial_periods` with `has_price_series = FALSE` so SQL views count
       missing/delisted companies honestly AND compute T+1 Operational Blowup Rates directly on raw filings!
"""

from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import csv
from dataclasses import dataclass, field
from datetime import date, datetime, timezone
import io
import json
import math
from pathlib import Path
import re
import threading
import time
import zipfile

import requests

from schema import DB_PATH, init_db

ROOT_DIR = Path(__file__).resolve().parent.parent
BACKTEST_DIR = Path(__file__).resolve().parent
CACHE_DIR = BACKTEST_DIR / "raw_cache"
SP500_ASSET_PATH = ROOT_DIR / "app" / "src" / "main" / "assets" / "sp500_universe.json"

SEC_USER_AGENT = "LynchScreenerBacktest/1.0 (quant-audit@lynchscreener.local)"
BROWSER_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
)

CVM_CAD_URL = "https://dados.cvm.gov.br/dados/CIA_ABERTA/CAD/DADOS/cad_cia_aberta.csv"
CVM_FCA_URL = "https://dados.cvm.gov.br/dados/CIA_ABERTA/DOC/FCA/DADOS/fca_cia_aberta_{year}.zip"
CVM_DFP_URL = "https://dados.cvm.gov.br/dados/CIA_ABERTA/DOC/DFP/DADOS/dfp_cia_aberta_{year}.zip"
CVM_ITR_URL = "https://dados.cvm.gov.br/dados/CIA_ABERTA/DOC/ITR/DADOS/itr_cia_aberta_{year}.zip"

# ---------------------------------------------------------------------------
# AssetClass classification (mirrors Kotlin AssetClassClassifier.kt verbatim)
# ---------------------------------------------------------------------------

FINANCIAL_EXCLUDED_KEYWORDS = [
    "corretora de seguros", "corretoras de seguros", "insurance broker",
    "serviços financeiros diversos", "servicos financeiros diversos",
    "meios de pagamento", "pagamento", "payment",
    "gestão de recursos", "gestao de recursos", "asset management",
    "capital markets", "bolsa", "exchange", "securitizadora",
    "exploração de imóveis", "exploracao de imoveis", "real estate", "reit",
    "holding", "participações", "participacoes",
]
BANK_KEYWORDS = [
    "banco", "bancos", "bancário", "bancario",
    "intermediários financeiros", "intermediarios financeiros",
    "bank", "banks", "consumer finance", "diversified financial",
]
INSURER_KEYWORDS = [
    "seguradora", "seguradoras", "insurance", "resseguro", "previdência", "previdencia",
]
CYCLICAL_KEYWORDS = [
    "materia", "materials", "energy", "oil", "petróleo", "petroleo",
    "mining", "mineração", "mineracao", "steel", "aço", "aco",
    "siderurg", "metal", "commodit", "papel", "celulose", "madeira",
    "petroquim", "petroq", "químic", "quimic", "chemical",
    "automobil", "montadora", "automóve", "automove", "autopeç", "autopec",
    "veículos", "veiculos", "airline", "aére", "aere", "avia",
    "agro", "fertiliz", "semiconductor", "extração mineral", "extracao mineral",
    "metalurgia", "têxtil",
]


REIT_KEYWORDS = [
    "real estate", "reit", "exploração de imóveis", "exploracao de imoveis",
    "shopping", "imobiliári", "imobiliari",
]


def classify_asset_class(sector: str | None, industry: str | None = None) -> str:
    s = (sector or "").lower()
    ind = (industry or "").lower()
    if s or ind:
        if any(k in s or k in ind for k in REIT_KEYWORDS):
            return "REIT"
        if not any(k in ind or k in s for k in FINANCIAL_EXCLUDED_KEYWORDS):
            if any(k in s or k in ind for k in BANK_KEYWORDS) or any(k in s or k in ind for k in INSURER_KEYWORDS):
                return "FINANCIAL"
            if not ind and s in {"financials", "financial", "financeiro", "financeira"}:
                return "FINANCIAL"
        if any(k in s or k in ind for k in CYCLICAL_KEYWORDS):
            return "CYCLICAL"
    return "NON_FINANCIAL"


def is_domestic_b3_equity_ticker(ticker: str) -> bool:
    t = ticker.strip().upper()
    if len(t) not in (5, 6):
        return False
    if not all("A" <= ch <= "Z" for ch in t[:4]):
        return False
    return t[4:] in {"3", "4", "5", "6", "11"}


def parse_iso_date(s: str | None) -> date | None:
    if not s or len(s) < 10:
        return None
    try:
        return date.fromisoformat(s[:10])
    except ValueError:
        return None


def days_between(start: str | None, end: str | None) -> int | None:
    d1 = parse_iso_date(start)
    d2 = parse_iso_date(end)
    if d1 is None or d2 is None:
        return None
    return (d2 - d1).days


def to_float(raw: str | None) -> float | None:
    if raw is None:
        return None
    s = raw.strip()
    if not s:
        return None
    try:
        v = float(s)
        return v if math.isfinite(v) else None
    except ValueError:
        return None


class TokenBucket:
    def __init__(self, rate_per_sec: float) -> None:
        self._interval = 1.0 / rate_per_sec
        self._lock = threading.Lock()
        self._next_allowed = 0.0

    def acquire(self) -> None:
        with self._lock:
            now = time.monotonic()
            wait = self._next_allowed - now
            if wait > 0:
                time.sleep(wait)
                now = time.monotonic()
            self._next_allowed = max(now, self._next_allowed) + self._interval


def download_cached(
    url: str,
    dest: Path,
    headers: dict[str, str] | None = None,
    limiter: TokenBucket | None = None,
    timeout: int = 90,
) -> Path | None:
    if dest.exists() and dest.stat().st_size > 0:
        return dest
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    for attempt in range(3):
        if limiter:
            limiter.acquire()
        try:
            resp = requests.get(url, headers=headers, timeout=timeout, stream=True)
            if resp.status_code == 404:
                return None
            if resp.status_code in (429, 500, 502, 503, 504):
                time.sleep(1.5 * (attempt + 1))
                continue
            resp.raise_for_status()
            with tmp.open("wb") as f:
                for chunk in resp.iter_content(chunk_size=65536):
                    if chunk:
                        f.write(chunk)
            tmp.replace(dest)
            return dest
        except requests.RequestException:
            if tmp.exists():
                tmp.unlink(missing_ok=True)
            time.sleep(1.5 * (attempt + 1))
    return None


# ===========================================================================
# 1. CVM B3 INGESTION (CAD + FCA + DFP 2011..2025 + ITR 2014..2025)
# ===========================================================================

NET_INCOME_DESCRIPTIONS = {
    "lucro/prejuízo consolidado do período",
    "lucro/prejuizo consolidado do periodo",
    "lucro/prejuízo do período",
    "lucro/prejuizo do periodo",
    "lucro ou prejuízo líquido consolidado do período",
    "lucro ou prejuizo liquido consolidado do periodo",
    "lucro ou prejuízo líquido do período",
    "lucro ou prejuizo liquido do periodo",
    "lucro líquido do período",
    "lucro liquido do periodo",
}
CONTROLLERS_DESCRIPTION = "atribuído a sócios da empresa controladora"
CONTROLLERS_DESCRIPTION_ASCII = "atribuido a socios da empresa controladora"

EQUITY_DESCRIPTIONS = {
    "patrimônio líquido consolidado",
    "patrimonio liquido consolidado",
    "patrimônio líquido",
    "patrimonio liquido",
}
NON_CONTROLLING_EQUITY_DESCRIPTIONS = {
    "participação dos acionistas não controladores",
    "participacao dos acionistas nao controladores",
    "participação de não controladores",
    "participacao de nao controladores",
}
CONTROLLERS_EQUITY_DESCRIPTIONS = {
    "patrimônio líquido atribuído aos sócios da controladora",
    "patrimonio liquido atribuido aos socios da controladora",
}


BARE_CAPEX_DESCRIPTIONS = {
    "imobilizado",
    "intangível",
    "intangivel",
    "ativo imobilizado",
    "ativo intangível",
    "ativo intangivel",
    "imobilizado e intangível",
    "imobilizado e intangivel",
}


def _cvm_is_capex(desc: str, val: float = -1.0) -> bool:
    if any(w in desc for w in ("venda", "alienação", "alienacao", "recebimento", "resgate", "baixa")):
        return False
    is_fix = any(w in desc for w in ("imobilizado", "intangível", "intangivel", "ativo fixo", "propriedade", "direito de uso", "capex"))
    if not is_fix:
        return False
    is_acq = any(w in desc for w in ("aquisiç", "aquisic", "compra", "adiç", "adic", "investiment", "capex", "aplicaç", "aplicac", "pagamento", "desembolso"))
    if is_acq:
        return True
    return val < 0 and desc.strip() in BARE_CAPEX_DESCRIPTIONS


def _cvm_is_dividend(desc: str) -> bool:
    if any(
        w in desc
        for w in (
            "recebido",
            "empréstimo",
            "emprestimo",
            "financiamento",
            "arrendamento",
            "debênture",
            "debenture",
            "mútuo",
            "mutuo",
            "leasing",
            "não controlador",
            "nao controlador",
            "não-controlador",
            "nao-controlador",
            "minoritár",
            "minoritar",
            "minórit",
        )
    ):
        return False
    return any(
        w in desc
        for w in (
            "dividendo",
            "jcp",
            "juros sobre capital",
            "juros sobre o capital",
            "juros s/ capital",
            "juros s/ o capital",
            "juros sobre patrimônio",
            "juros sobre patrimonio",
        )
    )


def _cvm_scale(raw: str | None) -> float:
    if not raw:
        return 1.0
    u = raw.strip().upper()
    if u == "MIL":
        return 1000.0
    if u in ("MILHAO", "MILHÃO", "MILHOES", "MILHÕES"):
        return 1_000_000.0
    return 1.0


def _sum_top_level_accounts(by_code: dict[str, float]) -> float | None:
    if not by_code:
        return None
    keys = list(by_code.keys())
    total = 0.0
    for code, val in by_code.items():
        if any(len(other) < len(code) and code.startswith(other + ".") for other in keys):
            continue
        total += val
    return total


def _normalize_cvm_shares(
    raw_cap_shares: float | None,
    revenue: float | None,
    equity: float | None,
    net_income: float | None,
    dre_eps: float | None,
    is_itr: bool = False,
) -> float | None:
    eps_anchor = None
    if net_income is not None and dre_eps is not None and dre_eps != 0.0 and (net_income * dre_eps) > 0:
        cand = abs(net_income / dre_eps)
        if math.isfinite(cand) and cand > 0:
            eps_anchor = cand
    ann_rev = (revenue * 4.0 if is_itr else revenue) if (revenue is not None and revenue > 0) else 0.0
    if raw_cap_shares is not None and raw_cap_shares > 0:
        eq_ps = (equity / raw_cap_shares) if (equity is not None and equity > 0) else 0.0
        rev_ps = (ann_rev / raw_cap_shares) if ann_rev > 0 else 0.0
        # High per-share accounting values imply composicao_capital was reported in lots of 1,000 shares
        # (even if CVM 3.99 LPA also used 1,000-share lots -> eps_anchor / raw_cap_shares ~ 1.0, e.g. CBAV3).
        scale_suspicious = (eq_ps > 500.0) or (rev_ps > 1000.0)
        if eps_anchor is not None:
            ratio = eps_anchor / raw_cap_shares
            if 500.0 <= ratio <= 2000.0:
                return raw_cap_shares * 1000.0
            if 0.5 <= ratio <= 2.0 and not scale_suspicious:
                return raw_cap_shares
        if scale_suspicious:
            return raw_cap_shares * 1000.0
        return raw_cap_shares
    if eps_anchor is not None and eps_anchor > 0:
        a_eq_ps = (equity / eps_anchor) if (equity is not None and equity > 0) else 0.0
        a_rev_ps = (ann_rev / eps_anchor) if ann_rev > 0 else 0.0
        if a_eq_ps > 500.0 or a_rev_ps > 1000.0:
            return eps_anchor * 1000.0
    return eps_anchor


@dataclass
class CvmAcc:
    cnpj: str
    period_end: str
    period_start: str | None
    basis: str
    filing_date: str = ""
    filing_estimated: bool = True
    filing_version: str | None = None
    revenue: float | None = None
    ebit: float | None = None
    pretax_income: float | None = None
    tax_expense: float | None = None
    bottom_ni: float | None = None
    bottom_ni_code: str | None = None
    ctrl_ni: float | None = None
    ctrl_ni_code: str | None = None
    cash_10101: float | None = None
    cash_10102: float | None = None
    debt_20104: float | None = None
    debt_20201: float | None = None
    eq_203: float | None = None
    min_20309: float | None = None
    ctrl_eq_direct: float | None = None
    ocf: float | None = None
    capex_by_code: dict[str, float] = field(default_factory=dict)
    div_by_code: dict[str, float] = field(default_factory=dict)
    dre_eps: float | None = None
    dre_eps_pri: int = 99

    def record_eps(self, code: str, raw_val: float) -> None:
        if raw_val == 0.0 or not math.isfinite(raw_val):
            return
        if code == "3.99.02.01":
            pri = 1
        elif code == "3.99.01.01":
            pri = 2
        elif code.startswith("3.99.02."):
            pri = 3
        elif code.startswith("3.99.01."):
            pri = 4
        else:
            pri = 9
        if pri < self.dre_eps_pri:
            self.dre_eps = raw_val
            self.dre_eps_pri = pri

    def resolved_capex(self) -> float | None:
        return _sum_top_level_accounts(self.capex_by_code)

    def resolved_div(self) -> float | None:
        return _sum_top_level_accounts(self.div_by_code)

    def update_meta(self, fdate: str | None, estimated: bool, ver: str | None) -> None:
        if fdate:
            if not self.filing_date or (self.filing_estimated and not estimated) or (
                self.filing_estimated == estimated and fdate >= self.filing_date
            ):
                self.filing_date = fdate
                self.filing_estimated = estimated
                if ver:
                    self.filing_version = ver

    def resolved_ni(self) -> float | None:
        is_child = (
            self.ctrl_ni is not None
            and self.ctrl_ni_code is not None
            and self.bottom_ni_code is not None
            and self.ctrl_ni_code.rsplit(".", 1)[0] == self.bottom_ni_code
        )
        if is_child and (self.ctrl_ni != 0.0 or self.bottom_ni == 0.0):
            return self.ctrl_ni
        if self.ctrl_ni is not None and self.bottom_ni is None:
            return self.ctrl_ni
        return self.bottom_ni

    def resolved_equity(self) -> float | None:
        if self.ctrl_eq_direct is not None:
            return self.ctrl_eq_direct
        if self.eq_203 is not None and self.min_20309 is not None:
            return self.eq_203 - self.min_20309
        return self.eq_203

    def resolved_cash(self) -> float | None:
        if self.cash_10101 is not None or self.cash_10102 is not None:
            return (self.cash_10101 or 0.0) + (self.cash_10102 or 0.0)
        return None

    def resolved_debt(self) -> float | None:
        if self.debt_20104 is not None or self.debt_20201 is not None:
            return (self.debt_20104 or 0.0) + (self.debt_20201 or 0.0)
        return None


def _pick_canonical_b3_ticker(candidates: set[str]) -> str:
    """Deterministic single-ticker-per-CNPJ selection (avoids duplicate ON+PN slots)."""
    def rank(t: str) -> tuple[int, str]:
        suf = t[4:]
        pri = {"4": 0, "3": 1, "11": 2, "5": 3, "6": 4}.get(suf, 9)
        return (pri, t)
    return sorted(candidates, key=rank)[0]


def _bulk_insert_periods(con, rows: list[tuple]) -> None:
    if not rows:
        return
    import polars as pl
    import tempfile
    schema = {
        "ticker": pl.Utf8,
        "market": pl.Utf8,
        "period_end": pl.Utf8,
        "period_type": pl.Utf8,
        "period_start": pl.Utf8,
        "filing_date": pl.Utf8,
        "filing_date_estimated": pl.Boolean,
        "filing_version": pl.Utf8,
        "accounting_basis": pl.Utf8,
        "revenue": pl.Float64,
        "ebit": pl.Float64,
        "net_income": pl.Float64,
        "operating_cash_flow": pl.Float64,
        "capex": pl.Float64,
        "stock_based_compensation": pl.Float64,
        "total_debt": pl.Float64,
        "cash_and_equivalents": pl.Float64,
        "shareholders_equity": pl.Float64,
        "minority_interest": pl.Float64,
        "period_end_shares": pl.Float64,
        "diluted_shares": pl.Float64,
        "dividends_paid": pl.Float64,
        "tax_expense": pl.Float64,
        "pretax_income": pl.Float64,
        "source": pl.Utf8,
    }
    with tempfile.TemporaryDirectory(prefix="lynch_per_") as td:
        p = Path(td) / "per.parquet"
        pl.DataFrame(rows, schema=schema, orient="row").write_parquet(p)
        con.execute(
            f"""
            INSERT OR REPLACE INTO raw_financial_periods (
                ticker, market, period_end, period_type, period_start,
                filing_date, filing_date_estimated, filing_version, accounting_basis,
                revenue, ebit, net_income, operating_cash_flow, capex,
                stock_based_compensation, total_debt, cash_and_equivalents,
                shareholders_equity, minority_interest, period_end_shares,
                diluted_shares, dividends_paid, tax_expense, pretax_income, source
            )
            SELECT
                ticker, market, CAST(period_end AS DATE), period_type, CAST(period_start AS DATE),
                CAST(filing_date AS DATE), filing_date_estimated, filing_version, accounting_basis,
                revenue, ebit, net_income, operating_cash_flow, capex,
                stock_based_compensation, total_debt, cash_and_equivalents,
                shareholders_equity, minority_interest, period_end_shares,
                diluted_shares, dividends_paid, tax_expense, pretax_income, source
            FROM read_parquet('{p.as_posix()}')
            """
        )


def ingest_b3_cvm(con) -> list[tuple[str, set[str]]]:
    """Download & ingest CVM CAD, FCA (2015–2025), DFP (2011–2025), ITR (2014–2025).

    Returns list of (canonical_ticker, all_candidate_tickers) for Yahoo price resolution.
    """
    cvm_dir = CACHE_DIR / "cvm"
    headers = {"User-Agent": BROWSER_UA}

    print("[CVM] Downloading cad_cia_aberta.csv ...")
    cad_path = download_cached(CVM_CAD_URL, cvm_dir / "cad_cia_aberta.csv", headers=headers)
    cad_by_cnpj: dict[str, dict] = {}
    if cad_path:
        with cad_path.open("r", encoding="latin-1", errors="replace", newline="") as f:
            reader = csv.DictReader(f, delimiter=";")
            for row in reader:
                cnpj = (row.get("CNPJ_CIA") or "").strip()
                if not cnpj:
                    continue
                tp_merc = (row.get("TP_MERC") or "").upper()
                # Prefer active or bolsa-listed rows if duplicates exist
                prev = cad_by_cnpj.get(cnpj)
                if prev is None or (row.get("SIT") == "ATIVO" and prev.get("SIT") != "ATIVO"):
                    cad_by_cnpj[cnpj] = {
                        "name": (row.get("DENOM_SOCIAL") or "").strip() or None,
                        "cvm_code": (row.get("CD_CVM") or "").strip() or None,
                        "sector": (row.get("SETOR_ATIV") or "").strip() or None,
                        "status": (row.get("SIT") or "").strip() or None,
                        "cancel_date": (row.get("DT_CANCEL") or "").strip()[:10] or None,
                        "tp_merc": tp_merc,
                    }
    print(f"[CVM] CAD issuers indexed: {len(cad_by_cnpj)}")

    # FCA 2015..2025 -> map CNPJ -> set of B3 equity/Unit tickers (captures active + delisted!)
    tickers_by_cnpj: dict[str, set[str]] = {}
    cvm_code_by_cnpj: dict[str, str] = {}
    for year in range(2015, 2026):
        zpath = download_cached(
            CVM_FCA_URL.format(year=year),
            cvm_dir / f"fca_cia_aberta_{year}.zip",
            headers=headers,
        )
        if not zpath:
            continue
        try:
            with zipfile.ZipFile(zpath, "r") as zf:
                for name in zf.namelist():
                    if "valor_mobiliario" not in name.lower() or not name.lower().endswith(".csv"):
                        continue
                    with zf.open(name) as raw_f:
                        text_f = io.TextIOWrapper(raw_f, encoding="latin-1", errors="replace", newline="")
                        reader = csv.DictReader(text_f, delimiter=";")
                        if not reader.fieldnames:
                            continue
                        fmap = {h.strip().lower(): h for h in reader.fieldnames}
                        k_cnpj = fmap.get("cnpj_companhia") or fmap.get("cnpj_cia")
                        k_tick = fmap.get("codigo_negociacao")
                        k_type = fmap.get("valor_mobiliario")
                        k_cvm = fmap.get("cd_cvm")
                        if not (k_cnpj and k_tick and k_type):
                            continue
                        for row in reader:
                            atype = (row.get(k_type) or "").strip()
                            al = atype.lower()
                            is_eq = (
                                "ações" in al
                                or "acoes" in al
                                or "unit" in al
                                or ("certificado de depósito" in al and "bdr" not in al and "estrangeir" not in al)
                            )
                            if not is_eq:
                                continue
                            tk = (row.get(k_tick) or "").strip().upper()
                            cnpj = (row.get(k_cnpj) or "").strip()
                            if not cnpj or not is_domestic_b3_equity_ticker(tk):
                                continue
                            tickers_by_cnpj.setdefault(cnpj, set()).add(tk)
                            if k_cvm and row.get(k_cvm):
                                cvm_code_by_cnpj.setdefault(cnpj, row[k_cvm].strip())
        except zipfile.BadZipFile:
            continue

    # Choose 1 canonical ticker per CNPJ to avoid duplicate companies in rankings & survivorship counts
    cnpj_to_ticker: dict[str, str] = {}
    cnpj_to_ac: dict[str, str] = {}
    used_tickers: set[str] = set()
    company_rows: list[tuple] = []
    b3_price_candidates: list[tuple[str, set[str]]] = []

    for cnpj, cand_set in sorted(tickers_by_cnpj.items()):
        cand_clean = {t for t in cand_set if t not in used_tickers}
        if not cand_clean:
            continue
        tk = _pick_canonical_b3_ticker(cand_clean)
        used_tickers.add(tk)
        cnpj_to_ticker[cnpj] = tk

        cad = cad_by_cnpj.get(cnpj, {})
        sector = cad.get("sector")
        ac = classify_asset_class(sector, None)
        cnpj_to_ac[cnpj] = ac
        cancel_dt = parse_iso_date(cad.get("cancel_date"))

        company_rows.append((
            tk,
            "BR",
            cad.get("name"),
            None,
            cad.get("cvm_code") or cvm_code_by_cnpj.get(cnpj),
            cnpj,
            sector,
            None,
            ac,
            "BRL",
            cad.get("status"),
            cancel_dt,
        ))
        b3_price_candidates.append((tk, cand_set))

    con.executemany(
        """
        INSERT OR REPLACE INTO raw_companies
        (ticker, market, name, cik, cvm_code, cnpj, sector, industry, asset_class, currency, cvm_status, cancel_date)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        company_rows,
    )
    print(f"[CVM] Canonical B3 companies registered (active + delisted): {len(company_rows)}")

    # Parse DFP 2011..2025 (annuals) and ITR 2014..2025 (quarters)
    target_cnpjs = set(cnpj_to_ticker.keys())

    def parse_cvm_zip(zpath: Path, is_itr: bool) -> tuple[list[tuple], list[tuple]]:
        # Step A: read root metadata CSV (dfp_cia_aberta_YYYY.csv / itr_cia_aberta_YYYY.csv) for REAL DT_RECEB!
        # Map (cnpj, dt_refer, versao) -> dt_receb AND (cnpj, dt_refer) -> earliest dt_receb (PIT!)
        meta_exact: dict[tuple[str, str, str], str] = {}
        meta_by_ref: dict[tuple[str, str], str] = {}
        flow_acc: dict[tuple[str, str, str | None, str], CvmAcc] = {}
        bal_acc: dict[tuple[str, str, str], CvmAcc] = {}
        pen_flow_acc: dict[tuple[str, str, str | None, str], CvmAcc] = {}
        pen_bal_acc: dict[tuple[str, str, str], CvmAcc] = {}
        cap_shares: dict[tuple[str, str], float] = {}

        with zipfile.ZipFile(zpath, "r") as zf:
            names = zf.namelist()
            # First pass: root metadata CSV for DT_RECEB
            for nm in names:
                low = nm.lower()
                if not low.endswith(".csv"):
                    continue
                if re.fullmatch(r"(dfp|itr)_cia_aberta_\d{4}\.csv", Path(low).name):
                    with zf.open(nm) as rf:
                        tf = io.TextIOWrapper(rf, encoding="latin-1", errors="replace", newline="")
                        rd = csv.DictReader(tf, delimiter=";")
                        if not rd.fieldnames:
                            continue
                        fm = {h.strip().lower(): h for h in rd.fieldnames}
                        kc = fm.get("cnpj_cia")
                        kr = fm.get("dt_refer")
                        kv = fm.get("versao")
                        krec = fm.get("dt_receb")
                        if not (kc and kr and krec):
                            continue
                        for row in rd:
                            cnpj = (row.get(kc) or "").strip()
                            if cnpj not in target_cnpjs:
                                continue
                            ref = (row.get(kr) or "").strip()[:10]
                            rec = (row.get(krec) or "").strip()[:10]
                            ver = (row.get(kv) or "").strip() if kv else ""
                            if len(ref) == 10 and len(rec) == 10:
                                if ver:
                                    meta_exact[(cnpj, ref, ver)] = rec
                                prev = meta_by_ref.get((cnpj, ref))
                                if prev is None or rec < prev:
                                    meta_by_ref[(cnpj, ref)] = rec

            # Second pass: statement CSVs + composicao_capital
            for nm in names:
                low = nm.lower()
                if not low.endswith(".csv"):
                    continue
                if "composicao_capital" in low:
                    with zf.open(nm) as rf:
                        tf = io.TextIOWrapper(rf, encoding="latin-1", errors="replace", newline="")
                        rd = csv.DictReader(tf, delimiter=";")
                        if not rd.fieldnames:
                            continue
                        fm = {h.strip().lower(): h for h in rd.fieldnames}
                        kc = fm.get("cnpj_cia")
                        kr = fm.get("dt_refer")
                        if not (kc and kr):
                            continue
                        kt = fm.get("qt_acao_total_cap_integr") or fm.get("qt_acao_total_cap_integral")
                        ko = fm.get("qt_acao_ordin_cap_integr") or fm.get("qt_acao_ordinaria_cap_integral")
                        kp = fm.get("qt_acao_pref_cap_integr") or fm.get("qt_acao_pref_cap_integral")
                        ktt = fm.get("qt_acao_total_tesouro") or fm.get("qt_acao_total_tesouraria")
                        kto = fm.get("qt_acao_ordin_tesouro") or fm.get("qt_acao_ordinaria_tesouraria")
                        ktp = fm.get("qt_acao_pref_tesouro") or fm.get("qt_acao_pref_tesouraria")
                        for row in rd:
                            cnpj = (row.get(kc) or "").strip()
                            if cnpj not in target_cnpjs:
                                continue
                            ref = (row.get(kr) or "").strip()[:10]
                            if len(ref) != 10:
                                continue
                            tot = to_float(row.get(kt)) if kt else None
                            if tot is None:
                                o = to_float(row.get(ko)) if ko else None
                                p = to_float(row.get(kp)) if kp else None
                                if o is not None or p is not None:
                                    tot = (o or 0.0) + (p or 0.0)
                            if tot is None or tot <= 0:
                                continue
                            tr = to_float(row.get(ktt)) if ktt else None
                            if tr is None:
                                to_v = to_float(row.get(kto)) if kto else None
                                tp_v = to_float(row.get(ktp)) if ktp else None
                                tr = (to_v or 0.0) + (tp_v or 0.0)
                            ex_tr = tot - (tr or 0.0)
                            if ex_tr > 0 and math.isfinite(ex_tr):
                                cap_shares[(cnpj, ref)] = ex_tr
                    continue

                if "_dre_con_" in low or "_dre_ind_" in low:
                    kind = "DRE"
                elif "_bpa_con_" in low or "_bpa_ind_" in low:
                    kind = "BPA"
                elif "_bpp_con_" in low or "_bpp_ind_" in low:
                    kind = "BPP"
                elif "_dfc_mi_con_" in low or "_dfc_mi_ind_" in low or "_dfc_md_con_" in low or "_dfc_md_ind_" in low:
                    kind = "DFC"
                else:
                    continue
                basis = "IND" if "_ind_" in low else "CON"
                is_flow = kind in ("DRE", "DFC")

                with zf.open(nm) as rf:
                    tf = io.TextIOWrapper(rf, encoding="latin-1", errors="replace", newline="")
                    rd = csv.DictReader(tf, delimiter=";")
                    if not rd.fieldnames:
                        continue
                    fm = {h.strip().lower(): h for h in rd.fieldnames}
                    kc = fm.get("cnpj_cia")
                    ko = fm.get("ordem_exerc")
                    kr = fm.get("dt_refer")
                    kend = fm.get("dt_fim_exerc") or kr
                    kst = fm.get("dt_ini_exerc")
                    kv = fm.get("versao")
                    ksc = fm.get("escala_moeda")
                    kcd = fm.get("cd_conta")
                    kds = fm.get("ds_conta")
                    kvl = fm.get("vl_conta")
                    if not (kc and kend and kcd and kds and kvl):
                        continue

                    for row in rd:
                        cnpj = (row.get(kc) or "").strip()
                        if cnpj not in target_cnpjs:
                            continue
                        is_pen = False
                        if ko:
                            ordem = (row.get(ko) or "").strip().upper()
                            if ordem in ("ÚLTIMO", "ULTIMO"):
                                is_pen = False
                            elif not is_itr and ordem in ("PENÚLTIMO", "PENULTIMO"):
                                is_pen = True
                            else:
                                continue
                        end = (row.get(kend) or "").strip()[:10]
                        if len(end) != 10:
                            continue
                        start = (row.get(kst) or "").strip()[:10] if kst else None
                        if start and len(start) != 10:
                            start = None
                        raw_val = to_float(row.get(kvl))
                        if raw_val is None:
                            continue
                        if not is_itr and is_flow and start:
                            d = days_between(start, end)
                            if d is None or not (330 <= d <= 385):
                                continue

                        val = raw_val * _cvm_scale(row.get(ksc) if ksc else None)
                        code = (row.get(kcd) or "").strip()
                        desc = (row.get(kds) or "").strip().lower()
                        ver = (row.get(kv) or "").strip() if kv else ""
                        ref = (row.get(kr) or end).strip()[:10]

                        # Real DT_RECEB lookup from root CSV
                        rec = meta_exact.get((cnpj, ref, ver)) or meta_by_ref.get((cnpj, ref))
                        if rec:
                            fdate = rec
                            est = False
                        else:
                            # Conservative fallback if CVM metadata row missing: +90d for DFP, +45d for ITR
                            ed = parse_iso_date(end)
                            if ed is None:
                                continue
                            from datetime import timedelta
                            fdate = (ed + timedelta(days=45 if is_itr else 90)).isoformat()
                            est = True

                        target_flow = pen_flow_acc if is_pen else flow_acc
                        target_bal = pen_bal_acc if is_pen else bal_acc
                        if is_flow:
                            key = (cnpj, end, start, basis)
                            acc = target_flow.get(key)
                            if acc is None:
                                acc = CvmAcc(cnpj, end, start, basis)
                                target_flow[key] = acc
                        else:
                            bkey = (cnpj, end, basis)
                            acc = target_bal.get(bkey)
                            if acc is None:
                                acc = CvmAcc(cnpj, end, None, basis)
                                target_bal[bkey] = acc
                        acc.update_meta(fdate, est, ver or None)

                        is_fin = cnpj_to_ac.get(cnpj) == "FINANCIAL"
                        if kind == "DRE":
                            if code.startswith("3.99."):
                                acc.record_eps(code, raw_val)
                                continue
                            if is_fin:
                                if code == "3.01" and acc.revenue is None:
                                    acc.revenue = val
                                if "resultado antes dos tributos" in desc or "antes do imposto" in desc:
                                    acc.pretax_income = val
                                if "imposto de renda e contribuição social" in desc or "ir e csll" in desc:
                                    acc.tax_expense = -val
                            else:
                                if code == "3.01":
                                    acc.revenue = val
                                elif code == "3.05":
                                    acc.ebit = val
                                elif code == "3.07":
                                    acc.pretax_income = val
                                elif code == "3.08":
                                    acc.tax_expense = -val
                            if desc in NET_INCOME_DESCRIPTIONS:
                                if acc.bottom_ni_code is None or len(code) <= len(acc.bottom_ni_code):
                                    acc.bottom_ni = val
                                    acc.bottom_ni_code = code
                            elif desc in (CONTROLLERS_DESCRIPTION, CONTROLLERS_DESCRIPTION_ASCII):
                                if acc.ctrl_ni_code is None or len(code) <= len(acc.ctrl_ni_code):
                                    acc.ctrl_ni = val
                                    acc.ctrl_ni_code = code
                        elif kind == "BPA" and not is_fin:
                            if code == "1.01.01":
                                acc.cash_10101 = val
                            elif code == "1.01.02":
                                acc.cash_10102 = val
                        elif kind == "BPP":
                            if not is_fin:
                                if code == "2.01.04":
                                    acc.debt_20104 = val
                                elif code == "2.02.01":
                                    acc.debt_20201 = val
                                elif code == "2.03":
                                    acc.eq_203 = val
                                elif code == "2.03.09":
                                    acc.min_20309 = val
                            if desc in EQUITY_DESCRIPTIONS:
                                acc.eq_203 = val
                            elif desc in NON_CONTROLLING_EQUITY_DESCRIPTIONS:
                                acc.min_20309 = val
                            elif desc in CONTROLLERS_EQUITY_DESCRIPTIONS:
                                acc.ctrl_eq_direct = val
                        elif kind == "DFC":
                            if not is_fin:
                                if code == "6.01":
                                    acc.ocf = val
                                elif code.startswith("6.02.") and _cvm_is_capex(desc, val):
                                    acc.capex_by_code[code] = val
                            if code.startswith("6.03.") and _cvm_is_dividend(desc):
                                acc.div_by_code[code] = val

        def _build_dfp_rows(f_acc: dict, b_acc: dict) -> list[tuple]:
            c_bal: dict[tuple[str, str], CvmAcc] = {}
            for (_, _, _), acc in b_acc.items():
                ce = (acc.cnpj, acc.period_end)
                prev = c_bal.get(ce)
                if prev is None or (prev.basis != "CON" and acc.basis == "CON"):
                    c_bal[ce] = acc
            c_flow: dict[tuple[str, str], CvmAcc] = {}
            for acc in f_acc.values():
                ce = (acc.cnpj, acc.period_end)
                prev = c_flow.get(ce)
                if prev is None or (prev.basis != "CON" and acc.basis == "CON"):
                    c_flow[ce] = acc
            out_rows: list[tuple] = []
            for cnpj, end in set(c_flow.keys()) | set(c_bal.keys()):
                tk = cnpj_to_ticker.get(cnpj)
                if not tk:
                    continue
                f = c_flow.get((cnpj, end))
                b = c_bal.get((cnpj, end))
                ni_v = f.resolved_ni() if f else None
                eq_v = b.resolved_equity() if b else None
                sh = _normalize_cvm_shares(
                    cap_shares.get((cnpj, end)),
                    f.revenue if f else None,
                    eq_v,
                    ni_v,
                    f.dre_eps if f else None,
                )
                capex_v = f.resolved_capex() if f else None
                div_raw = f.resolved_div() if f else None
                basis = (f.basis if f else b.basis) if (f or b) else "CON"
                fdate = max(f.filing_date if f else "", b.filing_date if b else "") or end
                est = (f.filing_estimated if f else True) and (b.filing_estimated if b else True)
                ver = (f.filing_version if f else None) or (b.filing_version if b else None)
                out_rows.append((
                    tk, "BR", end, "ANNUAL", f.period_start if f else None,
                    fdate, est, ver, basis,
                    f.revenue if f else None,
                    f.ebit if f else None,
                    ni_v,
                    f.ocf if f else None,
                    capex_v,
                    None,
                    b.resolved_debt() if b else None,
                    b.resolved_cash() if b else None,
                    eq_v,
                    b.min_20309 if b else None,
                    sh, sh,
                    abs(div_raw) if div_raw is not None else None,
                    f.tax_expense if f else None,
                    f.pretax_income if f else None,
                    "CVM_DFP",
                ))
            return out_rows

        rows: list[tuple] = []
        pen_rows: list[tuple] = []
        if not is_itr:
            rows = _build_dfp_rows(flow_acc, bal_acc)
            pen_rows = _build_dfp_rows(pen_flow_acc, pen_bal_acc)
        else:
            # Choose CON over IND for balance sheet
            chosen_bal: dict[tuple[str, str], CvmAcc] = {}
            for (_, _, _), acc in bal_acc.items():
                ce = (acc.cnpj, acc.period_end)
                prev = chosen_bal.get(ce)
                if prev is None or (prev.basis != "CON" and acc.basis == "CON"):
                    chosen_bal[ce] = acc

            # ITR: de-cumulate YTD flows (DFC + missing isolated DRE)
            by_cnpj: dict[str, list[CvmAcc]] = {}
            for acc in flow_acc.values():
                by_cnpj.setdefault(acc.cnpj, []).append(acc)

            def _sub(a: float | None, b: float | None) -> float | None:
                return (a - b) if (a is not None and b is not None) else None

            def _merge_dfc(
                dest: dict[str, tuple[float | None, float | None, float | None]],
                end_dt: str,
                ocf: float | None,
                capex: float | None,
                div: float | None,
            ) -> None:
                if ocf is None and capex is None and div is None:
                    return
                prev_d = dest.get(end_dt)
                if prev_d is None:
                    dest[end_dt] = (ocf, capex, div)
                else:
                    dest[end_dt] = (
                        ocf if ocf is not None else prev_d[0],
                        capex if capex is not None else prev_d[1],
                        div if div is not None else prev_d[2],
                    )

            for cnpj, accs in by_cnpj.items():
                tk = cnpj_to_ticker.get(cnpj)
                if not tk:
                    continue
                basis = "CON" if any(a.basis == "CON" for a in accs) else "IND"
                filt = [a for a in accs if a.basis == basis]
                iso_by_end: dict[str, CvmAcc] = {}
                ytd_by_start: dict[str, dict[str, CvmAcc]] = {}
                for r in filt:
                    if not r.period_start:
                        continue
                    d = days_between(r.period_start, r.period_end)
                    if d is None:
                        continue
                    if 68 <= d <= 112:
                        iso_by_end[r.period_end] = r
                        ytd_by_start.setdefault(r.period_start, {})[r.period_end] = r
                    elif 140 <= d <= 305:
                        ytd_by_start.setdefault(r.period_start, {})[r.period_end] = r

                dec_dfc: dict[str, tuple[float | None, float | None, float | None]] = {}
                dec_dre: dict[str, CvmAcc] = {}
                for _, end_map in ytd_by_start.items():
                    ordered = sorted(end_map.values(), key=lambda x: x.period_end)
                    for idx, curr in enumerate(ordered):
                        cd = days_between(curr.period_start, curr.period_end)
                        if cd is None:
                            continue
                        if 68 <= cd <= 112:
                            c_div = curr.resolved_div()
                            _merge_dfc(
                                dec_dfc,
                                curr.period_end,
                                curr.ocf,
                                curr.resolved_capex(),
                                abs(c_div) if c_div is not None else None,
                            )
                        elif idx > 0:
                            prev = ordered[idx - 1]
                            step = days_between(prev.period_end, curr.period_end)
                            if step is None or not (68 <= step <= 112):
                                continue
                            ocf = _sub(curr.ocf, prev.ocf)
                            c_cap, p_cap = curr.resolved_capex(), prev.resolved_capex()
                            capex = (c_cap - p_cap) if (c_cap is not None and p_cap is not None) else None
                            c_dv, p_dv = curr.resolved_div(), prev.resolved_div()
                            div = abs(c_dv - p_dv) if (c_dv is not None and p_dv is not None) else None
                            _merge_dfc(dec_dfc, curr.period_end, ocf, capex, div)
                            if curr.period_end not in iso_by_end:
                                syn = CvmAcc(cnpj, curr.period_end, prev.period_end, basis)
                                syn.update_meta(curr.filing_date, curr.filing_estimated, curr.filing_version)
                                syn.revenue = _sub(curr.revenue, prev.revenue)
                                syn.ebit = _sub(curr.ebit, prev.ebit)
                                syn.pretax_income = _sub(curr.pretax_income, prev.pretax_income)
                                syn.tax_expense = _sub(curr.tax_expense, prev.tax_expense)
                                syn.bottom_ni = _sub(curr.resolved_ni(), prev.resolved_ni())
                                syn.bottom_ni_code = "3.11"
                                dec_dre[curr.period_end] = syn

                for end in set(iso_by_end.keys()) | set(dec_dre.keys()):
                    f = iso_by_end.get(end) or dec_dre.get(end)
                    if not f:
                        continue
                    b = chosen_bal.get((cnpj, end))
                    dfc = dec_dfc.get(end)
                    ni_v = f.resolved_ni()
                    eq_v = b.resolved_equity() if b else None
                    sh = _normalize_cvm_shares(
                        cap_shares.get((cnpj, end)),
                        f.revenue,
                        eq_v,
                        ni_v,
                        f.dre_eps,
                        is_itr=True,
                    )
                    fdate = max(f.filing_date, b.filing_date if b else "") or end
                    est = f.filing_estimated and (b.filing_estimated if b else True)
                    f_div = f.resolved_div()
                    rows.append((
                        tk, "BR", end, "QUARTERLY", f.period_start,
                        fdate, est, f.filing_version or (b.filing_version if b else None), basis,
                        f.revenue, f.ebit, ni_v,
                        dfc[0] if dfc else f.ocf,
                        dfc[1] if dfc else f.resolved_capex(),
                        None,
                        b.resolved_debt() if b else None,
                        b.resolved_cash() if b else None,
                        eq_v,
                        b.min_20309 if b else None,
                        sh, sh,
                        dfc[2] if dfc else (abs(f_div) if f_div is not None else None),
                        f.tax_expense, f.pretax_income,
                        "CVM_ITR",
                    ))
        return rows, pen_rows

    con.execute("DELETE FROM raw_financial_periods WHERE market = 'BR'")
    total_dfp = 0
    ultimo_by_te: dict[tuple[str, str], tuple[str, float | None, float | None, float | None, float | None]] = {}
    pen_candidates: list[tuple] = []
    for year in range(2011, 2026):
        zpath = download_cached(
            CVM_DFP_URL.format(year=year),
            cvm_dir / f"dfp_cia_aberta_{year}.zip",
            headers=headers,
        )
        if not zpath:
            print(f"[CVM] DFP {year} not available, skipping.")
            continue
        rows, pen_rows = parse_cvm_zip(zpath, is_itr=False)
        if rows:
            _bulk_insert_periods(con, rows)
            total_dfp += len(rows)
            for r in rows:
                # r indices: 0=tk, 2=end, 5=fdate, 9=rev, 11=ni, 17=eq, 19=sh
                prev_u = ultimo_by_te.get((r[0], r[2]))
                if prev_u is None or r[5] >= prev_u[0]:
                    ultimo_by_te[(r[0], r[2])] = (r[5], r[9], r[11], r[17], r[19])
        if pen_rows:
            pen_candidates.extend(pen_rows)
        con.execute(
            "INSERT OR REPLACE INTO ingest_audit_log (source, item_key, status, rows_loaded, detail) VALUES (?, ?, ?, ?, ?)",
            ("CVM_DFP", str(year), "OK", len(rows), zpath.name),
        )
        print(f"[CVM] DFP {year}: {len(rows)} annual rows loaded.")

    # Emit comparative PENÚLTIMO rows ONLY when they represent a major material
    # accounting restatement (>100% & >100M BRL) over an existing ÚLTIMO filing,
    # keeping validated ÚLTIMO shares if PENÚLTIMO lacks reliable share scale.
    restated_pen_map: dict[tuple[str, str, str], tuple] = {}
    for pr in pen_candidates:
        tk, end, pen_fdate, pen_est = pr[0], pr[2], pr[5], pr[6]
        if pen_est:
            continue
        ult = ultimo_by_te.get((tk, end))
        if ult is None:
            continue
        ult_fdate, ult_rev, ult_ni, ult_eq, ult_sh = ult
        if pen_fdate <= ult_fdate:
            continue
        pen_rev, pen_ni, pen_eq, pen_sh = pr[9], pr[11], pr[17], pr[19]
        rev_chg = ult_rev is not None and pen_rev is not None and abs(pen_rev - ult_rev) > max(1.00 * abs(ult_rev), 1e8)
        ni_chg = ult_ni is not None and pen_ni is not None and abs(pen_ni - ult_ni) > max(1.00 * abs(ult_ni), 1e8)
        eq_chg = ult_eq is not None and pen_eq is not None and abs(pen_eq - ult_eq) > max(1.00 * abs(ult_eq), 1e8)
        if not (rev_chg or ni_chg or eq_chg):
            continue
        safe_sh = pen_sh
        if ult_sh is not None and ult_sh > 0:
            if safe_sh is None or safe_sh <= 0 or (max(safe_sh / ult_sh, ult_sh / safe_sh) > 1.5):
                safe_sh = ult_sh
        fixed = pr[:19] + (safe_sh, safe_sh) + pr[21:]
        restated_pen_map[(tk, end, pen_fdate)] = fixed
    if restated_pen_map:
        restated_pen = list(restated_pen_map.values())
        _bulk_insert_periods(con, restated_pen)
        total_dfp += len(restated_pen)
        print(f"[CVM] DFP comparative material restatements (PENULTIMO): {len(restated_pen)} rows loaded.")

    total_itr = 0
    for year in range(2014, 2026):
        zpath = download_cached(
            CVM_ITR_URL.format(year=year),
            cvm_dir / f"itr_cia_aberta_{year}.zip",
            headers=headers,
        )
        if not zpath:
            continue
        rows, _ = parse_cvm_zip(zpath, is_itr=True)
        if rows:
            _bulk_insert_periods(con, rows)
            total_itr += len(rows)
        con.execute(
            "INSERT OR REPLACE INTO ingest_audit_log (source, item_key, status, rows_loaded, detail) VALUES (?, ?, ?, ?, ?)",
            ("CVM_ITR", str(year), "OK", len(rows), zpath.name),
        )
        print(f"[CVM] ITR {year}: {len(rows)} quarterly rows loaded.")

    print(f"[CVM] Total loaded: {total_dfp} DFP annuals + {total_itr} ITR quarters.")
    return b3_price_candidates


# ===========================================================================
# 2. US / SEC EDGAR INGESTION (S&P 500 `companyfacts`, <= 8 req/s, PIT `filed`)
# ===========================================================================

REVENUE_TAGS = [
    "RevenueFromContractWithCustomerExcludingAssessedTax",
    "RevenueFromContractWithCustomerIncludingAssessedTax",
    "Revenues",
    "SalesRevenueNet",
    "RegulatedAndUnregulatedOperatingRevenue",
    "OperatingLeaseLeaseIncome",
    "LeaseIncome",
    "RealEstateRevenueNet",
    "InterestAndDividendIncomeOperating",
    "InterestIncomeExpenseNet",
]
EBIT_TAGS = ["OperatingIncomeLoss"]
INTEREST_EXPENSE_TAGS = [
    "InterestExpense",
    "InterestExpenseOperating",
    "InterestExpenseDebt",
    "InterestAndDebtExpense",
]
GROSS_PROFIT_TAGS = ["GrossProfit"]
OPEX_TAGS = ["OperatingExpenses"]
NET_INCOME_TAGS = [
    "NetIncomeLoss",
    "NetIncomeLossAvailableToCommonStockholdersBasic",
    "ProfitLoss",
]
OCF_TAGS = ["NetCashProvidedByUsedInOperatingActivities"]
CAPEX_TAGS = [
    "PaymentsToAcquirePropertyPlantAndEquipment",
    "PaymentsToAcquireProductiveAssets",
]
SBC_TAGS = ["ShareBasedCompensation", "AllocatedShareBasedCompensationExpense"]
EQUITY_TAGS = [
    "StockholdersEquity",
    "StockholdersEquityIncludingPortionAttributableToNoncontrollingInterest",
]
MINORITY_TAGS = ["MinorityInterest"]
CASH_TAGS = [
    "CashCashEquivalentsAndShortTermInvestments",
    "CashAndCashEquivalentsAtCarryingValue",
]
DEBT_NONCURRENT_TAGS = ["LongTermDebtNoncurrent", "LongTermDebtAndCapitalLeaseObligations"]
DEBT_TOTAL_LT_TAGS = [
    "LongTermDebt",
    "LongTermDebtAndCapitalLeaseObligationsIncludingCurrentMaturities",
    "DebtAndCapitalLeaseObligations",
    "DebtInstrumentCarryingAmount",
    "SeniorNotes",
    "NotesPayable",
    "UnsecuredLongTermDebt",
    "UnsecuredDebt",
]
DEBT_CURRENT_TOTAL_TAGS = ["DebtCurrent"]
DEBT_LT_CURRENT_TAGS = [
    "LongTermDebtCurrent",
    "LongTermDebtAndCapitalLeaseObligationsCurrent",
]
DEBT_SHORT_TERM_TAGS = ["ShortTermBorrowings", "CommercialPaper"]
DILUTED_SHARES_TAGS = ["WeightedAverageNumberOfDilutedSharesOutstanding"]
PERIOD_END_SHARES_TAGS = ["EntityCommonStockSharesOutstanding", "CommonStockSharesOutstanding"]
DIVIDENDS_PAID_TAGS = ["PaymentsOfDividendsCommonStock", "PaymentsOfDividends"]
TAX_TAGS = ["IncomeTaxExpenseBenefit"]
PRETAX_TAGS = [
    "IncomeLossFromContinuingOperationsBeforeIncomeTaxesExtraordinaryItemsNoncontrollingInterest",
    "IncomeLossFromContinuingOperationsBeforeIncomeTaxesMinorityInterestAndIncomeLossFromEquityMethodInvestments",
]

SHARE_TAGS = set(DILUTED_SHARES_TAGS + PERIOD_END_SHARES_TAGS)
WANTED_SEC_TAGS = set(
    REVENUE_TAGS + EBIT_TAGS + INTEREST_EXPENSE_TAGS + GROSS_PROFIT_TAGS + OPEX_TAGS
    + NET_INCOME_TAGS + OCF_TAGS + CAPEX_TAGS + SBC_TAGS
    + EQUITY_TAGS + MINORITY_TAGS + CASH_TAGS + DEBT_NONCURRENT_TAGS + DEBT_TOTAL_LT_TAGS
    + DEBT_CURRENT_TOTAL_TAGS + DEBT_LT_CURRENT_TAGS + DEBT_SHORT_TERM_TAGS
    + DILUTED_SHARES_TAGS + PERIOD_END_SHARES_TAGS + DIVIDENDS_PAID_TAGS
    + TAX_TAGS + PRETAX_TAGS
)
ANNUAL_FORMS = {"10-K", "10-K/A", "20-F", "20-F/A"}
QUARTER_FORMS = {"10-Q", "10-Q/A"}


@dataclass
class SecFact:
    start: str | None
    end: str
    filed: str
    form: str
    accn: str | None
    val: float


def parse_sec_companyfacts_pit(ticker: str, raw_json: dict, min_end_year: int = 2011) -> list[tuple]:
    """Extract Point-in-Time annual & quarterly periods from SEC EDGAR companyfacts.

    CRITICAL PIT RULE:
    SEC `companyfacts` repeats prior fiscal years in later 10-K comparative columns
    (e.g., FY2022 appears again with `filed = 2024-02-23` in the FY2023 10-K).
    To prevent comparative-column look-ahead leakage AND keep FY2022 visible at
    `rebalance_date = 2023-04-30`, we keep the EARLIEST `filed` date (as originally
    reported on the original 10-K/10-Q) per `(tag, period_end)`!
    """
    facts_root = raw_json.get("facts") or {}
    tag_facts: dict[str, list[SecFact]] = {}

    for ns in ("us-gaap", "dei"):
        ns_obj = facts_root.get(ns)
        if not isinstance(ns_obj, dict):
            continue
        for tag in WANTED_SEC_TAGS:
            tag_obj = ns_obj.get(tag)
            if not isinstance(tag_obj, dict):
                continue
            units = tag_obj.get("units") or {}
            exp_unit = "shares" if tag in SHARE_TAGS else "USD"
            arr = None
            for uk, uv in units.items():
                if uk.lower() == exp_unit.lower() and isinstance(uv, list):
                    arr = uv
                    break
            if not arr:
                continue
            out_list = tag_facts.setdefault(tag, [])
            for item in arr:
                form = item.get("form") or ""
                if form not in ANNUAL_FORMS and form not in QUARTER_FORMS:
                    continue
                end = (item.get("end") or "")[:10]
                if len(end) != 10:
                    continue
                try:
                    if int(end[:4]) < min_end_year:
                        continue
                except ValueError:
                    continue
                filed = (item.get("filed") or "")[:10]
                if len(filed) != 10 or filed < end:
                    continue
                v = item.get("val")
                if v is None:
                    continue
                try:
                    fv = float(v)
                except (TypeError, ValueError):
                    continue
                if not math.isfinite(fv):
                    continue
                start = (item.get("start") or "")[:10] or None
                if start and len(start) != 10:
                    start = None
                out_list.append(SecFact(start, end, filed, form, item.get("accn"), fv))

    def resolve_flow(
        tags: list[str],
        is_annual: bool,
        pick_latest: bool = False,
        max_filed_by_end: dict[str, str] | None = None,
    ) -> dict[str, SecFact]:
        if not pick_latest:
            best_by_end: dict[str, tuple[str, int, SecFact]] = {}
            for tag_idx, tag in enumerate(tags):
                per_tag: dict[str, SecFact] = {}
                for f in tag_facts.get(tag, ()):
                    if is_annual and f.form not in ANNUAL_FORMS:
                        continue
                    if not is_annual and f.form not in QUARTER_FORMS:
                        continue
                    if max_filed_by_end is not None:
                        lim = max_filed_by_end.get(f.end)
                        if lim is None or f.filed > lim:
                            continue
                    if not f.start:
                        continue
                    d = days_between(f.start, f.end)
                    if d is None:
                        continue
                    if is_annual and not (330 <= d <= 385):
                        continue
                    if not is_annual and not (68 <= d <= 112):
                        continue
                    prev = per_tag.get(f.end)
                    if prev is None or f.filed < prev.filed:
                        per_tag[f.end] = f
                for end, fp in per_tag.items():
                    cand = (fp.filed, tag_idx, fp)
                    prev_b = best_by_end.get(end)
                    if prev_b is None or (cand[0], cand[1]) < (prev_b[0], prev_b[1]):
                        best_by_end[end] = cand
            return {e: v[2] for e, v in best_by_end.items()}

        merged: dict[str, SecFact] = {}
        for tag in tags:
            per_tag: dict[str, SecFact] = {}
            for f in tag_facts.get(tag, ()):
                if is_annual and f.form not in ANNUAL_FORMS:
                    continue
                if not is_annual and f.form not in QUARTER_FORMS:
                    continue
                if max_filed_by_end is not None:
                    lim = max_filed_by_end.get(f.end)
                    if lim is None or f.filed > lim:
                        continue
                if not f.start:
                    continue
                d = days_between(f.start, f.end)
                if d is None:
                    continue
                if is_annual and not (330 <= d <= 385):
                    continue
                if not is_annual and not (68 <= d <= 112):
                    continue
                prev = per_tag.get(f.end)
                if prev is None or f.filed > prev.filed:
                    per_tag[f.end] = f
            for end, fp in per_tag.items():
                merged.setdefault(end, fp)
        return merged

    def resolve_quarter_flow(tags: list[str], pick_latest: bool = False) -> dict[str, SecFact]:
        if not pick_latest:
            best_by_end: dict[str, tuple[str, int, SecFact]] = {}
            for tag_idx, tag in enumerate(tags):
                isolated: dict[str, SecFact] = {}
                ytd_by_start: dict[str, dict[str, SecFact]] = {}
                for f in tag_facts.get(tag, ()):
                    if f.form not in QUARTER_FORMS or not f.start:
                        continue
                    d = days_between(f.start, f.end)
                    if d is None:
                        continue
                    if 68 <= d <= 112:
                        prev = isolated.get(f.end)
                        if prev is None or f.filed < prev.filed:
                            isolated[f.end] = f
                        ym = ytd_by_start.setdefault(f.start, {})
                        py = ym.get(f.end)
                        if py is None or f.filed < py.filed:
                            ym[f.end] = f
                    elif 140 <= d <= 305:
                        ym = ytd_by_start.setdefault(f.start, {})
                        py = ym.get(f.end)
                        if py is None or f.filed < py.filed:
                            ym[f.end] = f
                for _, end_map in ytd_by_start.items():
                    if len(end_map) < 2:
                        continue
                    ordered = sorted(end_map.values(), key=lambda x: x.end)
                    for idx in range(1, len(ordered)):
                        prev, curr = ordered[idx - 1], ordered[idx]
                        if curr.end in isolated:
                            continue
                        step = days_between(prev.end, curr.end)
                        if step is not None and 68 <= step <= 112:
                            isolated[curr.end] = SecFact(
                                start=prev.end,
                                end=curr.end,
                                filed=max(curr.filed, prev.filed),
                                form=curr.form,
                                accn=curr.accn,
                                val=curr.val - prev.val,
                            )
                for end, fp in isolated.items():
                    cand = (fp.filed, tag_idx, fp)
                    prev_b = best_by_end.get(end)
                    if prev_b is None or (cand[0], cand[1]) < (prev_b[0], prev_b[1]):
                        best_by_end[end] = cand
            return {e: v[2] for e, v in best_by_end.items()}

        merged: dict[str, SecFact] = {}
        for tag in tags:
            isolated: dict[str, SecFact] = {}
            ytd_by_start: dict[str, dict[str, SecFact]] = {}
            for f in tag_facts.get(tag, ()):
                if f.form not in QUARTER_FORMS or not f.start:
                    continue
                d = days_between(f.start, f.end)
                if d is None:
                    continue
                if 68 <= d <= 112:
                    prev = isolated.get(f.end)
                    if prev is None or f.filed > prev.filed:
                        isolated[f.end] = f
                    ym = ytd_by_start.setdefault(f.start, {})
                    py = ym.get(f.end)
                    if py is None or f.filed > py.filed:
                        ym[f.end] = f
                elif 140 <= d <= 305:
                    ym = ytd_by_start.setdefault(f.start, {})
                    py = ym.get(f.end)
                    if py is None or f.filed > py.filed:
                        ym[f.end] = f
            for _, end_map in ytd_by_start.items():
                if len(end_map) < 2:
                    continue
                ordered = sorted(end_map.values(), key=lambda x: x.end)
                for idx in range(1, len(ordered)):
                    prev, curr = ordered[idx - 1], ordered[idx]
                    if curr.end in isolated:
                        continue
                    step = days_between(prev.end, curr.end)
                    if step is not None and 68 <= step <= 112:
                        isolated[curr.end] = SecFact(
                            start=prev.end,
                            end=curr.end,
                            filed=max(curr.filed, prev.filed),
                            form=curr.form,
                            accn=curr.accn,
                            val=curr.val - prev.val,
                        )
            for end, fp in isolated.items():
                merged.setdefault(end, fp)
        return merged

    def resolve_instant(
        tags: list[str],
        is_annual: bool,
        pick_latest: bool = False,
        max_filed_by_end: dict[str, str] | None = None,
    ) -> dict[str, SecFact]:
        if not pick_latest:
            best_by_end: dict[str, tuple[str, int, SecFact]] = {}
            for tag_idx, tag in enumerate(tags):
                per_tag: dict[str, SecFact] = {}
                for f in tag_facts.get(tag, ()):
                    if is_annual and f.form not in ANNUAL_FORMS:
                        continue
                    if not is_annual and f.form not in QUARTER_FORMS:
                        continue
                    if max_filed_by_end is not None:
                        lim = max_filed_by_end.get(f.end)
                        if lim is None or f.filed > lim:
                            continue
                    prev = per_tag.get(f.end)
                    if prev is None or f.filed < prev.filed:
                        per_tag[f.end] = f
                for end, fp in per_tag.items():
                    cand = (fp.filed, tag_idx, fp)
                    prev_b = best_by_end.get(end)
                    if prev_b is None or (cand[0], cand[1]) < (prev_b[0], prev_b[1]):
                        best_by_end[end] = cand
            return {e: v[2] for e, v in best_by_end.items()}

        merged: dict[str, SecFact] = {}
        for tag in tags:
            per_tag: dict[str, SecFact] = {}
            for f in tag_facts.get(tag, ()):
                if is_annual and f.form not in ANNUAL_FORMS:
                    continue
                if not is_annual and f.form not in QUARTER_FORMS:
                    continue
                if max_filed_by_end is not None:
                    lim = max_filed_by_end.get(f.end)
                    if lim is None or f.filed > lim:
                        continue
                prev = per_tag.get(f.end)
                if prev is None or f.filed > prev.filed:
                    per_tag[f.end] = f
            for end, fp in per_tag.items():
                merged.setdefault(end, fp)
        return merged

    def _normalize_sec_share_val(
        raw_val: float,
        same_vintage_entity: float | None,
        fallback_ref: float | None,
        rev_val: float | None,
        eq_val: float | None,
        is_annual: bool,
    ) -> float:
        if raw_val <= 0.0 or not math.isfinite(raw_val):
            return raw_val
        if same_vintage_entity is not None and same_vintage_entity > 0.0:
            down_r = same_vintage_entity / raw_val
            if 500_000.0 <= down_r <= 2_000_000.0:
                return raw_val * 1_000_000.0
            if 500.0 <= down_r <= 2_000.0:
                return raw_val * 1_000.0
            up_r = raw_val / same_vintage_entity
            if 500_000.0 <= up_r <= 2_000_000.0:
                return raw_val / 1_000_000.0
            if 500.0 <= up_r <= 2_000.0:
                return raw_val / 1_000.0
            return raw_val
        ann_rev = (rev_val if is_annual else rev_val * 4.0) if (rev_val is not None and rev_val > 0.0) else 0.0
        abs_eq = abs(eq_val) if eq_val is not None else 0.0
        if (ann_rev / raw_val > 50_000.0) or (abs_eq / raw_val > 50_000.0):
            if fallback_ref is not None and fallback_ref > 0.0:
                r = fallback_ref / raw_val
                if 500_000.0 <= r <= 2_000_000.0:
                    return raw_val * 1_000_000.0
                if 500.0 <= r <= 2_000.0:
                    return raw_val * 1_000.0
            if raw_val < 25_000.0:
                return raw_val * 1_000_000.0
            if raw_val < 5_000_000.0:
                return raw_val * 1_000.0
        if fallback_ref is not None and fallback_ref > 0.0:
            up = raw_val / fallback_ref
            if 500_000.0 <= up <= 2_000_000.0:
                return raw_val / 1_000_000.0
            if 500.0 <= up <= 2_000.0 and raw_val > 1_000_000_000.0:
                return raw_val / 1_000.0
        return raw_val

    def _resolve_aligned_sec_shares(
        ends: list[str],
        is_annual: bool,
        rev_by_end: dict[str, SecFact],
        eq_by_end: dict[str, SecFact],
        pick_latest: bool,
        max_filed_by_end: dict[str, str] | None = None,
    ) -> dict[str, tuple[float | None, float | None, str, str | None]]:
        if not ends:
            return {}
        allowed_forms = ANNUAL_FORMS if is_annual else QUARTER_FORMS
        end_set = set(ends)

        all_entity = [
            f for f in tag_facts.get("EntityCommonStockSharesOutstanding", ())
            if f.val > 0.0 and math.isfinite(f.val)
        ]
        ent_vals = sorted(f.val for f in all_entity)
        ticker_ent_med = None
        if ent_vals:
            m = len(ent_vals) // 2
            ticker_ent_med = ent_vals[m] if len(ent_vals) % 2 == 1 else 0.5 * (ent_vals[m - 1] + ent_vals[m])

        def _vkey(f: SecFact) -> str:
            return f.accn if f.accn else f.filed

        # slot dict: end -> vk -> dict
        slots_by_end: dict[str, dict[str, dict]] = {}
        vintages_by_end: dict[str, set[str]] = {}
        for tag in (NET_INCOME_TAGS + REVENUE_TAGS + EQUITY_TAGS + PERIOD_END_SHARES_TAGS + DILUTED_SHARES_TAGS):
            for f in tag_facts.get(tag, ()):
                if f.form in allowed_forms and f.end in end_set:
                    if max_filed_by_end is not None and f.filed > max_filed_by_end.get(f.end, ""):
                        continue
                    vintages_by_end.setdefault(f.end, set()).add(_vkey(f))

        def _get_slot(e: str, vk: str) -> dict:
            em = slots_by_end.setdefault(e, {})
            sl = em.get(vk)
            if sl is None:
                sl = {"comm": None, "ent": None, "ent_dist": 10**9, "dil": None, "dil_iso": False, "dil_days": 10**9}
                em[vk] = sl
            return sl

        for f in tag_facts.get("CommonStockSharesOutstanding", ()):
            if f.form not in allowed_forms or f.end not in end_set or f.val <= 0.0:
                continue
            if max_filed_by_end is not None and f.filed > max_filed_by_end.get(f.end, ""):
                continue
            sl = _get_slot(f.end, _vkey(f))
            prev = sl["comm"]
            if prev is None or (f.filed >= prev.filed if pick_latest else f.filed < prev.filed):
                sl["comm"] = f

        for tag in DILUTED_SHARES_TAGS:
            for f in tag_facts.get(tag, ()):
                if f.form not in allowed_forms or f.end not in end_set or f.val <= 0.0 or not f.start:
                    continue
                if max_filed_by_end is not None and f.filed > max_filed_by_end.get(f.end, ""):
                    continue
                d = days_between(f.start, f.end)
                if d is None:
                    continue
                if is_annual:
                    if not (330 <= d <= 385):
                        continue
                    is_iso = True
                else:
                    if 68 <= d <= 112:
                        is_iso = True
                    elif 140 <= d <= 305:
                        is_iso = False
                    else:
                        continue
                sl = _get_slot(f.end, _vkey(f))
                prev = sl["dil"]
                better = False
                if prev is None:
                    better = True
                elif is_iso and not sl["dil_iso"]:
                    better = True
                elif is_iso == sl["dil_iso"]:
                    if not is_iso and d < sl["dil_days"]:
                        better = True
                    elif d == sl["dil_days"] and (f.filed >= prev.filed if pick_latest else f.filed < prev.filed):
                        better = True
                if better:
                    sl["dil"] = f
                    sl["dil_iso"] = is_iso
                    sl["dil_days"] = d

        ends_by_vintage: dict[str, list[str]] = {}
        for e, vks in vintages_by_end.items():
            for vk in vks:
                ends_by_vintage.setdefault(vk, []).append(e)

        for f in all_entity:
            if f.form not in allowed_forms:
                continue
            vk = _vkey(f)
            cands = ends_by_vintage.get(vk)
            if cands is not None:
                for e in cands:
                    if max_filed_by_end is not None and f.filed > max_filed_by_end.get(e, ""):
                        continue
                    d = days_between(e, f.end)
                    if d is None or not (-15 <= d <= 75):
                        continue
                    dist = abs(d)
                    sl = _get_slot(e, vk)
                    prev = sl["ent"]
                    if prev is None or dist < sl["ent_dist"] or (
                        dist == sl["ent_dist"] and (f.filed >= prev.filed if pick_latest else f.filed < prev.filed)
                    ):
                        sl["ent"] = f
                        sl["ent_dist"] = dist
            elif f.end in end_set:
                if max_filed_by_end is not None and f.filed > max_filed_by_end.get(f.end, ""):
                    continue
                sl = _get_slot(f.end, vk)
                prev = sl["ent"]
                if prev is None or 0 < sl["ent_dist"] or (
                    sl["ent_dist"] == 0 and (f.filed >= prev.filed if pick_latest else f.filed < prev.filed)
                ):
                    sl["ent"] = f
                    sl["ent_dist"] = 0

        out: dict[str, tuple[float | None, float | None, str, str | None]] = {}
        for end in ends:
            slot_map = slots_by_end.get(end)
            if not slot_map:
                continue
            rev_val = rev_by_end[end].val if end in rev_by_end else None
            eq_val = eq_by_end[end].val if end in eq_by_end else None
            best_pair = None
            best_tier = -1
            for sl in slot_map.values():
                ent_raw = sl["ent"].val if sl["ent"] is not None else None
                ref0 = ent_raw if ent_raw is not None else ticker_ent_med
                comm = _normalize_sec_share_val(sl["comm"].val, ent_raw, ref0, rev_val, eq_val, is_annual) if sl["comm"] is not None else None
                dil = _normalize_sec_share_val(sl["dil"].val, ent_raw, ref0 if ref0 is not None else comm, rev_val, eq_val, is_annual) if sl["dil"] is not None else None
                if comm is not None and ent_raw is None and dil is not None:
                    comm = _normalize_sec_share_val(sl["comm"].val, None, dil, rev_val, eq_val, is_annual)
                if comm is not None and ent_raw is not None:
                    div_ratio = max(comm / ent_raw, ent_raw / comm)
                    entity_matches_dil = dil is not None and abs(dil / ent_raw - 1.0) < abs(dil / comm - 1.0)
                    pe = ent_raw if (div_ratio > 1.18 and entity_matches_dil) else comm
                elif comm is not None:
                    pe = comm
                elif ent_raw is not None and sl["ent_dist"] > 0 and dil is not None and max(ent_raw / dil, dil / ent_raw) > 10.0:
                    pe = None
                else:
                    pe = ent_raw
                if pe is None and dil is None:
                    continue
                if pe is not None and dil is not None and max(pe / dil, dil / pe) < 1.35:
                    tier = 3
                elif pe is not None and dil is not None:
                    tier = 2
                else:
                    tier = 1
                filed = ""
                accn = None
                for fp in (sl["comm"], sl["ent"], sl["dil"]):
                    if fp is not None and fp.filed >= filed:
                        filed = fp.filed
                        accn = fp.accn or accn
                if best_pair is None or tier > best_tier or (
                    tier == best_tier and (filed >= best_pair[2] if pick_latest else filed < best_pair[2])
                ):
                    best_tier = tier
                    best_pair = (pe, dil, filed, accn)
            if best_pair is not None:
                # If a comparative 10-K vintage at `cutoff[end]` restates diluted shares after a stock split
                # (e.g. NVDA/AVGO/ANET 3rd comparative income-statement year lacks Balance Sheet CommonStock),
                # scale the older tier-3 pair to the post-split basis so shares match `fdate = cutoff[end]`.
                if pick_latest and max_filed_by_end is not None:
                    lim = max_filed_by_end.get(end, "")
                    if lim and best_pair[2] < lim and best_pair[1] is not None and best_pair[1] > 0:
                        best_new_dil = None
                        best_new_accn = None
                        for sl in slot_map.values():
                            if sl["dil"] is not None and sl["dil"].filed == lim:
                                d_new = _normalize_sec_share_val(
                                    sl["dil"].val,
                                    sl["ent"].val if sl["ent"] is not None else None,
                                    ticker_ent_med,
                                    rev_val,
                                    eq_val,
                                    is_annual,
                                )
                                if d_new is not None and d_new > 0:
                                    best_new_dil = d_new
                                    best_new_accn = sl["dil"].accn
                        if best_new_dil is not None:
                            ratio = best_new_dil / best_pair[1]
                            if max(ratio, 1.0 / ratio) >= 1.5:
                                new_pe = best_pair[0] * ratio if best_pair[0] is not None else None
                                best_pair = (new_pe, best_new_dil, lim, best_new_accn or best_pair[3])
                out[end] = best_pair
        return out

    def resolve_debt(
        is_annual: bool,
        pick_latest: bool = False,
        max_filed_by_end: dict[str, str] | None = None,
    ) -> dict[str, tuple[float, str]]:
        nc = resolve_instant(DEBT_NONCURRENT_TAGS, is_annual, pick_latest, max_filed_by_end)
        tlt = resolve_instant(DEBT_TOTAL_LT_TAGS, is_annual, pick_latest, max_filed_by_end)
        dc = resolve_instant(DEBT_CURRENT_TOTAL_TAGS, is_annual, pick_latest, max_filed_by_end)
        ltc = resolve_instant(DEBT_LT_CURRENT_TAGS, is_annual, pick_latest, max_filed_by_end)
        stb = resolve_instant(DEBT_SHORT_TERM_TAGS, is_annual, pick_latest, max_filed_by_end)
        out: dict[str, tuple[float, str]] = {}
        for end in set(nc) | set(tlt) | set(dc) | set(ltc) | set(stb):
            v_nc = nc[end].val if end in nc else None
            v_tlt = tlt[end].val if end in tlt else None
            v_dc = dc[end].val if end in dc else None
            v_ltc = ltc[end].val if end in ltc else None
            v_stb = stb[end].val if end in stb else None
            used_filed: list[str] = []
            if v_nc is not None:
                used_filed.append(nc[end].filed)
                if v_dc is not None:
                    curr_leg = v_dc
                    used_filed.append(dc[end].filed)
                else:
                    curr_leg = (v_ltc or 0.0) + (v_stb or 0.0)
                    if end in ltc:
                        used_filed.append(ltc[end].filed)
                    if end in stb:
                        used_filed.append(stb[end].filed)
                tot = v_nc + curr_leg
            elif v_tlt is not None:
                used_filed.append(tlt[end].filed)
                if end in stb:
                    used_filed.append(stb[end].filed)
                tot = v_tlt + (v_stb or 0.0)
            elif v_dc is not None:
                used_filed.append(dc[end].filed)
                tot = v_dc
            elif v_ltc is not None or v_stb is not None:
                if end in ltc:
                    used_filed.append(ltc[end].filed)
                if end in stb:
                    used_filed.append(stb[end].filed)
                tot = (v_ltc or 0.0) + (v_stb or 0.0)
            else:
                tot = None
            if tot is not None and math.isfinite(tot):
                out[end] = (tot, max(used_filed) if used_filed else "")
        return out

    emitted_by_pk: dict[tuple[str, str, str], tuple] = {}

    def _derive_ebit(rep: float | None, pretax: float | None, intr: float | None, gp: float | None, opex: float | None) -> float | None:
        if rep is not None:
            return rep
        if pretax is not None and intr is not None:
            return pretax + abs(intr)
        if gp is not None and opex is not None:
            return gp - abs(opex)
        return None

    # Annuals: emit EVERY distinct anchor filing vintage (e.g. original 10-K + comparative restatements)
    # with ALL facts strictly aligned to `f.filed <= vintage_filed` (zero look-ahead leakage!).
    ann_vintages_by_end: dict[str, set[str]] = {}
    for tag in (NET_INCOME_TAGS + REVENUE_TAGS):
        for f in tag_facts.get(tag, ()):
            if f.form in ANNUAL_FORMS and f.start:
                d = days_between(f.start, f.end)
                if d is not None and 330 <= d <= 385:
                    ann_vintages_by_end.setdefault(f.end, set()).add(f.filed)
    # Only use EQUITY_TAGS vintages for periods that have no income-statement anchor,
    # avoiding 3-year-old Statement of Stockholders' Equity opening balances from post-split 10-Ks.
    ni_rev_ends = set(ann_vintages_by_end)
    for tag in EQUITY_TAGS:
        for f in tag_facts.get(tag, ()):
            if f.form in ANNUAL_FORMS and f.end not in ni_rev_ends:
                ann_vintages_by_end.setdefault(f.end, set()).add(f.filed)

    ann_vintage_lists: dict[str, list[str]] = {e: sorted(vs) for e, vs in ann_vintages_by_end.items()}
    max_ann_vintages = max((len(vs) for vs in ann_vintage_lists.values()), default=0)

    for k in range(max_ann_vintages):
        cutoff = {e: vs[k] for e, vs in ann_vintage_lists.items() if k < len(vs)}
        ann_rev = resolve_flow(REVENUE_TAGS, True, True, cutoff)
        ann_ebit = resolve_flow(EBIT_TAGS, True, True, cutoff)
        ann_int = resolve_flow(INTEREST_EXPENSE_TAGS, True, True, cutoff)
        ann_gp = resolve_flow(GROSS_PROFIT_TAGS, True, True, cutoff)
        ann_opex = resolve_flow(OPEX_TAGS, True, True, cutoff)
        ann_ni = resolve_flow(NET_INCOME_TAGS, True, True, cutoff)
        ann_ocf = resolve_flow(OCF_TAGS, True, True, cutoff)
        ann_capex = resolve_flow(CAPEX_TAGS, True, True, cutoff)
        ann_sbc = resolve_flow(SBC_TAGS, True, True, cutoff)
        ann_div = resolve_flow(DIVIDENDS_PAID_TAGS, True, True, cutoff)
        ann_tax = resolve_flow(TAX_TAGS, True, True, cutoff)
        ann_pretax = resolve_flow(PRETAX_TAGS, True, True, cutoff)
        ann_eq = resolve_instant(EQUITY_TAGS, True, True, cutoff)
        ann_min = resolve_instant(MINORITY_TAGS, True, True, cutoff)
        ann_cash = resolve_instant(CASH_TAGS, True, True, cutoff)
        ann_debt = resolve_debt(True, True, cutoff)
        ann_ends = sorted(cutoff.keys())
        ann_shares = _resolve_aligned_sec_shares(ann_ends, True, ann_rev, ann_eq, True, cutoff)

        for end in ann_ends:
            anchor = ann_ni.get(end) or ann_rev.get(end) or ann_eq.get(end)
            if not anchor:
                continue
            sp = ann_shares.get(end)
            fdate = cutoff[end]
            accn = anchor.accn or (sp[3] if sp else None)
            ebit_v = _derive_ebit(
                ann_ebit[end].val if end in ann_ebit else None,
                ann_pretax[end].val if end in ann_pretax else None,
                ann_int[end].val if end in ann_int else None,
                ann_gp[end].val if end in ann_gp else None,
                ann_opex[end].val if end in ann_opex else None,
            )
            emitted_by_pk.setdefault(
                (end, "ANNUAL", fdate),
                (
                    ticker, "US", end, "ANNUAL", anchor.start,
                    fdate, False, accn, "CON",
                    ann_rev[end].val if end in ann_rev else None,
                    ebit_v,
                    ann_ni[end].val if end in ann_ni else None,
                    ann_ocf[end].val if end in ann_ocf else None,
                    ann_capex[end].val if end in ann_capex else None,
                    ann_sbc[end].val if end in ann_sbc else None,
                    ann_debt[end][0] if end in ann_debt else None,
                    ann_cash[end].val if end in ann_cash else None,
                    ann_eq[end].val if end in ann_eq else None,
                    ann_min[end].val if end in ann_min else None,
                    sp[0] if sp else None,
                    sp[1] if sp else None,
                    ann_div[end].val if end in ann_div else None,
                    ann_tax[end].val if end in ann_tax else None,
                    ann_pretax[end].val if end in ann_pretax else None,
                    "SEC_10K",
                ),
            )

    # Quarters: emit BOTH earliest as-reported AND latest restated versions, never back-dating fdate
    for pick_latest in (False, True):
        q_rev = resolve_quarter_flow(REVENUE_TAGS, pick_latest)
        q_ebit = resolve_quarter_flow(EBIT_TAGS, pick_latest)
        q_int = resolve_quarter_flow(INTEREST_EXPENSE_TAGS, pick_latest)
        q_gp = resolve_quarter_flow(GROSS_PROFIT_TAGS, pick_latest)
        q_opex = resolve_quarter_flow(OPEX_TAGS, pick_latest)
        q_ni = resolve_quarter_flow(NET_INCOME_TAGS, pick_latest)
        q_ocf = resolve_quarter_flow(OCF_TAGS, pick_latest)
        q_capex = resolve_quarter_flow(CAPEX_TAGS, pick_latest)
        q_sbc = resolve_quarter_flow(SBC_TAGS, pick_latest)
        q_div = resolve_quarter_flow(DIVIDENDS_PAID_TAGS, pick_latest)
        q_tax = resolve_quarter_flow(TAX_TAGS, pick_latest)
        q_pretax = resolve_quarter_flow(PRETAX_TAGS, pick_latest)
        q_eq = resolve_instant(EQUITY_TAGS, False, pick_latest)
        q_min = resolve_instant(MINORITY_TAGS, False, pick_latest)
        q_cash = resolve_instant(CASH_TAGS, False, pick_latest)
        q_debt = resolve_debt(False, pick_latest)
        q_ends = sorted(set(q_ni) | set(q_rev))
        q_shares = _resolve_aligned_sec_shares(q_ends, False, q_rev, q_eq, pick_latest)

        for end in q_ends:
            anchor = q_ni.get(end) or q_rev.get(end)
            if not anchor:
                continue
            sp = q_shares.get(end)
            row_filed = [anchor.filed]
            for d_map in (q_rev, q_ebit, q_int, q_gp, q_opex, q_ni, q_ocf, q_capex, q_sbc, q_div, q_tax, q_pretax, q_eq, q_min, q_cash):
                if end in d_map and d_map[end].filed:
                    row_filed.append(d_map[end].filed)
            if end in q_debt and q_debt[end][1]:
                row_filed.append(q_debt[end][1])
            if sp and sp[2]:
                row_filed.append(sp[2])
            fdate = max(row_filed)
            accn = anchor.accn
            q_ebit_v = _derive_ebit(
                q_ebit[end].val if end in q_ebit else None,
                q_pretax[end].val if end in q_pretax else None,
                q_int[end].val if end in q_int else None,
                q_gp[end].val if end in q_gp else None,
                q_opex[end].val if end in q_opex else None,
            )
            emitted_by_pk.setdefault(
                (end, "QUARTERLY", fdate),
                (
                    ticker, "US", end, "QUARTERLY", anchor.start,
                    fdate, False, accn, "CON",
                    q_rev[end].val if end in q_rev else None,
                    q_ebit_v,
                    q_ni[end].val if end in q_ni else None,
                    q_ocf[end].val if end in q_ocf else None,
                    q_capex[end].val if end in q_capex else None,
                    q_sbc[end].val if end in q_sbc else None,
                    q_debt[end][0] if end in q_debt else None,
                    q_cash[end].val if end in q_cash else None,
                    q_eq[end].val if end in q_eq else None,
                    q_min[end].val if end in q_min else None,
                    sp[0] if sp else None,
                    sp[1] if sp else None,
                    q_div[end].val if end in q_div else None,
                    q_tax[end].val if end in q_tax else None,
                    q_pretax[end].val if end in q_pretax else None,
                    "SEC_10Q",
                ),
            )

    return list(emitted_by_pk.values())


def ingest_us_sec(con, max_us: int | None = None) -> list[str]:
    """Download & ingest SEC EDGAR companyfacts for S&P 500 universe (strict <= 7.5 req/s)."""
    universe = json.loads(SP500_ASSET_PATH.read_text(encoding="utf-8"))
    if max_us:
        universe = universe[:max_us]

    # Deduplicate share classes sharing the same CIK (e.g. GOOG/GOOGL, FOX/FOXA, NWS/NWSA)
    seen_ciks: set[str] = set()
    unique_entries: list[dict] = []
    for entry in universe:
        cik = str(entry["cik"]).zfill(10)
        if cik in seen_ciks:
            continue
        seen_ciks.add(cik)
        unique_entries.append({**entry, "cik": cik})

    company_rows = []
    for e in unique_entries:
        ac = classify_asset_class(e.get("sector"), None)
        company_rows.append((
            e["ticker"], "US", e.get("name"), e["cik"], None, None,
            e.get("sector"), None, ac, "USD", "ACTIVE", None,
        ))
    con.executemany(
        """
        INSERT OR REPLACE INTO raw_companies
        (ticker, market, name, cik, cvm_code, cnpj, sector, industry, asset_class, currency, cvm_status, cancel_date)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """,
        company_rows,
    )

    sec_dir = CACHE_DIR / "sec"
    sec_dir.mkdir(parents=True, exist_ok=True)
    limiter = TokenBucket(rate_per_sec=7.0)  # Strict SEC EDGAR fair-access <= 8 req/s
    headers = {"User-Agent": SEC_USER_AGENT, "Accept-Encoding": "gzip, deflate"}

    def fetch_and_parse(entry: dict) -> tuple[str, str, list[tuple]]:
        tk = entry["ticker"]
        cik = entry["cik"]
        url = f"https://data.sec.gov/api/xbrl/companyfacts/CIK{cik}.json"
        dest = sec_dir / f"CIK{cik}.json"
        path = download_cached(url, dest, headers=headers, limiter=limiter, timeout=60)
        if not path:
            return tk, "HTTP_MISS", []
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
            rows = parse_sec_companyfacts_pit(tk, data, min_end_year=2011)
            return tk, "OK", rows
        except Exception as exc:
            return tk, f"PARSE_ERR:{exc}", []

    con.execute("DELETE FROM raw_financial_periods WHERE market = 'US'")
    ok_cnt = 0
    miss_cnt = 0
    total_rows = 0
    batch_rows: list[tuple] = []
    print(f"[SEC] Fetching & parsing {len(unique_entries)} unique-CIK S&P 500 issuers (<= 7 req/s) ...")

    with ThreadPoolExecutor(max_workers=6) as pool:
        futs = [pool.submit(fetch_and_parse, e) for e in unique_entries]
        for idx, fut in enumerate(as_completed(futs), 1):
            tk, status, rows = fut.result()
            if status == "OK":
                ok_cnt += 1
                batch_rows.extend(rows)
                total_rows += len(rows)
            else:
                miss_cnt += 1
            con.execute(
                "INSERT OR REPLACE INTO ingest_audit_log (source, item_key, status, rows_loaded, detail) VALUES (?, ?, ?, ?, ?)",
                ("SEC_FACTS", tk, status, len(rows), None),
            )
            if len(batch_rows) >= 15000:
                _bulk_insert_periods(con, batch_rows)
                batch_rows.clear()
            if idx % 50 == 0 or idx == len(unique_entries):
                print(f"[SEC] Progress: {idx}/{len(unique_entries)} (OK={ok_cnt}, miss={miss_cnt}, rows={total_rows})")

    if batch_rows:
        _bulk_insert_periods(con, batch_rows)
    print(f"[SEC] Finished: {ok_cnt} OK, {miss_cnt} missed, {total_rows} PIT period rows.")
    return [e["ticker"] for e in unique_entries]


# ===========================================================================
# 3. TOTAL RETURN PRICES, SPLITS, DIVIDENDS & BENCHMARKS (Yahoo Finance)
# ===========================================================================

def _yahoo_symbol(ticker: str, market: str) -> str:
    if market == "BR":
        return f"{ticker}.SA"
    return ticker.replace(".", "-")


def _fetch_yahoo_chart(symbol: str, cache_path: Path, limiter: TokenBucket) -> dict | None:
    if cache_path.exists() and cache_path.stat().st_size > 10:
        try:
            return json.loads(cache_path.read_text(encoding="utf-8"))
        except Exception:
            cache_path.unlink(missing_ok=True)
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    # period1 = 2014-01-01 UTC, period2 = now
    p1 = int(datetime(2014, 1, 1, tzinfo=timezone.utc).timestamp())
    p2 = int(time.time()) + 86400
    url = (
        f"https://query1.finance.yahoo.com/v8/finance/chart/{symbol}"
        f"?period1={p1}&period2={p2}&interval=1d&events=div,split"
    )
    headers = {"User-Agent": BROWSER_UA}
    for attempt in range(3):
        limiter.acquire()
        try:
            resp = requests.get(url, headers=headers, timeout=25)
            if resp.status_code == 404:
                cache_path.write_text('{"_miss":true}', encoding="utf-8")
                return None
            if resp.status_code in (429, 500, 502, 503, 504):
                time.sleep(2.0 * (attempt + 1))
                continue
            if resp.status_code != 200:
                return None
            data = resp.json()
            cache_path.write_text(json.dumps(data), encoding="utf-8")
            return data
        except Exception:
            time.sleep(1.5 * (attempt + 1))
    return None


def _parse_yahoo_series(data: dict | None):
    if not data or data.get("_miss"):
        return [], [], []
    chart = (data.get("chart") or {}).get("result") or []
    if not chart:
        return [], [], []
    res = chart[0]
    ts_list = res.get("timestamp") or []
    ind = res.get("indicators") or {}
    quote = (ind.get("quote") or [{}])[0]
    adj_list = ((ind.get("adjclose") or [{}])[0]).get("adjclose") or []
    close_list = quote.get("close") or []
    vol_list = quote.get("volume") or []

    prices: list[tuple[str, float, float, float | None]] = []
    seen_dates: set[str] = set()
    for i, ts in enumerate(ts_list):
        if ts is None:
            continue
        c = close_list[i] if i < len(close_list) else None
        a = adj_list[i] if i < len(adj_list) else c
        v = vol_list[i] if i < len(vol_list) else None
        if c is None or a is None or c <= 0 or a <= 0:
            continue
        if not (math.isfinite(c) and math.isfinite(a)):
            continue
        dt_str = datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d")
        if dt_str in seen_dates:
            continue
        seen_dates.add(dt_str)
        prices.append((dt_str, float(c), float(a), float(v) if (v is not None and math.isfinite(v)) else None))

    events = res.get("events") or {}
    splits: list[tuple[str, float]] = []
    for ev in (events.get("splits") or {}).values():
        ts = ev.get("date")
        num = ev.get("numerator")
        den = ev.get("denominator")
        if ts and num and den and den > 0:
            fac = float(num) / float(den)
            if fac > 0 and math.isfinite(fac) and abs(fac - 1.0) > 1e-6:
                dt_str = datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d")
                splits.append((dt_str, fac))

    divs: list[tuple[str, float]] = []
    for ev in (events.get("dividends") or {}).values():
        ts = ev.get("date")
        amt = ev.get("amount")
        if ts and amt is not None and amt > 0 and math.isfinite(amt):
            dt_str = datetime.fromtimestamp(ts, tz=timezone.utc).strftime("%Y-%m-%d")
            divs.append((dt_str, float(amt)))

    return prices, splits, divs


def ingest_prices_and_benchmarks(con) -> None:
    px_dir = CACHE_DIR / "yahoo"
    px_dir.mkdir(parents=True, exist_ok=True)
    limiter = TokenBucket(rate_per_sec=10.0)

    # 1. Benchmarks
    benchmarks = [
        ("^BVSP", "BR"),
        ("BOVA11.SA", "BR"),
        ("^GSPC", "US"),
        ("SPY", "US"),
    ]
    for sym, mkt in benchmarks:
        safe = sym.replace("^", "IDX_").replace(".", "_")
        data = _fetch_yahoo_chart(sym, px_dir / f"bm_{safe}.json", limiter)
        prices, _, _ = _parse_yahoo_series(data)
        if prices:
            con.executemany(
                "INSERT OR REPLACE INTO raw_benchmarks (symbol, market, trade_date, close, adj_close) VALUES (?, ?, CAST(? AS DATE), ?, ?)",
                [(sym, mkt, d, c, a) for d, c, a, _ in prices],
            )
        print(f"[YAHOO] Benchmark {sym}: {len(prices)} daily bars.")

    # 2. All companies that have at least 1 financial period in DuckDB
    targets = con.execute(
        """
        SELECT DISTINCT c.ticker, c.market
        FROM raw_companies c
        JOIN raw_financial_periods p ON p.ticker = c.ticker
        ORDER BY c.market, c.ticker
        """
    ).fetchall()
    print(f"[YAHOO] Fetching Total Return histories for {len(targets)} issuers with filings ...")

    def fetch_one(item: tuple[str, str]):
        tk, mkt = item
        sym = _yahoo_symbol(tk, mkt)
        safe = sym.replace(".", "_")
        data = _fetch_yahoo_chart(sym, px_dir / f"{mkt}_{safe}.json", limiter)
        prices, splits, divs = _parse_yahoo_series(data)
        return tk, mkt, prices, splits, divs

    px_batch: list[tuple] = []
    sp_batch: list[tuple] = []
    dv_batch: list[tuple] = []
    found = 0
    missing = 0

    def flush():
        import polars as pl
        import tempfile
        with tempfile.TemporaryDirectory(prefix="lynch_px_") as td:
            td_p = Path(td)
            if px_batch:
                p = td_p / "px.parquet"
                pl.DataFrame(
                    px_batch,
                    schema={
                        "ticker": pl.Utf8,
                        "market": pl.Utf8,
                        "trade_date": pl.Utf8,
                        "close": pl.Float64,
                        "adj_close": pl.Float64,
                        "volume": pl.Float64,
                    },
                    orient="row",
                ).write_parquet(p)
                con.execute(
                    f"""
                    INSERT OR REPLACE INTO raw_prices (ticker, market, trade_date, close, adj_close, volume)
                    SELECT ticker, market, CAST(trade_date AS DATE), close, adj_close, volume
                    FROM read_parquet('{p.as_posix()}')
                    """
                )
                px_batch.clear()
            if sp_batch:
                p = td_p / "sp.parquet"
                pl.DataFrame(
                    sp_batch,
                    schema={"ticker": pl.Utf8, "split_date": pl.Utf8, "factor": pl.Float64},
                    orient="row",
                ).write_parquet(p)
                con.execute(
                    f"""
                    INSERT OR REPLACE INTO raw_splits (ticker, split_date, factor)
                    SELECT ticker, CAST(split_date AS DATE), factor
                    FROM read_parquet('{p.as_posix()}')
                    """
                )
                sp_batch.clear()
            if dv_batch:
                p = td_p / "dv.parquet"
                pl.DataFrame(
                    dv_batch,
                    schema={"ticker": pl.Utf8, "ex_date": pl.Utf8, "amount": pl.Float64},
                    orient="row",
                ).write_parquet(p)
                con.execute(
                    f"""
                    INSERT OR REPLACE INTO raw_dividends (ticker, ex_date, amount)
                    SELECT ticker, CAST(ex_date AS DATE), amount
                    FROM read_parquet('{p.as_posix()}')
                    """
                )
                dv_batch.clear()

    with ThreadPoolExecutor(max_workers=8) as pool:
        futs = [pool.submit(fetch_one, t) for t in targets]
        for idx, fut in enumerate(as_completed(futs), 1):
            tk, mkt, prices, splits, divs = fut.result()
            if prices:
                found += 1
                px_batch.extend((tk, mkt, d, c, a, v) for d, c, a, v in prices)
                sp_batch.extend((tk, d, fac) for d, fac in splits)
                dv_batch.extend((tk, d, amt) for d, amt in divs)
                first_d = prices[0][0]
                last_d = prices[-1][0]
                con.execute(
                    "UPDATE raw_companies SET has_price_series = TRUE, first_price_date = CAST(? AS DATE), last_price_date = CAST(? AS DATE) WHERE ticker = ?",
                    (first_d, last_d, tk),
                )
            else:
                missing += 1
                con.execute(
                    "UPDATE raw_companies SET has_price_series = FALSE WHERE ticker = ?",
                    (tk,),
                )
            if len(px_batch) >= 50000:
                flush()
            if idx % 100 == 0 or idx == len(targets):
                flush()
                print(f"[YAHOO] Progress: {idx}/{len(targets)} (with_price={found}, missing_price={missing})")

    flush()
    print(f"[YAHOO] Done: {found} issuers with Total Return prices, {missing} missing (recorded for survivorship audit).")


def main() -> None:
    parser = argparse.ArgumentParser(description="Ingest raw PIT fundamentals & Total Return prices into DuckDB.")
    parser.add_argument("--b3", action="store_true", help="Ingest B3 CVM DFP/ITR/FCA/CAD")
    parser.add_argument("--us", action="store_true", help="Ingest US S&P 500 SEC EDGAR companyfacts")
    parser.add_argument("--prices", action="store_true", help="Ingest Yahoo Finance Total Return prices & benchmarks")
    parser.add_argument("--all", action="store_true", help="Run full ingestion (B3 + US + Prices)")
    parser.add_argument("--max-us", type=int, default=None, help="Optional cap on US issuers for debugging")
    args = parser.parse_args()

    run_all = args.all or not (args.b3 or args.us or args.prices)
    t0 = time.perf_counter()
    con = init_db(DB_PATH)
    try:
        if run_all or args.b3:
            ingest_b3_cvm(con)
        if run_all or args.us:
            ingest_us_sec(con, max_us=args.max_us)
        if run_all or args.prices:
            ingest_prices_and_benchmarks(con)
        # Summary counts
        summary = con.execute(
            """
            SELECT market, COUNT(*) AS companies,
                   SUM(CASE WHEN has_price_series THEN 1 ELSE 0 END) AS with_prices
            FROM raw_companies
            GROUP BY market
            """
        ).fetchall()
        periods_cnt = con.execute("SELECT market, COUNT(*) FROM raw_financial_periods GROUP BY market").fetchall()
        prices_cnt = con.execute("SELECT market, COUNT(*) FROM raw_prices GROUP BY market").fetchall()
        print("\n=== INGEST SUMMARY ===")
        print(f"Elapsed: {time.perf_counter() - t0:.1f}s")
        print("Companies:", summary)
        print("Raw Financial Periods:", periods_cnt)
        print("Raw Daily Prices:", prices_cnt)
    finally:
        con.close()


if __name__ == "__main__":
    main()
