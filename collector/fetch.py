"""Скачать свежие PriceFull и PromoFull по нашим филиалам.
Файлы публикуются сетями по закону о прозрачности цен (חוק המזון, פרק ג')."""
import asyncio, os, re, shutil, sys
from il_supermarket_scarper.scrappers_factory import ScraperFactory
from il_supermarket_scarper.utils import FileTypesFilters
from il_supermarket_scarper.utils.files.file_output import DiskFileOutput

STORES = {  # сеть -> номер филиала
    "KING_STORE": "012",      # King Store, Офер Центр, Ноф а-Галиль
    "KESHET": "008",          # Кешет Теамим, Амаль 1, Ноф а-Галиль
    "SALACH_DABACH": "015",   # Дабах, Назарет
}
RAW = os.path.abspath("raw")

async def fetch(chain, store):
    out = os.path.join(RAW, chain)
    shutil.rmtree(out, ignore_errors=True)
    for ftype in (FileTypesFilters.PRICE_FULL_FILE.name, FileTypesFilters.PROMO_FULL_FILE.name):
        scraper = ScraperFactory[chain].value(file_output=DiskFileOutput(storage_path=out))
        n = 0
        try:
            async for res in scraper.scrape(files_types=[ftype], store_id=int(store), limit=2):
                n += 1
                print(chain, ftype, res.file_name, res.error or "ok")
        except Exception as e:  # одна сеть не должна ломать остальные
            print(chain, ftype, "ERROR", repr(e))
        print(chain, ftype, "files:", n)

async def main():
    for chain, store in STORES.items():
        await fetch(chain, store)

asyncio.run(main())
