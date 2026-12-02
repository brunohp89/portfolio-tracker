# Brief summary for the Android app (plugin change to install)

The Android app's Brief tab and the "Brief pronto" notification show a short summary of the
night's brief (value, day change, MWR, TWR, expected shortfall, projection, allocation and one or
two sentences). The brief writes it as `portfolio_brief_summary.json` in the Drive folder
"Portfolio"; the Worker serves it at `GET /brief/summary` (already deployed, answers 404 until the
file exists). Until then the app shows the full brief and the numbers it can take from the tracker
snapshot.

The plugin `portfolio-brief` lives in claude.ai and cannot be changed from this repository. To
install the change:

1. Copy `brief_summary.py` into the plugin at `skills/daily-brief/scripts/engine/brief_summary.py`.
2. Add this step to `skills/daily-brief/SKILL.md`, after step 10 (brief app page), and bump the
   plugin version:

   ```text
   10b. Android app summary (portfolio_brief_summary.json in PORTFOLIO_FOLDER, read by Bruno's
        Android app through the same Worker). On every run:
        - Bash: `PYTHONDONTWRITEBYTECODE=1 python3 "ENGINE/brief_summary.py" $HOME/pb/results.json "WORKDIR/portfolio_brief_summary.json" && sha256sum "WORKDIR/portfolio_brief_summary.json"`.
        - Google Drive search_files, query `parentId = 'PORTFOLIO_FOLDER' and title = 'portfolio_brief_summary.json'`,
          excludeContentSnippets true: SUMMARY_OLD = the ids found.
        - Google Drive create_file with title `portfolio_brief_summary.json`, parentId PORTFOLIO_FOLDER,
          contentMimeType `application/json`, disableConversionToGoogleType true, base64Content
          `sha256:<hex>:<absolute path>` (a file reference). Only after it succeeded, trash (trash_file,
          never delete) every file in SUMMARY_OLD.
        - If anything fails, say so in one line of the final reply and continue: the app falls back
          to the full brief.
   ```

3. Reinstall the plugin. The next nightly run writes the file and the app picks it up.

The text is built from the numbers only (no model involved): the day's tone and change, the three
largest movers, and the first data note or the number of warnings. Nothing private beyond what the
brief app already shows is written.
