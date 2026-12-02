"""Writes portfolio_brief_data.json: every section of the brief as data, for the Android app's
native Brief tab (served by the Worker at GET /brief/data).

Usage: python3 brief_data.py results.json OUT.json [--geo geo_cache.json]

It imports render.py (from the same engine folder) so the figures, charts and tables are exactly
the ones of the HTML brief; render.py writes its page to a throwaway file, which brief_page.py
turns into "page": the brief's texts, figures and full tables, section by section. Each section is built
on its own: one that fails is left out and reported, the others are still written. The script
always exits 0, so the nightly run never stops because of it.
"""
from __future__ import annotations

import json
import math
import os
import re
import sys
import tempfile
import traceback
from typing import Any, Callable

ENGINE = os.path.dirname(os.path.abspath(__file__))


def fin(x: Any, nd: int = 2) -> float | None:
    try:
        v = float(x)
    except (TypeError, ValueError):
        return None
    return round(v, nd) if math.isfinite(v) else None


def scalars(d: dict, nd: int = 6, skip: tuple = ()) -> dict:
    """The plain fields of a dict (numbers rounded, strings and booleans kept), nested data left out."""
    out = {}
    for k, v in (d or {}).items():
        if k in skip:
            continue
        if isinstance(v, bool) or v is None or isinstance(v, str):
            out[k] = v
        elif isinstance(v, (int, float)):
            out[k] = fin(v, nd)
    return out


def short_address(a: str | None) -> str | None:
    if not a:
        return None
    return a if len(a) <= 14 else f"{a[:6]}…{a[-4:]}"


def build(results: str, geo: str | None) -> tuple[dict, list[str]]:
    tmp = tempfile.mkdtemp()
    sys.argv = ["render.py", results, os.path.join(tmp, "page.html")] + (["--geo", geo] if geo else [])
    sys.path.insert(0, ENGINE)
    import io
    import contextlib
    with contextlib.redirect_stdout(io.StringIO()):
        import render as RN  # noqa: E402  (renders the page as a side effect)
    import it as IT  # noqa: E402

    R, pnl, rk, pj, mwr, val = RN.R, RN.pnl, RN.rk, RN.pj, RN.mwr, RN.val
    rows, total = RN.rows, RN.total
    out: dict = {"v": 2, "asof": R.get("asof"), "generated": R.get("generated_utc")}
    failed: list[str] = []

    def section(name: str, fn: Callable[[], Any]) -> None:
        try:
            v = fn()
            if v is not None:
                out[name] = v
        except Exception:  # noqa: BLE001  (one section must never stop the others)
            failed.append(name + ": " + traceback.format_exc(limit=1).strip().splitlines()[-1])

    def summary():
        s0, sr = RN.s0, RN.sr
        h = R.get("history") or {}
        top = RN.top_open
        return {
            "total": fin(total), "day": fin(RN.day_total), "week": fin(RN.wk_total), "month": fin(RN.mo_total),
            "last_ret": fin(h.get("last_ret"), 6),
            "ameriprise_value": fin(mwr.get("ameriprise_value")), "crypto_value": fin(mwr.get("crypto_value")),
            "accrued_cd": fin(val.get("accrued_cd")),
            "net_contrib": fin(pnl["net_contrib"]), "total_pnl": fin(pnl["total_pnl"]),
            "unrealized": fin(pnl["unrealized"]), "realized": fin(pnl["realized"]),
            "n_realized": len(pnl.get("realized_by_symbol") or {}),
            "dividends": fin(RN.div_total), "interest": fin(RN.int_total), "fees": fin(pnl["fee_total"]),
            "wrap_fee_rate": fin(R["config"]["wrap_fee_rate"], 6),
            "mwr_total": fin(mwr.get("total"), 6), "mwr_ameriprise": fin(mwr.get("ameriprise"), 6), "mwr_crypto": fin(mwr.get("crypto"), 6),
            "var95_1d": fin(rk["hist_var95_1d"]), "var95_30d": fin(rk["hist_var95_21d"]),
            "pvar95_1d": fin(rk["param_var95_1d"]), "pvar95_30d": fin(rk["param_var95_21d"]), "es95_1d": fin(rk.get("hist_es95_1d")),
            "target_year": RN.tgt_year,
            "median": {"amount": fin(sr["amount"]), "p50": fin(sr["pct"]["p50"]), "p5": fin(sr["pct"]["p5"]), "p95": fin(sr["pct"]["p95"]),
                       "p50_flat": fin(s0["pct"]["p50"]), "real_p50": fin(sr.get("real_p50"))},
            "winners": [[r["symbol"], fin(r["unreal"])] for r in top[:3]],
            "losers": [[r["symbol"], fin(r["unreal"])] for r in top[::-1][:3] if r["unreal"] < 0],
        }

    section("summary", summary)
    section("eur", lambda: scalars(RN.E) if RN.E else None)
    section("history_stats", lambda: {**scalars(R.get("history") or {}, skip=("ameri_flow",)),
                                      "best": (R.get("history") or {}).get("best"), "worst": (R.get("history") or {}).get("worst")})
    section("charts", lambda: RN.CHART_DATA)
    section("calendar", lambda: RN.CAL_DATA)

    def waterfall():
        inc = pnl["income"]
        return [
            ["Contributi netti", fin(pnl["net_contrib"]), "base"],
            ["P&L chiuso", fin(pnl["realized"]), "d"],
            ["P&L aperto", fin(pnl["unrealized"]), "d"],
            ["Dividendi e distribuzioni", fin(inc.get("Dividends", 0) + inc.get("Capital gain distributions", 0)), "d"],
            ["Interessi (inclusi maturati)", fin(inc.get("Interest", 0) + inc.get("Accrued CD interest (unpaid)", 0)), "d"],
            ["Commissioni", fin(-pnl["fee_total"]), "d"],
            ["Valore oggi", fin(total), "base"],
        ]

    section("waterfall", waterfall)

    def benchmarks():
        B = (R.get("history") or {}).get("benchmarks")
        if not B or not B.get("bench"):
            return None
        items = [B["ameriprise"]] + B["bench"]
        out_ = []
        for i, b in enumerate(items):
            e = scalars(b, skip=("value", "index", "weights", "last_px"))
            e["name"] = IT.bench(b["name"]) if i == 0 else IT.bench(b["name"]).split(" (")[0]
            e["full_name"] = IT.bench(b["name"])
            e["value_today"] = fin(b["value"][-1]) if b.get("value") else None
            e["weights"] = b.get("weights")
            e["account"] = i == 0
            out_.append(e)
        return out_

    section("benchmarks", benchmarks)

    def positions():
        ibs = pnl.get("income_by_symbol", {})
        out_ = []
        for r in rows:
            e = scalars(r, skip=("account",))
            e["name"] = IT.name(r["name"])
            e["cls_label"] = IT.CLS.get(r["cls"], r["cls"])
            e["dividends"] = fin(ibs.get(r["symbol"], {}).get("div", 0))
            e["interest"] = fin(ibs.get(r["symbol"], {}).get("int", 0))
            e["px_note"] = IT.PX_NOTE.get(r.get("px_note"), r.get("px_note")) if r.get("px_note") else None
            out_.append(e)
        return out_

    section("positions", positions)
    section("allocation", lambda: [[k, fin(v)] for k, v, _ in RN.alloc_items])

    def contributions():
        CB = R.get("contributions")
        if not CB:
            return None
        e = scalars(CB)
        e["plan"] = scalars(CB.get("plan") or {}) or None
        e["years"] = [scalars(y) for y in CB.get("years", [])]
        e["months"] = [scalars(m) for m in CB.get("months", [])]
        e["flows"] = [{**scalars(r), "what": IT.flow(r.get("what", ""))} for r in CB.get("rows", [])]
        return e

    section("contributions", contributions)

    def lots():
        DL = R.get("deposit_lots")
        if not DL or not DL.get("lots"):
            return None
        return {
            "summary": scalars(DL["summary"]),
            "lots": [{**scalars(l, skip=("holdings",)), "composition": RN._lot_comp(l),
                      "holdings": [{"symbol": RN._lot_sym(h), "name": IT.name(h.get("name") or ""), **scalars(h, skip=("symbol", "name"))} for h in l["holdings"]]}
                     for l in DL["lots"]],
        }

    section("lots", lots)

    def geo_():
        GX = RN.GX
        if not GX:
            return None
        countries = []
        for code, d in sorted(GX["countries"].items(), key=lambda kv: -kv[1]["mv"]):
            if d["mv"] <= 0.5:
                continue
            countries.append({"code": code, "name": RN._geo_name(code), "mv": fin(d["mv"]), "share": fin(d["mv"] / total, 6),
                              "bin": RN.GEO.bin_of(d["mv"] / total), "from": RN._geo_parts(d["parts"])})
        funds = [{"symbol": s, **scalars(f)} for s, f in sorted(GX["funds"].items(), key=lambda kv: -kv[1]["mv"])]
        return {"countries": countries, "unallocated": fin(sum(GX["unallocated"].values())), "no_country": fin(sum(GX["no_country"].values())),
                "total": fin(GX["total"]), "funds": funds, "unmapped": GX.get("unmapped") or [], "bins": RN.GEO_BIN_LABELS}

    section("geo", geo_)

    def risk():
        return {
            "table": [[lab, fin(a), fin(b), fin(c), fin(d)] for lab, a, b, c, d in RN.var_rows],
            "component": [scalars(c) for c in rk["component"][:12]],
            "by_class": rk.get("by_class"),
            **scalars(rk, skip=("component", "by_class", "hist", "worst_day", "best_day")),
            "worst_day": rk.get("worst_day"), "best_day": rk.get("best_day"),
        }

    section("risk", risk)

    def projection():
        sc = []
        for key, s in pj["scenarios"].items():
            label = IT.scenario(s.get("label")) or ("Nessun nuovo versamento" if s["amount"] == 0 else f"${s['amount']:,.0f}" + (" / mese" if s["every"] == 1 else f" ogni {s['every']} mesi"))
            sc.append({"key": key, "label": label, **scalars(s, skip=("fan", "fan_years", "label")), "pct": {k: fin(v) for k, v in s["pct"].items()},
                       "reference": key == pj["reference_key"]})
        return {"scenarios": sc, "months": pj["months"], "fee_cost": fin(RN.fee_cost), "mix": RN.mix,
                "inflation": fin(pj.get("inflation"), 6), "fee": fin(pj.get("fee"), 6), "target": R["config"]["projection_target"]}

    section("projection", projection)

    def closed():
        ibs = pnl.get("income_by_symbol", {})
        return [{"symbol": s, **scalars(d), "open": s in RN.open_syms,
                 "dividends": fin(ibs.get(s, {}).get("div", 0)), "interest": fin(ibs.get(s, {}).get("int", 0))}
                for s, d in RN.real]

    section("closed", closed)
    section("cds", lambda: [{"symbol": c["symbol"], "name": IT.name(c["name"]), "face": fin(c["qty"]), "value": fin(c["mv"]),
                             "accrued": fin(c["mv"] - c["qty"]), "maturity": c.get("maturity")} for c in sorted(R["cd_list"], key=lambda c: c["maturity"])])
    section("crypto", lambda: [{"symbol": c["symbol"], "account": c.get("account"), "qty": fin(c["qty"], 8), "date": str(c.get("date", ""))[:10],
                                "unit_cost": fin(c.get("unit_cost")), "address": short_address(c.get("address"))} for c in R.get("crypto_lots", R.get("crypto", []))])
    def page():
        # The page render.py has just written, as blocks: every text, figure and table of the brief.
        import brief_page  # noqa: E402  (same engine folder)
        with open(os.path.join(tmp, "page.html"), encoding="utf-8") as fh:
            return brief_page.parse(fh.read())

    section("page", page)
    section("notes", lambda: {"data": [IT.note(n) for n in R.get("data_notes", [])], "warnings": [IT.note(w) for w in R.get("warnings", [])],
                              "reconciliation": re.sub(r"<[^>]+>", "", RN.recon) or None,
                              "files": R.get("merge", {}).get("files")})
    return out, failed


def main() -> None:
    args = sys.argv[1:]
    geo = None
    if "--geo" in args:
        i = args.index("--geo")
        geo = args[i + 1]
        args = args[:i] + args[i + 2:]
    if len(args) != 2:
        print("usage: brief_data.py results.json OUT.json [--geo geo_cache.json]")
        return
    results, target = args
    try:
        data, failed = build(results, geo)
    except Exception:  # noqa: BLE001
        print("BRIEF_DATA_FAILED", traceback.format_exc(limit=2).strip().splitlines()[-1])
        return
    with open(target, "w", encoding="utf-8") as fh:
        json.dump(data, fh, ensure_ascii=False, separators=(",", ":"), allow_nan=False, default=str)
    print("BRIEF_DATA", target, os.path.getsize(target), "bytes")
    for f in failed:
        print("BRIEF_DATA_SECTION_FAILED", f)


if __name__ == "__main__":
    main()
