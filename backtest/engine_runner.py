"""Subprocess bridge executing the exact compiled Kotlin production engine (`:engine-cli`).

Zero re-implementation of formulas in Python: all DataQualityGate, TtmReconstructor,
FundamentalMetricsCalculator, CrossSectionalScorer (v7 Candidate), and legacy
LynchScoringEngine.score(Financials) (v6 Baseline) calculations execute directly inside
the compiled JVM 8 fat JAR built from `:engine`.
"""

from __future__ import annotations

import json
from pathlib import Path
import subprocess
import tempfile
import time
from typing import Any

BACKTEST_DIR = Path(__file__).resolve().parent
DEFAULT_JAR_PATH = BACKTEST_DIR / "bin" / "engine-cli.jar"


class EngineCliError(RuntimeError):
    """Raised when the Kotlin engine-cli JVM process fails or JAR is missing."""


def run_engine_batch(
    requests_payload: list[dict[str, Any]],
    jar_path: Path = DEFAULT_JAR_PATH,
    java_bin: str = "java",
    timeout_sec: int = 120,
) -> tuple[dict[str, dict[str, Any]], float]:
    """Execute a batch of scoring requests in ONE JVM invocation.

    Returns:
        (results_by_request_id, wall_seconds)
    """
    if not jar_path.exists():
        raise EngineCliError(
            f"Compiled Kotlin engine JAR not found at {jar_path}. "
            "Download the `engine-cli` artifact from GitHub Actions into `backtest/bin/engine-cli.jar`."
        )

    t0 = time.perf_counter()
    with tempfile.TemporaryDirectory(prefix="lynch_engine_") as tmpdir:
        in_file = Path(tmpdir) / "batch_in.json"
        out_file = Path(tmpdir) / "batch_out.json"

        with in_file.open("w", encoding="utf-8") as f:
            json.dump({"requests": requests_payload}, f, separators=(",", ":"))

        proc = subprocess.run(
            [java_bin, "-Xmx1536m", "-jar", str(jar_path), "--in", str(in_file), "--out", str(out_file)],
            capture_output=True,
            text=True,
            timeout=timeout_sec,
            check=False,
        )
        if proc.returncode != 0:
            raise EngineCliError(
                f"engine-cli exited with code {proc.returncode}:\nSTDOUT: {proc.stdout}\nSTDERR: {proc.stderr}"
            )

        with out_file.open("r", encoding="utf-8") as f:
            raw_out = json.load(f)

    elapsed = time.perf_counter() - t0
    results_by_id = {item["id"]: item for item in raw_out.get("results", [])}
    return results_by_id, elapsed
