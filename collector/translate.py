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
LIMIT = int(os.environ.get("TRANSLATE_LIMIT", "9000"))
BATCH = 50
WORKERS = 6

PROMPT = (
    "Переведи названия товаров израильского супермаркета с иврита на русский. "
    "Пиши коротко и понятно, как на ценнике: что это за товар, марка (латиницей или как принято по-русски), "
    "вес/объём. Сокращения вроде ג' = г, מל = мл, יח = шт. Не добавляй ничего лишнего. "
    "Ответь ТОЛЬКО JSON-массивом строк той же длины и в том же порядке, что и вход.\n\n"
)
PROMO_PROMPT = (
    "Переведи описания акций израильского супермаркета с иврита на русский. "
    "ОБЯЗАТЕЛЬНО сохрани условия и цены: «2 ב 14.90» = «2 за 14.90 ₪», «ב 39.90» = «за 39.90 ₪», "
    "«ל 100 גר» = «за 100 г», «השני ב-50%» = «второй за полцены», «1+1» оставь как есть. "
    "Пиши коротко, марки латиницей или как принято по-русски. "
    "Ответь ТОЛЬКО JSON-массивом строк той же длины и в том же порядке, что и вход.\n\n"
)
CATEGORIES = [  # тот же порядок, что в приложении (Categories.kt)
    "Овощи и фрукты", "Мясо, птица, рыба", "Молочное и яйца", "Хлеб и выпечка", "Колбасы и деликатесы",
    "Бакалея", "Консервы, соусы, специи", "Заморозка", "Сладости и снеки", "Напитки", "Алкоголь",
    "Бытовая химия", "Гигиена и косметика", "Для дома и кухни", "Другое",
]
CAT_KEY = "C|"  # категории акций в том же словаре
CAT_PROMPT = (
    "Определи категорию товара для каждой акции израильского супермаркета. Категории (номер: название): "
    + "; ".join(f"{i}: {c}" for i, c in enumerate(CATEGORIES))
    + ". Ответь ТОЛЬКО JSON-массивом чисел той же длины и в том же порядке, что и вход.\n\n"
)
PROMO_KEY = "P|"  # переводы акций храним с этой приставкой, отдельно от названий товаров


def ask(names, key, prompt=PROMPT):
    body = json.dumps({
        "model": MODEL,
        "max_tokens": 12000,
        "messages": [{"role": "user", "content": prompt + json.dumps(names, ensure_ascii=False)}],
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


def classify_promos(promos, ru, key):
    """Категория для каждой акции (по описанию на иврите). Результат копится в том же словаре ru.json."""
    from concurrent.futures import ThreadPoolExecutor
    todo, seen = [], set()
    for p in promos:
        d = p["d"]
        if d and CAT_KEY + d not in ru and d not in seen:
            seen.add(d)
            todo.append(d)
    started = time.time()

    def run(chunk):
        if time.time() - started > 10 * 60:
            return {}
        for attempt in range(3):
            try:
                nums = ask(chunk, key, CAT_PROMPT)
                return {d: CATEGORIES[int(n)] for d, n in zip(chunk, nums) if str(n).strip().isdigit() and int(n) < len(CATEGORIES)}
            except urllib.error.HTTPError as e:
                if e.code in (400, 401, 403, 404):
                    return {}
                time.sleep(10 * (attempt + 1))
            except Exception:
                if len(chunk) > 10:
                    h = len(chunk) // 2
                    return {**run(chunk[:h]), **run(chunk[h:])}
                return {}
        return {}

    chunks = [todo[i:i + 100] for i in range(0, len(todo), 100)]
    got = 0
    with ThreadPoolExecutor(WORKERS) as pool:
        for res in pool.map(run, chunks):
            for d, c in res.items():
                ru[CAT_KEY + d] = c
                got += 1
    print(f"категории акций: новых {got}, без категории осталось {len(todo) - got}")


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
        promo_todo, promo_seen = [], set()
        for p in promos:
            if p["d"] and PROMO_KEY + p["d"] not in ru and p["d"] not in promo_seen and len(promo_todo) < 4000:
                promo_seen.add(p["d"])
                promo_todo.append(p["d"])
        done = 0
        started = time.time()
        stop = {"key": False}

        def run(job, depth=0):
            chunk, prompt = job
            """Перевести пачку; если ответ обрезан — поделить пополам."""
            if stop["key"] or time.time() - started > 20 * 60:
                return {}
            for attempt in range(3):
                try:
                    return dict(zip(chunk, ask(chunk, key, prompt)))
                except urllib.error.HTTPError as e:
                    if e.code in (400, 401, 403, 404):
                        print(f"ПЕРЕВОД ОСТАНОВЛЕН: запрос не принят (HTTP {e.code}) {e.read()[:200]!r}")
                        stop["key"] = True
                        return {}
                    time.sleep(10 * (attempt + 1))  # лимиты/перегрузка
                except (ValueError, json.JSONDecodeError):
                    if len(chunk) > 5 and depth < 4:
                        half = len(chunk) // 2
                        return {**run((chunk[:half], prompt), depth + 1), **run((chunk[half:], prompt), depth + 1)}
                    return {}
                except Exception as e:
                    print("перевод: ошибка", repr(e)[:200], file=sys.stderr)
                    time.sleep(10 * (attempt + 1))
            return {}

        from concurrent.futures import ThreadPoolExecutor
        jobs = [(promo_todo[i:i + BATCH], PROMO_PROMPT) for i in range(0, len(promo_todo), BATCH)]
        jobs += [(todo[i:i + BATCH], PROMPT) for i in range(0, len(todo), BATCH)]
        with ThreadPoolExecutor(WORKERS) as pool:
            for job, res in zip(jobs, pool.map(run, jobs)):
                prefix = PROMO_KEY if job[1] is PROMO_PROMPT else ""
                for he, r in res.items():
                    if isinstance(r, str) and r.strip():
                        ru[prefix + he] = r.strip()
                        done += 1
        if time.time() - started > 20 * 60:
            print("перевод: лимит времени 20 минут, остальное — в следующий раз")
        print(f"переведено новых: {done}, всего в словаре: {len(ru)}")
    else:
        print("ANTHROPIC_API_KEY не задан — перевод пропущен")

    if key:
        classify_promos(promos, ru, key)

    for rec in items.values():
        if rec["n"] in ru:
            rec["ru"] = ru[rec["n"]]
    for p in promos:
        if PROMO_KEY + p["d"] in ru:
            p["ru"] = ru[PROMO_KEY + p["d"]]
        if CAT_KEY + p["d"] in ru:
            p["cat"] = ru[CAT_KEY + p["d"]]
    with gzip.open(os.path.join(out, "items.json.gz"), "wt", encoding="utf-8") as f:
        json.dump(items_doc, f, ensure_ascii=False, separators=(",", ":"))
    with gzip.open(os.path.join(out, "promos.json.gz"), "wt", encoding="utf-8") as f:
        json.dump({"built": items_doc["built"], "promos": promos}, f, ensure_ascii=False, separators=(",", ":"))
    with open(ru_path, "w", encoding="utf-8") as f:
        json.dump(ru, f, ensure_ascii=False, separators=(",", ":"))


if __name__ == "__main__":
    main(*sys.argv[1:])
