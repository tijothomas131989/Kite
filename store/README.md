# Store files for Kite

| Path | What | Play limit |
|---|---|---|
| `graphics/icon-512.png` | App icon, 512 × 512, 32-bit PNG | ≤ 1024 KB |
| `graphics/feature-1024x500.png` | Feature graphic, 24-bit PNG | required |
| `graphics/*.svg`, `*.html` | Sources: edit, then render again | — |
| `screenshots/phone/` | 1080 × 1920, made by CI (`.github/workflows/screenshots.yml`) | 2–8 |
| `screenshots/tablet/` | 1920 × 1080, made by CI | 4 or more |
| `listing/title.txt` | Store name | 30 characters |
| `listing/short-description.txt` | Short description | 80 |
| `listing/full-description.txt` | Full description | 4000 |
| `listing/release-notes-0.3.0.txt` | What's new, closed test | 500 |
| `listing/release-notes-0.3.1.txt` | What's new, closed test (BLE OBD fix) | 500 |
| `listing/release-notes-0.4.0.txt` | What's new, closed test (3D road view on Home) | 500 |
| `listing/release-notes-0.4.1.txt` | What's new, closed test (realistic 3D view, Kerala maps) | 500 |
| `listing/release-notes-0.4.2.txt` | What's new, closed test (honest OBD status, Settings cards, 3D view everywhere) | 500 |
| `listing/release-notes-0.4.3.txt` | What's new, closed test (download maps from anywhere, OBD status, Settings cards) | 500 |
| `listing/release-notes-0.4.4.txt` | What's new, closed test (3D hills and valleys, maps over mobile data on phones, all districts) | 500 |
| `listing/release-notes-1.0.0.txt` | What's new, production | 500 |
| `PLAY-CONSOLE.md` | Every Play Console answer, step by step | — |

Screenshots are real: the debug build on an Android 16 emulator, with the demo car and sample papers and expenses (`ui/ScreenshotHook.kt`, debug builds only). Pick the best 8 for each device type when you upload. Leave out `00-welcome` if you want only feature screens.
Only list features that work. If a feature changes, change `full-description.txt` in the same pull request.

Suggested 8 for Play (in this order):
- Phone: `01-dashboard`, `10-card-engine`, `18-map-page`, `21-maps`, `04-health`, `02-papers`, `03-expenses`, `05-themes`.
- Tablet: `01-dashboard`, `21-maps`, `04-health`, `02-papers`, `03-expenses`, `24-car`, `26-family`, `05-themes`.
