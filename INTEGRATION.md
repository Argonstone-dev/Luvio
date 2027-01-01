# Luvio — Amazon Music + Apple Music integration

Patch against https://github.com/Argonstone-dev/Luvio (main).

## What was added

Built-in lossless sources (same pattern as Tidal / Qobuz):

| Source | `SourceKind` | `LosslessProvider` | Broker appVersion | Stream API |
|--------|--------------|--------------------|-------------------|------------|
| Amazon Music | `AMAZON` | `LosslessProvider.Amazon` | `amzn@2.3.12` | `POST /dl/amazeamazeamaze` |
| Apple Music | `APPLE_MUSIC` | `LosslessProvider.AppleMusic` | `apple-music@1.5.2` | `POST /dl/app/download` |

Both use the existing `ZarzSession` verification flow (`api.zarz.moe`). Turning the switch on in **Sources** still runs the same one-time broker check as Tidal/Qobuz.

## Files changed

- `app/.../lossless/LosslessProviders.kt` — Amazon + AppleMusic providers
- `app/.../LosslessSource.kt` — `providerFor` / `kindOf`
- `app/.../SourceKind.kt` — enum entries
- `app/.../SourceRegistry.kt` — factory, built-ins, default-off
- `app/.../ui/screens/SourcesScreen.kt` — toggle + icons
- `README.md` — feature/credits text

## How to apply

From your Luvio repo root:

```bash
# Option A: copy files over
cp -R path/to/this/patch/* .

# Option B: if you keep git history, review the diff then commit
```

Then rebuild:

```bash
./gradlew :app:assembleProdDebug
```

## Behaviour notes

### Amazon Music
- **Search:** Deezer catalogue probe → Songlink ISRC → Amazon ASIN (skill API is too fragile to port fully).
- **Stream:** Zarz ticket + `/dl/amazeamazeamaze` with `codec=flac`.
- ASIN must be 10 characters; rows without a resolved ASIN are skipped.

### Apple Music
- **Search:** `amp-api.music.apple.com` with developer token scraped from `music.apple.com` (same approach as Mornye).
- **Stream:** ticket on `apple:track:<url>`, then `/dl/app/download` with `codec=alac`. Polls `/dl/app/status/{job}` when the broker returns a job id.
- Storefront defaults to `us`.

### Defaults
Both sources ship **disabled** until the user enables + verifies them (same as Tidal/Qobuz).

## Credits / license

Logic adapted from [Mornye-Extension](https://github.com/mornyeapp/Mornye-Extension) (`amazon`, `apple-music`) under LGPL-3.0. Keep license notices when redistributing.

## Known limits

- Amazon search depends on Deezer + Songlink availability; pure Amazon skill search was not fully ported.
- Apple ALAC depends on the broker delivering a direct stream or completing the async job.
- Spatial formats (Atmos / E-AC-3) are not requested in this first pass — FLAC / ALAC only.
