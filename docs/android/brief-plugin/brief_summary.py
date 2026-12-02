"""Writes portfolio_brief_summary.json: the key figures and a short Italian summary of the run, read
by the Android app (Brief tab and the "Brief pronto" notification) through the Worker's
GET /brief/summary.

Usage: python3 brief_summary.py results.json OUT.json

Every field is optional: a missing input leaves its field out instead of failing the run.
"""
from __future__ import annotations

import datetime as dt
import json
import sys
from collections import defaultdict
from typing import Any, Callable


def _get(fn: Callable[[], Any]) -> Any:
    try:
        v = fn()
    except (KeyError, TypeError, IndexError, ValueError, ZeroDivisionError):
        return None
    return v


def _pct(x: float) -> str:
    return ("+" if x >= 0 else "−") + f"{abs(x) * 100:.2f}".replace(".", ",") + "%"


CLASS_LABEL = {
    "Cash & CDs": "CD e liquidità",
    "Crypto": "Crypto",
}


def main(src: str, out: str) -> None:
    r = json.load(open(src))
    v = r.get("valuation") or {}
    rows = v.get("rows") or []
    total = _get(lambda: float(v["total"]))
    day = _get(lambda: sum(float(x.get("day_chg") or 0) for x in rows))
    day_pct = _get(lambda: day / (total - day)) if total is not None and day is not None else None
    h = r.get("history") or {}
    twr = _get(lambda: h.get("twr_ann") if h.get("twr_ann") is not None else h["ameriprise"]["twr_ann"])
    rk = r.get("risk") or {}
    proj = r.get("projection") or {}
    ref = _get(lambda: proj["scenarios"][proj["reference_key"]])

    by_cls: dict[str, float] = defaultdict(float)
    for x in rows:
        by_cls[CLASS_LABEL.get(x.get("cls"), x.get("cls") or "Altro")] += float(x.get("mv") or 0)
    alloc_total = sum(by_cls.values())
    allocation = [{"label": k, "weight": round(w / alloc_total, 4)} for k, w in sorted(by_cls.items(), key=lambda kv: -kv[1]) if alloc_total and w > 0]

    # Short text from the numbers only (no model involved), so it is always true to the data.
    paragraphs = []
    if day is not None and day_pct is not None:
        movers = sorted(rows, key=lambda x: -abs(x.get("day_chg") or 0))[:3]
        lead = ", ".join(f"{m['symbol']} {'+' if (m.get('day_chg') or 0) >= 0 else '−'}${abs(m.get('day_chg') or 0):,.0f}".replace(",", ".") for m in movers if m.get("day_chg"))
        tone = "positiva" if day > 0 else "negativa" if day < 0 else "piatta"
        paragraphs.append(f"Giornata {tone} ({_pct(day_pct)})." + (f" Hanno pesato di più: {lead}." if lead else ""))
    notes = [n for n in (r.get("data_notes") or []) if n and "cache" not in n.lower()]
    if r.get("warnings"):
        paragraphs.append(f"{len(r['warnings'])} avvisi nei dati: vedi il brief completo.")
    elif notes:
        paragraphs.append(notes[0])

    summary = {
        "asof": r.get("asof"),
        "generatedAt": r.get("generated_utc"),
        "headline": None,
        "paragraphs": paragraphs,
        "value": total,
        "dayChange": day,
        "dayChangePct": day_pct,
        "mwr": _get(lambda: r["mwr"]["total"]),
        "twr": twr,
        "es95": _get(lambda: -float(rk["hist_es95_1d"])),
        "var95": _get(lambda: -float(rk["hist_var95_1d"])),
        "projection": {
            "date": _get(lambda: r["config"]["projection_target"]),
            "value": _get(lambda: float(ref["pct"]["p50"])),
            "scenario": _get(lambda: f"mediana con {ref['amount']:,.0f} $ al mese".replace(",", ".")),
        } if ref else None,
        "allocation": allocation,
    }
    json.dump({k: v for k, v in summary.items() if v is not None}, open(out, "w"), ensure_ascii=False)
    print(f"BRIEF_SUMMARY {out}")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        sys.exit("usage: brief_summary.py results.json OUT.json")
    main(sys.argv[1], sys.argv[2])
