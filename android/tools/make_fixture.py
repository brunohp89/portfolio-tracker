"""Builds a synthetic snapshot (invented numbers only) for the golden tests of the Kotlin port.

Usage: python3 tools/make_fixture.py > app/src/test/resources/golden/snapshot.json
"""
import datetime as dt
import json
import math
import random

random.seed(42)
start = dt.date(2023, 1, 2)
dates, value, contrib, brk, flow_brk, bench = [], [], [], [], [], []
v_brk, v_cry, c = 0.0, 0.0, 0.0
b = 100.0
d = start
i = 0
while d <= dt.date(2026, 11, 27):
    if d.weekday() < 5:
        f = 0.0
        if i == 0:
            f = 20000.0
        elif i % 60 == 0:
            f = 1500.0 if i % 120 else -800.0
        v_brk = (v_brk + f) * (1 + random.gauss(0.0004, 0.009)) if v_brk or f else 0.0
        if i == 30:
            v_cry = 3000.0
        elif v_cry:
            v_cry *= 1 + random.gauss(0.001, 0.03)
        c += f + (3000.0 if i == 30 else 0.0)
        b *= 1 + random.gauss(0.0003, 0.007)
        dates.append(d.isoformat())
        brk.append(round(v_brk, 2))
        value.append(round(v_brk + v_cry, 2) if i != 17 else None)  # one missing day
        contrib.append(round(c, 2))
        flow_brk.append(f)
        bench.append(round(b, 6))
        i += 1
    d += dt.timedelta(days=1)

snap = {
    "asof": "2026-11-27",
    "positions": [
        {"symbol": "AAA", "name": "Alpha Fund", "cls": "Azioni", "account": "Brk", "kind": "equity", "qty": 120, "price": 101.5, "prev": 100.25, "value": 12180, "cost": 9000},
        {"symbol": "BBB", "name": "Beta Corp", "cls": "Azioni", "account": "Brk", "kind": "equity", "qty": 40.5, "price": 250.0, "prev": 252.0, "value": 10125, "cost": 11000},
        {"symbol": "FNDX", "name": "Index Fund", "cls": "Fondi", "account": "Brk", "kind": "fund", "qty": 300, "price": 15.2, "prev": 15.1, "value": 4560, "cost": 4000},
        {"symbol": "CASH", "name": "Cash", "cls": "Liquidità", "account": "Brk", "kind": "static", "qty": 1, "price": 1500, "prev": 1500, "value": 1500, "cost": 1500},
        {"symbol": "BTC", "name": "Bitcoin", "cls": "Crypto", "account": "Wallet", "kind": "crypto", "qty": 0.05, "price": 90000, "prev": 91000, "value": 4500, "cost": 3000},
    ],
    "closed": [
        {"symbol": "ZZZ", "qty": 10, "proceeds": 1200, "cost": 1000, "pnl": 200, "held": False},
        {"symbol": "BTC", "qty": 0.01, "proceeds": 900, "cost": 600, "pnl": 300, "held": True},
    ],
    "realized": 500.0,
    "income": {"dividends": 812.4, "interest": 95.1, "fees": 120.0},
    "income_by_symbol": {"AAA": {"div": 500.0, "int": 0.0}},
    "contrib_net": round(c, 2),
    "flows": {
        "brk": [[dates[k], flow_brk[k]] for k in range(len(dates)) if flow_brk[k]] + [["2026-11-28", 250.0]],
        "crypto": [[dates[30], "BTC", 3000.0]],
    },
    "benchmark": {"name": "Test 80/20", "weights": {"AOA": 0.8, "AOK": 0.2}, "asof": dates[-1], "last_px": {"AOA": 80.0, "AOK": 40.0}, "vol": 0.11},
    "mwr": {"asof": dates[-1], "total": 0.071, "brk": 0.065, "crypto": 0.2},
    "history": {"dates": dates, "value": value, "contrib": contrib, "brk": brk, "flow_brk": flow_brk, "bench": bench},
    "config": {"proxy": "", "finnhub": ""},
}
print(json.dumps(snap))
