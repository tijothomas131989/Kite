# Kite

Offline-first car cockpit and 3D replay app for phone, tablet and TV.

**Current phase: R0, the Kite Probe.** A pilot app that records what a tablet can see (cameras, lens data, GPS, sensors, OBD-II, codecs, GPU) and exports a report. The result decides the baseline hardware and the camera plan.

- Working rules for Claude Code: [`CLAUDE.md`](CLAUDE.md)
- What the Probe must do: [`docs/PROBE-SPEC.md`](docs/PROBE-SPEC.md)
- Prompts to paste in order: [`docs/FIRST-PROMPTS.md`](docs/FIRST-PROMPTS.md)
- How the helper tests in the car: [`docs/FIELD-TEST-GUIDE.md`](docs/FIELD-TEST-GUIDE.md)
- Decisions and open questions: [`docs/DECISIONS.md`](docs/DECISIONS.md)
- Licences and legal notes: [`docs/LICENCES-AND-LEGAL.md`](docs/LICENCES-AND-LEGAL.md)

## Getting the app onto a tablet

Every push builds a debug APK in GitHub Actions. Download it from the run's Artifacts, or from Releases for tagged versions (`v0.1.0` and so on). Copy it to the tablet by USB stick or Nearby Share, or let the tablet use a phone hotspot for a minute. Then install it. Android will ask to allow installs from that source.

Licence: all rights reserved for now (decision pending).
