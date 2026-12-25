"""Разовая проверка: сколько товаров из каталога есть в Open Food Facts и есть ли у них калории."""
import gzip, json, random, time, urllib.request, collections
items = json.load(gzip.open("items.json.gz", "rt", encoding="utf-8"))["items"]
codes = [c for c, r in items.items() if len(c) >= 8 and c.isdigit()]
multi = [c for c in codes if len(items[c]["p"]) >= 2]
random.seed(7)
sample = random.sample(multi, 200) + random.sample([c for c in codes if c not in set(multi)], 100)
found = kcal = 0
by_prefix = collections.Counter(); by_prefix_found = collections.Counter()
examples = []
for c in sample:
    bc = c.zfill(13) if len(c) in (11, 12) else c
    pre = "729" if bc.startswith("729") else "other"
    by_prefix[pre] += 1
    url = f"https://world.openfoodfacts.org/api/v2/product/{bc}.json?fields=product_name,nutriments,nutrition_data_per"
    try:
        req = urllib.request.Request(url, headers={"User-Agent": "SuperPriceApp/1.0 (personal; github.com/ShakhovAlexey/super)"})
        d = json.load(urllib.request.urlopen(req, timeout=20))
    except Exception as e:
        d = {}
    if d.get("status") == 1:
        found += 1; by_prefix_found[pre] += 1
        n = d["product"].get("nutriments", {})
        if "energy-kcal_100g" in n:
            kcal += 1
            if len(examples) < 8:
                examples.append((items[c].get("ru") or items[c]["n"], n.get("energy-kcal_100g"), n.get("proteins_100g"), n.get("fat_100g"), n.get("carbohydrates_100g")))
    time.sleep(0.7)
print(f"проверено {len(sample)}: найдено в OFF {found} ({found*100//len(sample)}%), с калориями {kcal} ({kcal*100//len(sample)}%)")
print("израильские (729…):", by_prefix_found["729"], "из", by_prefix["729"], " импорт:", by_prefix_found["other"], "из", by_prefix["other"])
for e in examples: print("  ", e)
