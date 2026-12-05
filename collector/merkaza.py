"""Акции Merkaza из публичного Telegram-канала t.me/merkazaTelegram.

У Merkaza всего два магазина, по закону публиковать файлы цен она не обязана, поэтому берём
то, что она сама выкладывает в канал. Пост -> Claude вытаскивает товары, цены и сроки -> merkaza.json.
"""
import datetime as dt
import html
import json
import os
import re
import sys
import urllib.error
import urllib.request

URL = "https://t.me/s/merkazaTelegram"
API = "https://api.anthropic.com/v1/messages"
MODEL = os.environ.get("CLAUDE_MODEL", "claude-haiku-5-5")

PROMPT = (
    "Это пост израильского магазина Merkaza (Ноф а-Галиль) на иврите и арабском. "
    "Вытащи из него акции на товары. Ответь ТОЛЬКО JSON-массивом объектов: "
    '{"ru": "товар и условие акции по-русски, коротко", "price": "цена/условие как в посте, например 2 за 50 ₪", '
    '"until": "YYYY-MM-DD или null", "food": true если это еда/напитки/бытовая химия для дома, иначе false, '
    '"cat": одна из категорий — Овощи и фрукты; Мясо, птица, рыба; Молочное и яйца; Хлеб и выпечка; Колбасы и деликатесы; '
    'Бакалея; Консервы, соусы, специи; Заморозка; Сладости и снеки; Напитки; Алкоголь; Бытовая химия; Гигиена и косметика; '
    'Для дома и кухни; Другое}. '
    "Если акций в посте нет (поздравление, вакансии, конкурс) — ответь []. Сегодня {today}.\n\nПост:\n"
)


def fetch_posts():
    req = urllib.request.Request(URL, headers={"User-Agent": "Mozilla/5.0"})
    page = urllib.request.urlopen(req, timeout=60).read().decode("utf-8", "replace")
    posts = []
    for block in page.split('class="tgme_widget_message_wrap')[1:]:
        m_id = re.search(r'data-post="merkazaTelegram/(\d+)"', block)
        m_txt = re.search(r'tgme_widget_message_text[^>]*>(.*?)</div>', block, re.S)
        m_time = re.search(r'<time[^>]*datetime="([^"]+)"', block)
        m_img = re.search(r"tgme_widget_message_photo_wrap[^>]*background-image:url\('([^']+)'\)", block)
        if not m_id or not m_txt:
            continue
        text = re.sub(r"<br\s*/?>", "\n", m_txt.group(1))
        text = html.unescape(re.sub(r"<[^>]+>", "", text)).strip()
        posts.append({"id": int(m_id.group(1)), "date": (m_time.group(1)[:10] if m_time else None),
                      "text": text, "img": m_img.group(1) if m_img else None})
    return posts


def extract(text, key):
    today = dt.date.today().isoformat()
    body = json.dumps({"model": MODEL, "max_tokens": 2000,
                       "messages": [{"role": "user", "content": PROMPT.replace("{today}", today) + text}]}).encode()
    req = urllib.request.Request(API, data=body, headers={
        "x-api-key": key, "anthropic-version": "2023-06-01", "content-type": "application/json"})
    data = json.load(urllib.request.urlopen(req, timeout=120))
    out = "".join(b.get("text", "") for b in data.get("content", []))
    out = out[out.find("["): out.rfind("]") + 1] or "[]"
    return json.loads(out)


def main(prev="prev", out="out"):
    key = os.environ.get("ANTHROPIC_API_KEY", "").strip()
    try:
        cache = json.load(open(os.path.join(prev, "merkaza.json"), encoding="utf-8"))
    except (OSError, ValueError):
        cache = {"posts": {}}
    try:
        posts = fetch_posts()
    except Exception as e:
        print("Merkaza: канал не открылся:", repr(e)[:200])
        posts = []
    bad_key = False
    for p in posts:
        pid = str(p["id"])
        if pid in cache["posts"] and cache["posts"][pid].get("deals") is not None:
            continue
        deals = None
        if key and not bad_key:
            try:
                deals = extract(p["text"], key)
            except urllib.error.HTTPError as e:
                print("Merkaza: ключ/запрос не принят", e.code)
                bad_key = e.code in (400, 401, 403, 404)
            except Exception as e:
                print("Merkaza: не разобрал пост", pid, repr(e)[:150])
        cache["posts"][pid] = {**p, "deals": deals}
    # держим посты за последние 45 дней
    cutoff = (dt.date.today() - dt.timedelta(days=45)).isoformat()
    cache["posts"] = {k: v for k, v in cache["posts"].items() if (v.get("date") or "9999") >= cutoff}
    today = dt.date.today().isoformat()
    active = []
    for pid, p in sorted(cache["posts"].items(), key=lambda kv: -int(kv[0])):
        for d in p.get("deals") or []:
            if d.get("until") and d["until"] < today:
                continue
            active.append({**d, "post": int(pid), "date": p.get("date")})
    cache["active"] = active
    cache["built"] = dt.datetime.now().strftime("%Y-%m-%d %H:%M")
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, "merkaza.json"), "w", encoding="utf-8") as f:
        json.dump(cache, f, ensure_ascii=False, separators=(",", ":"))
    print(f"Merkaza: постов {len(posts)}, действующих акций {len(active)}")


if __name__ == "__main__":
    main(*sys.argv[1:])
