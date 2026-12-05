"""Разбор официальных файлов сетей (PriceFull / PromoFull) в компактные JSON для приложения.

Вход:  raw/<CHAIN>/PriceFull*.xml, PromoFull*.xml  (скачивает fetch.py)
       prev/history.json, prev/ru.json            (прошлое состояние, если есть)
Выход: out/items.json.gz    — все товары и цены по нашим филиалам
       out/promos.json.gz   — действующие акции
       out/history.json     — история изменения цен
       out/ru.json          — кэш переводов названий
       out/meta.json        — время сборки, сколько чего
"""
import datetime as dt
import glob
import gzip
import json
import os
import re
import sys
import xml.etree.ElementTree as ET

# Короткий код магазина -> (сеть, филиал, название для приложения)
STORES = {
    "K": ("KING_STORE", "012", "King Store"),
    "S": ("KESHET", "008", "Кешет Теамим"),
    "D": ("SALACH_DABACH", "015", "Дабах"),
}
TZ = dt.timezone(dt.timedelta(hours=2))  # Израиль, зимнее время; для сравнения дат хватает


def now():
    return dt.datetime.now(TZ)


def read_xml(path):
    raw = open(path, "rb").read()
    if raw[:2] in (b"\xff\xfe", b"\xfe\xff"):
        text = raw.decode("utf-16")
    else:
        text = raw.decode("utf-8-sig", "replace")
    text = re.sub(r"^<\?xml[^>]*\?>", "", text.strip())
    return ET.fromstring(text)


def ci(el, *names):
    """Текст первого дочернего тега из списка имён, без учёта регистра."""
    want = {n.lower() for n in names}
    for ch in el:
        if ch.tag.lower() in want:
            return (ch.text or "").strip()
    return ""


def num(s):
    try:
        return round(float(str(s).replace(",", ".")), 2)
    except (TypeError, ValueError):
        return None


def newest(pattern):
    files = glob.glob(pattern)
    if not files:
        return None
    # в имени есть дата-время; самое свежее — максимальное по имени после префикса
    return max(files, key=lambda f: re.sub(r"\D", "", os.path.basename(f))[-12:])


def parse_prices(path):
    root = read_xml(path)
    items = {}
    for it in root.iter():
        if it.tag.lower() != "item":
            continue
        code = ci(it, "ItemCode").lstrip("0") or ci(it, "ItemCode")
        price = num(ci(it, "ItemPrice"))
        if not code or price is None or price <= 0:
            continue
        items[code] = {
            "n": re.sub(r"\s+", " ", ci(it, "ItemName", "ItemNm")),
            "m": ci(it, "ManufacturerName", "ManufactureName"),
            "p": price,
            "up": num(ci(it, "UnitOfMeasurePrice")),
            "uom": re.sub(r"\s+", " ", ci(it, "UnitOfMeasure")),
            "qty": num(ci(it, "Quantity")),
            "uq": re.sub(r"\s+", " ", ci(it, "UnitQty")),
            "w": ci(it, "bIsWeighted") == "1",
        }
    return items


def parse_date(s):
    s = (s or "").strip().replace("T", " ")
    for fmt in ("%Y-%m-%d %H:%M:%S.%f", "%Y-%m-%d %H:%M:%S", "%Y-%m-%d %H:%M", "%Y-%m-%d"):
        try:
            return dt.datetime.strptime(s, fmt).replace(tzinfo=TZ)
        except ValueError:
            pass
    return None


def parse_promos(path, store_key):
    root = read_xml(path)
    today = now()
    out = []
    for pr in root.iter():
        if pr.tag.lower() != "promotion":
            continue
        start = parse_date(ci(pr, "PromotionStartDateTime") or
                           (ci(pr, "PromotionStartDate") + " " + ci(pr, "PromotionStartHour")).strip())
        end = parse_date(ci(pr, "PromotionEndDateTime") or
                         (ci(pr, "PromotionEndDate") + " " + (ci(pr, "PromotionEndHour") or "23:59:00")).strip())
        if end and end < today:
            continue  # закончилась
        if start and start > today + dt.timedelta(days=7):
            continue  # начнётся нескоро
        codes, prices, min_qty = [], [], []
        for el in pr.iter():
            tag = el.tag.lower()
            if tag in ("promotionitem", "item"):
                code = ci(el, "ItemCode").lstrip("0")
                if code:
                    codes.append(code)
                    p = num(ci(el, "DiscountedPrice"))
                    if p:
                        prices.append(p)
                    q = num(ci(el, "MinQty"))
                    if q:
                        min_qty.append(q)
        if not codes:
            continue
        price = num(ci(pr, "DiscountedPrice")) or (min(prices) if prices else None)
        qty = num(ci(pr, "MinQty")) or (max(min_qty) if min_qty else None)
        clubs = [((c.text or "").strip()) for c in pr.iter() if c.tag.lower() in ("clubid",)]
        club = any(c not in ("", "0") for c in clubs)
        out.append({
            "s": store_key,
            "id": ci(pr, "PromotionID", "PromotionId"),
            "d": re.sub(r"\s+", " ", ci(pr, "PromotionDescription")),
            "from": start.strftime("%Y-%m-%d") if start else None,
            "to": end.strftime("%Y-%m-%d") if end else None,
            "q": qty,
            "p": price,
            "club": club,
            "it": sorted(set(codes))[:200],  # у некоторых акций тысячи товаров — для приложения хватит 200
            "all": len(set(codes)),
        })
    return out


def load_json(path, default):
    try:
        with open(path, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return default


def main(raw="raw", prev="prev", out="out"):
    os.makedirs(out, exist_ok=True)
    stamp = now().strftime("%Y-%m-%d %H:%M")
    day = now().strftime("%Y-%m-%d")

    items = {}   # code -> {n, m, uom, qty, uq, w, p:{K:..}, up:{K:..}}
    promos = []
    report = {}
    for key, (chain, store, title) in STORES.items():
        pf = newest(os.path.join(raw, chain, "PriceFull*"))
        mf = newest(os.path.join(raw, chain, "PromoFull*"))
        n_items = n_promos = 0
        if pf:
            for code, it in parse_prices(pf).items():
                rec = items.setdefault(code, {"n": it["n"], "m": it["m"], "uom": it["uom"],
                                              "qty": it["qty"], "uq": it["uq"], "w": it["w"],
                                              "p": {}, "up": {}, "names": {}})
                rec["p"][key] = it["p"]
                if it["up"]:
                    rec["up"][key] = it["up"]
                rec["names"][key] = it["n"]
                n_items += 1
        if mf:
            ps = parse_promos(mf, key)
            promos.extend(ps)
            n_promos = len(ps)
        report[key] = {"title": title, "items": n_items, "promos": n_promos,
                       "price_file": os.path.basename(pf or ""), "promo_file": os.path.basename(mf or "")}

    # выбираем самое полное название (у сетей бывают обрезанные до 20 символов)
    for rec in items.values():
        rec["n"] = max(rec.pop("names").values(), key=len)

    # история цен: храним только изменения
    history = load_json(os.path.join(prev, "history.json"), {})
    changes = []
    for code, rec in items.items():
        h = history.setdefault(code, {})
        for key, price in rec["p"].items():
            seq = h.setdefault(key, [])
            if not seq or seq[-1][1] != price:
                if seq:
                    changes.append({"c": code, "s": key, "old": seq[-1][1], "new": price})
                seq.append([day, price])
                del seq[:-30]  # последние 30 изменений

    ru = load_json(os.path.join(prev, "ru.json"), {})
    for rec_code, rec in items.items():
        if rec["n"] in ru:
            rec["ru"] = ru[rec["n"]]

    # отметка: есть ли у товара действующая акция
    promo_codes = {}
    for i, pr in enumerate(promos):
        for c in pr["it"]:
            promo_codes.setdefault(c, []).append(i)

    meta = {"built": stamp, "stores": {k: v for k, v in report.items()},
            "items": len(items), "promos": len(promos), "changes": len(changes)}

    def dump_gz(name, obj):
        with gzip.open(os.path.join(out, name), "wt", encoding="utf-8") as f:
            json.dump(obj, f, ensure_ascii=False, separators=(",", ":"))

    dump_gz("items.json.gz", {"built": stamp, "stores": {k: v[2] for k, v in STORES.items()}, "items": items})
    dump_gz("promos.json.gz", {"built": stamp, "promos": promos})
    dump_gz("changes.json.gz", {"built": stamp, "changes": changes[:5000]})
    with open(os.path.join(out, "history.json"), "w", encoding="utf-8") as f:
        json.dump(history, f, ensure_ascii=False, separators=(",", ":"))
    with open(os.path.join(out, "ru.json"), "w", encoding="utf-8") as f:
        json.dump(ru, f, ensure_ascii=False, separators=(",", ":"))
    with open(os.path.join(out, "meta.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False, indent=1)
    print(json.dumps(meta, ensure_ascii=False, indent=1))
    return items, promos


if __name__ == "__main__":
    main(*sys.argv[1:])
