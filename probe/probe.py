"""Пробный запуск (разрешено пользователем): скачать файлы магазинов и акций трёх сетей,
опубликованные по закону о прозрачности цен, и показать, что пришло."""
import asyncio, traceback
from il_supermarket_scarper.scrappers_factory import ScraperFactory
from il_supermarket_scarper.utils import FileTypesFilters
from il_supermarket_scarper.utils.files.file_output import DiskFileOutput

CHAINS = ["KING_STORE", "KESHET", "SALACH_DABACH"]

async def run(name):
    scraper = ScraperFactory[name].value(file_output=DiskFileOutput(storage_path=f"dumps/{name}"))
    for ftype, limit in [(FileTypesFilters.STORE_FILE.name, 1), (FileTypesFilters.PROMO_FULL_FILE.name, 3)]:
        try:
            res = await scraper.scrape(files_types=[ftype], limit=limit)
            print(name, ftype, "->", res)
        except Exception as e:
            print(name, ftype, "ERROR", repr(e))
            traceback.print_exc()

async def main():
    for c in CHAINS:
        await run(c)

asyncio.run(main())
