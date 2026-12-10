---
name: licence-check
description: Check the licence of any library, model, font, icon or dataset before it is added to Kite. Use before adding a dependency or asset.
---

# Licence check

Do this before adding anything.

1. Find the licence in the project's own repository (the LICENSE file and the README). For models, check the code licence and the weights licence separately, and check each model size on its own.
2. Allowed: Apache-2.0, MIT, BSD-2/3, ISC, CC0, ODbL (with credit), OFL for fonts. Ask the owner first about LGPL, MPL and anything with a "field of use" or attribution clause that affects the UI.
3. Forbidden: any non-commercial licence (CC-BY-NC, research-only), GPL and AGPL code linked into the app, "free for personal use", and anything with no licence.
4. Add a row to the dependency register in `docs/LICENCES-AND-LEGAL.md`: name, version, licence, source URL, date checked, OK to ship.
5. If a credit is required, add it to the app's About screen text.
6. If you cannot confirm the licence from a primary source, do not add it. Tell the owner what is missing.
7. No new library for something about ten lines of Kotlin can do.
