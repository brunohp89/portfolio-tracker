# Brief data for the Android app (plugin change to install)

The Android app shows the brief natively: every section of the HTML brief (key figures, value over
time, daily returns, calendar, benchmark, P&L bridge, contributions, return by deposit, positions,
allocation, income, countries, VaR, projection, closed positions, CDs, crypto wallets, data notes).
The brief writes two files to the Drive folder "Portfolio", which the Worker serves:

| File | Route | Script | Used for |
|---|---|---|---|
| `portfolio_brief_data.json` | `GET /brief/data` | `brief_data.py` (with `brief_page.py`) | the native Brief tab |
| `portfolio_brief_summary.json` | `GET /brief/summary` | `brief_summary.py` | the "Brief pronto" notification |

Both routes answer 404 until the files exist; the app then shows the HTML brief.

`brief_data.py` imports the engine's `render.py`, so every figure is exactly the HTML brief's. Each
section is built on its own (a failing one is reported and left out) and the script always exits 0.
Crypto wallet addresses are shortened and transaction ids left out.

Since data version 2 the file also carries `page`: `brief_page.py` reads the HTML page render.py has
just written and turns it into blocks (key figure cards in USD and EUR, every paragraph, the stats
lists, every table with all its columns and rows, the folded tables, the notes and the world map's
shapes), so the app shows the brief one to one. Charts stay native in the app: the page only marks
where each one goes. Tested on 2026-12-02 against a real run of the engine (0.13.0): all sections
written, about 460 KB (served compressed).

## Install

1. Copy `brief_data.py`, `brief_page.py` and `brief_summary.py` into the plugin at `skills/daily-brief/scripts/engine/`.
2. Add this step to `skills/daily-brief/SKILL.md`, after step 10 (brief app page), and bump the
   plugin version:

   ```text
   10b. Android app files (portfolio_brief_data.json and portfolio_brief_summary.json in PORTFOLIO_FOLDER,
        read by Bruno's Android app through the same Worker). On every run:
        - Bash: `cd $HOME/pb && PYTHONDONTWRITEBYTECODE=1 python3 "ENGINE/brief_data.py" results.json "WORKDIR/portfolio_brief_data.json" --geo geo_cache.json; PYTHONDONTWRITEBYTECODE=1 python3 "ENGINE/brief_summary.py" results.json "WORKDIR/portfolio_brief_summary.json"; sha256sum "WORKDIR/portfolio_brief_data.json" "WORKDIR/portfolio_brief_summary.json"`.
          Note any BRIEF_DATA_FAILED or BRIEF_DATA_SECTION_FAILED line for the final reply.
        - Google Drive search_files, query `parentId = 'PORTFOLIO_FOLDER' and (title = 'portfolio_brief_data.json' or title = 'portfolio_brief_summary.json')`,
          excludeContentSnippets true: APP_OLD = the ids found.
        - For each of the two files that exists: Google Drive create_file with that title, parentId PORTFOLIO_FOLDER,
          contentMimeType `application/json`, disableConversionToGoogleType true, base64Content
          `sha256:<hex>:<absolute path>` (a file reference, never the content). Only after both succeeded,
          trash (trash_file, never delete) every file in APP_OLD.
        - If anything fails, say so in one line of the final reply and continue: the app falls back to
          the HTML brief.
   ```

3. Reinstall the plugin. The next nightly run writes the files and the app picks them up.
