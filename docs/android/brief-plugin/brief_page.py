"""The brief's HTML page as plain blocks, so the Android app can show the same page natively.

parse(html) -> {"header": {...}, "sections": [{"title", "blocks": [...]}]}

Every text, figure and table cell is taken from the page that render.py has just written, so the
app shows exactly what the brief shows. Charts are not copied: a chart becomes a {"t": "chart"}
placeholder with a key, and the app draws it natively from the brief's data (the world map is the
exception: its shapes are copied, see "map").

Block types:
  {"t": "p", "cls": "lede|lede small|callout|...", "runs": RUNS}
  {"t": "h3", "text": str}
  {"t": "stats", "rows": [{"k": str, "v": RUNS}]}
  {"t": "table", "cls": str, "head": [[CELL]], "rows": [[CELL]], "foot": [[CELL]]}
      CELL = {"runs": RUNS, "n": bool (numeric, right aligned), "span": int}
  {"t": "details", "summary": str, "blocks": [...]}
  {"t": "list", "items": [RUNS]}
  {"t": "legend", "items": [[swatch class, label]]}
  {"t": "chart", "key": str}
  {"t": "map", "viewBox": [x, y, w, h], "shapes": [{"d"|"cx,cy,r", "c": class, "title": str|None}]}
Any block may carry "cur": "usd" | "eur" when the page shows it for one currency only.
RUNS = [[text, style]]: style is "" or a space-separated set of pos, neg, sub, strong, muted,
sw:<class> (a colour swatch, text empty); "\n" in a text is a line break.
"""
from __future__ import annotations

import re
from html.parser import HTMLParser
from typing import Any

VOID = {"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "source", "track", "wbr"}
SKIP = {"script", "style", "noscript", "template"}
BR = "\u2028"  # placeholder for <br> while whitespace is collapsed


class Node:
    __slots__ = ("tag", "attrs", "children")

    def __init__(self, tag: str, attrs: dict[str, str]):
        self.tag = tag
        self.attrs = attrs
        self.children: list[Any] = []

    @property
    def cls(self) -> set[str]:
        return set((self.attrs.get("class") or "").split())


class _Builder(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.root = Node("root", {})
        self.stack = [self.root]

    def handle_starttag(self, tag, attrs):
        n = Node(tag, {k: (v or "") for k, v in attrs})
        self.stack[-1].children.append(n)
        if tag not in VOID:
            self.stack.append(n)

    def handle_startendtag(self, tag, attrs):
        self.stack[-1].children.append(Node(tag, {k: (v or "") for k, v in attrs}))

    def handle_endtag(self, tag):
        for i in range(len(self.stack) - 1, 0, -1):
            if self.stack[i].tag == tag:
                del self.stack[i:]
                return

    def handle_data(self, data):
        self.stack[-1].children.append(data)


def _runs(node: Any, style: frozenset = frozenset()) -> list[list[str]]:
    out: list[list[str]] = []

    def add(text: str, st: frozenset) -> None:
        s = " ".join(sorted(st))
        if out and out[-1][1] == s and not s.startswith("sw:"):
            out[-1][0] += text
        else:
            out.append([text, s])

    def go(n: Any, st: frozenset) -> None:
        if isinstance(n, str):
            add(n, st)
            return
        if n.tag in SKIP or n.tag == "svg":
            return
        if n.tag == "br":
            add(BR, st)
            return
        c = n.cls
        if "sw" in c:
            sw = next((x for x in c if x != "sw"), "")
            out.append(["", "sw:" + sw])
            return
        st2 = set(st)
        for k in ("pos", "neg", "muted", "strong"):
            if k in c:
                st2.add(k)
        if "sub-pct" in c:
            st2.add("sub")
        if n.tag in ("strong", "b"):
            st2.add("strong")
        for ch in n.children:
            go(ch, frozenset(st2))

    go(node, style)
    # whitespace as the browser shows it; <br> becomes a real line break
    clean: list[list[str]] = []
    for t, s in out:
        t = re.sub(r"[ \t\r\n]+", " ", t)
        t = re.sub(r" ?" + BR + " ?", "\n", t)
        clean.append([t, s])
    if clean:
        clean[0][0] = clean[0][0].lstrip()
        clean[-1][0] = clean[-1][0].rstrip()
    return [r for r in clean if r[0] or r[1].startswith("sw:")]


def _text(node: Any) -> str:
    return "".join(t for t, _ in _runs(node)).strip()


def _cells(tr: Node) -> list[dict]:
    cells = []
    for td in tr.children:
        if isinstance(td, Node) and td.tag in ("td", "th"):
            cell: dict[str, Any] = {"runs": _runs(td)}
            if "n" in td.cls:
                cell["n"] = True
            span = td.attrs.get("colspan")
            if span and span.isdigit() and int(span) > 1:
                cell["span"] = int(span)
            cells.append(cell)
    return cells


def _table(t: Node) -> dict:
    head: list = []
    rows: list = []
    foot: list = []

    def walk(n: Node, where: str) -> None:
        for ch in n.children:
            if not isinstance(ch, Node):
                continue
            if ch.tag == "thead":
                walk(ch, "head")
            elif ch.tag == "tbody":
                walk(ch, "rows")
            elif ch.tag == "tfoot":
                walk(ch, "foot")
            elif ch.tag == "tr":
                cells = _cells(ch)
                if not cells:
                    continue
                target = head if (where == "head" or (where == "rows" and not rows and all(_is_th(c) for c in ch.children if isinstance(c, Node)))) else foot if where == "foot" else rows
                target.append(cells)

    walk(t, "rows")
    out = {"t": "table", "head": head, "rows": rows, "foot": foot}
    if t.attrs.get("class"):
        out["cls"] = t.attrs["class"]
    return out


def _is_th(n: Node) -> bool:
    return n.tag == "th"


def _chart_key(svg: Node) -> str:
    label = svg.attrs.get("aria-label", "")
    rules = [("Ponte", "waterfall"), ("Rendimento di ogni versamento", "lots"), ("Allocazione", "alloc"),
             ("Contributo al VaR", "var"), ("Valore del portafoglio e contributi", "timeline"),
             ("Rendimento giornaliero", "dod"), ("benchmark", "bench"), ("Contributi netti", "contrib"),
             ("Proventi", "income"), ("Distribuzione", "hist"), ("proiettato", "fan")]
    for needle, key in rules:
        if needle.lower() in label.lower():
            return key
    return "svg:" + label


def _map(svg: Node) -> dict:
    vb = [float(x) for x in (svg.attrs.get("viewBox") or "0 0 960 500").split()]
    shapes = []
    for ch in svg.children:
        if not isinstance(ch, Node) or ch.tag not in ("path", "circle"):
            continue
        title = next((_text(t) for t in ch.children if isinstance(t, Node) and t.tag == "title"), None)
        c = next((x for x in ch.cls if re.fullmatch(r"geo\d", x)), "geo0")
        s: dict[str, Any] = {"c": c, "title": title}
        if ch.tag == "path":
            s["d"] = ch.attrs.get("d", "")
        else:
            s.update(cx=float(ch.attrs.get("cx", 0)), cy=float(ch.attrs.get("cy", 0)), r=float(ch.attrs.get("r", 3)))
        shapes.append(s)
    return {"t": "map", "viewBox": vb, "shapes": shapes}


def _blocks(node: Node, cur: str | None, sink: list, on_h2) -> None:
    for ch in node.children:
        if isinstance(ch, str):
            if ch.strip():
                sink.append(_with_cur({"t": "p", "cls": "", "runs": _runs(ch)}, cur))
            continue
        tag, c = ch.tag, ch.cls
        if tag in SKIP or tag == "button" and not ch.children:
            continue
        cur2 = ch.attrs.get("data-cur") or cur
        if tag == "h2":
            sink = on_h2(_text(ch))
            continue
        if tag in ("h3", "h4"):
            sink.append(_with_cur({"t": "h3", "text": _text(ch)}, cur2))
        elif tag == "p":
            sink.append(_with_cur({"t": "p", "cls": ch.attrs.get("class", ""), "runs": _runs(ch)}, cur2))
        elif tag == "dl":
            rows = []
            for d in ch.children:
                if isinstance(d, Node) and d.tag == "div":
                    dt = next((x for x in d.children if isinstance(x, Node) and x.tag == "dt"), None)
                    dd = next((x for x in d.children if isinstance(x, Node) and x.tag == "dd"), None)
                    if dt is not None and dd is not None:
                        rows.append({"k": _text(dt), "v": _runs(dd, frozenset(x for x in dd.cls if x in ("pos", "neg")))})
            sink.append(_with_cur({"t": "stats", "rows": rows}, cur2))
        elif tag == "table":
            sink.append(_with_cur(_table(ch), cur2))
        elif tag == "details":
            summ = next((x for x in ch.children if isinstance(x, Node) and x.tag == "summary"), None)
            inner: list = []
            rest = Node("div", {})
            rest.children = [x for x in ch.children if x is not summ]
            _blocks(rest, cur2, inner, on_h2)
            sink.append(_with_cur({"t": "details", "summary": _text(summ) if summ else "", "blocks": inner}, cur2))
        elif tag in ("ul", "ol"):
            items = [_runs(li) for li in ch.children if isinstance(li, Node) and li.tag == "li"]
            sink.append(_with_cur({"t": "list", "items": items}, cur2))
        elif tag == "svg":
            if "geo-map" in c:
                sink.append(_with_cur(_map(ch), cur2))
            else:
                sink.append(_with_cur({"t": "chart", "key": _chart_key(ch)}, cur2))
        elif tag == "div" and "ichart" in c and ch.attrs.get("data-chart"):
            sink.append(_with_cur({"t": "chart", "key": ch.attrs["data-chart"]}, cur2))
        elif tag == "div" and ch.attrs.get("id") == "pb-cal":
            sink.append(_with_cur({"t": "chart", "key": "calendar"}, cur2))
        elif tag == "div" and "legend" in c:
            if "geo-legend" in c:
                items = []
                for sp in ch.children:
                    if isinstance(sp, Node):
                        r = _runs(sp)
                        sw = next((s[3:] for _, s in r if s.startswith("sw:")), "")
                        items.append([sw, "".join(t for t, _ in r).strip()])
                sink.append(_with_cur({"t": "legend", "items": items}, cur2))
            # other legends belong to charts, which the app draws with their own legend
        else:
            # containers: their content in document order (a nested h2 starts a new section)
            holder = [sink]

            def nested_h2(title: str, holder=holder):
                holder[0] = on_h2(title)
                return holder[0]

            _blocks(ch, cur2, holder[0], nested_h2)
            sink = holder[0]


def _with_cur(b: dict, cur: str | None) -> dict:
    if cur in ("usd", "eur"):
        b["cur"] = cur
    return b


def _header(root: Node) -> dict:
    """Title, subtitle, run stamp and the KPI cards of each currency."""
    out: dict[str, Any] = {"kpis": {}, "notes": []}

    def find(n: Node) -> None:
        for ch in n.children:
            if not isinstance(ch, Node):
                continue
            c = ch.cls
            if ch.tag == "h1":
                out["title"] = _text(ch)
            elif ch.tag == "p" and "sub" in c:
                out["sub"] = _text(ch)
            elif "stamp" in c:
                out["stamp"] = _text(ch)
            elif "kpis" in c:
                cards = []
                for k in ch.children:
                    if isinstance(k, Node) and "kpi" in k.cls:
                        part = {x.cls.intersection({"kpi-l", "kpi-v", "kpi-s"}).pop(): x for x in k.children
                                if isinstance(x, Node) and x.cls.intersection({"kpi-l", "kpi-v", "kpi-s"})}
                        v = part.get("kpi-v")
                        cards.append({"l": _text(part["kpi-l"]) if "kpi-l" in part else "",
                                      "v": _runs(v, frozenset(x for x in v.cls if x in ("pos", "neg"))) if v is not None else [],
                                      "s": _text(part["kpi-s"]) if "kpi-s" in part else ""})
                out["kpis"][ch.attrs.get("data-cur", "usd")] = cards
            elif ch.tag == "p" and "cur-note" in c:
                out["notes"].append(_with_cur({"t": "p", "cls": "lede small", "runs": _runs(ch)}, ch.attrs.get("data-cur")))
            elif ch.tag == "h2":
                return
            else:
                find(ch)

    find(root)
    return out


def parse(html: str) -> dict:
    b = _Builder()
    b.feed(html)
    root = b.root
    header = _header(root)
    sections: list[dict] = []

    def on_h2(title: str) -> list:
        sections.append({"title": title, "blocks": []})
        return sections[-1]["blocks"]

    # Blocks before the first h2 (the header) are dropped: _header has them.
    _blocks(root, None, [], on_h2)
    for s in sections:
        s["blocks"] = [b for b in s["blocks"] if not (b["t"] == "p" and not b["runs"])]
    return {"header": header, "sections": sections}


if __name__ == "__main__":
    import json
    import sys
    with open(sys.argv[1], encoding="utf-8") as fh:
        page = parse(fh.read())
    json.dump(page, sys.stdout, ensure_ascii=False, indent=1)
