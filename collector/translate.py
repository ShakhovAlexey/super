"""Перевод названий товаров с иврита на русский через Claude API (дешёвая модель Haiku).

Переводим постепенно: за запуск не больше LIMIT новых названий, сначала товары в акциях,
потом товары, которые есть в нескольких магазинах, потом остальные. Переводы копятся в ru.json.
Без ключа ANTHROPIC_API_KEY шаг просто пропускается.
"""
import gzip
import json
import os
import sys
import time
import urllib.error
import urllib.request

API = "https://api.anthropic.com/v1/messages"
MODEL = os.environ.get("CLAUDE_MODEL", "claude-haiku-5-5")
LIMIT = int(os.environ.get("TRANSLATE_LIMIT", "4000"))
BATCH = 120

PROMPT = (
    "Переведи названия товаров израильского супермаркета с иврита на русский. "
    "Пиши коротко и понятно, как на ценнике: что это за товар, марка (латиницей или как принято по-русски), "
    "вес/объём. Сокращения вроде ג' = г, מל = мл, יח = шт. Не добавляй ничего лишнего. "
    "Ответь ТОЛЬКО JSON-массивом строк той же длины и в том же порядке, что и вход.\n\n"
)


def ask(names, key):
    body = json.dumps({
        "model": MODEL,
        "max_tokens": 8000,
        "messages": [{"role": "user", "content": PROMPT + json.dumps(names, ensure_ascii=False)}],
    }).encode()
    req = urllib.request.Request(API, data=body, headers={
        "x-api-key": key, "anthropic-version": "2023-06-01", "content-type": "application/json"})
    with urllib.request.urlopen(req, timeout=180) as r:
        data = json.load(r)
    text = "".join(b.get("text", "") for b in data.get("content", []))
    text = text[text.find("["): text.rfind("]") + 1]
    out = json.loads(text)
    if len(out) != len(names):
        raise ValueError(f"ответ другой длины: {len(out)} != {len(names)}")
    return out


def main(out="out"):
    key = os.environ.get("ANTHROPIC_API_KEY", "").strip()
    ru_path = os.path.join(out, "ru.json")
    ru = json.load(open(ru_path, encoding="utf-8"))
    items_doc = json.load(gzip.open(os.path.join(out, "items.json.gz"), "rt", encoding="utf-8"))
    items = items_doc["items"]
    promos = json.load(gzip.open(os.path.join(out, "promos.json.gz"), "rt", encoding="utf-8"))["promos"]

    if key:
        in_promo = {c for p in promos for c in p["it"]}
        order = sorted(items.items(), key=lambda kv: (kv[0] not in in_promo, -len(kv[1]["p"])))
        todo = []
        seen = set()
        for code, rec in order:
            n = rec["n"]
            if n and n not in ru and n not in seen:
                seen.add(n)
                todo.append(n)
            if len(todo) >= LIMIT:
                break
        # описания акций тоже переводим (они короткие)
        for p in promos:
            if p["d"] and p["d"] not in ru and p["d"] not in seen and len(todo) < LIMIT + 3000:
                seen.add(p["d"])
                todo.append(p["d"])
        done = 0
        started = time.time()
        for i in range(0, len(todo), BATCH):
            if not todo:
                break
            if time.time() - started > 20 * 60:
                print("перевод: лимит времени 20 минут, остальное — в следующий раз")
                break
            chunk = todo[i:i + BATCH]
            for attempt in range(3):
                try:
                    for he, r in zip(chunk, ask(chunk, key)):
                        if isinstance(r, str) and r.strip():
                            ru[he] = r.strip()
                    done += len(chunk)
                    break
                except urllib.error.HTTPError as e:
                    if e.code in (401, 403):
                        print(f"ПЕРЕВОД ОСТАНОВЛЕН: ключ ANTHROPIC_API_KEY не принят (HTTP {e.code}). Проверь ключ в Settings → Secrets.")
                        todo = []
                        break
                    if e.code == 404 or e.code == 400:
                        print("перевод: ошибка запроса", e.code, e.read()[:300])
                        todo = []
                        break
                    print("перевод: ошибка", e.code, file=sys.stderr)
                    time.sleep(10 * (attempt + 1))
                except Exception as e:  # сеть/лимиты — подождать и повторить
                    print("перевод: ошибка", repr(e)[:200], file=sys.stderr)
                    time.sleep(10 * (attempt + 1))
        print(f"переведено новых: {done}, всего в словаре: {len(ru)}")
    else:
        print("ANTHROPIC_API_KEY не задан — перевод пропущен")

    for rec in items.values():
        if rec["n"] in ru:
            rec["ru"] = ru[rec["n"]]
    for p in promos:
        if p["d"] in ru:
            p["ru"] = ru[p["d"]]
    with gzip.open(os.path.join(out, "items.json.gz"), "wt", encoding="utf-8") as f:
        json.dump(items_doc, f, ensure_ascii=False, separators=(",", ":"))
    with gzip.open(os.path.join(out, "promos.json.gz"), "wt", encoding="utf-8") as f:
        json.dump({"built": items_doc["built"], "promos": promos}, f, ensure_ascii=False, separators=(",", ":"))
    with open(ru_path, "w", encoding="utf-8") as f:
        json.dump(ru, f, ensure_ascii=False, separators=(",", ":"))


if __name__ == "__main__":
    main(*sys.argv[1:])
