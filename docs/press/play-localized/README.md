# Brink phone screenshots for Google Play

[Browse the gallery](index.html) by language, locale code or featured show. Each set contains Show, Player, Library, Episode and Up Next, in that order.

- [Brink-Play-86.zip](Brink-Play-86.zip) contains 400 localized JPEGs at 1152 × 2048 and 30 US English PNG copies at 1440 × 2560, organized by locale under `phone/`. The unframed original Android PNGs at 1080 × 2400 are in `captures/`.
- [Listing copy](play-optimized.csv) contains the default US English listing and 86 translations. [Translations only](play-translations.csv) omits the default. [Captions](captions.csv) lists the five headlines per locale.
- [Sources](sources.csv) identifies each show, folder and featured episode. The country column is the target market. The source URL identifies the actual storefront and category when applicable. Ranks apply only to that chart. Blank ranks indicate directory results.
- [Checksums](checksums.txt) covers all 830 images. Run `shasum -a 256 -c checksums.txt` from this folder to verify them.
- The 46-locale archive, static previews, copy.txt and listing-drafts.csv are earlier versions.

## Campaign and research

[Posters](Brink-posters.zip) are separate closing cards for external campaigns, excluded from the Play archive. [Market research](market-research.csv) includes the proposed text test and the featured shows for each locale. [Chart sample](chart-sample.csv) preserves the category counts and titles. [Launch plan](launch-plan.md) includes research sources, release checks and experiments. [Install calculator](pace.html) models monthly goals.

## Capture and localization notes

English uses the same five US screens with revised captions and full-canvas shadows for every region. Let these listings inherit the default graphics in Play. Earlier regional English sets are archived separately.

On December 16, 2026, an isolated development build of Brink Android 0.1.1 (6) ran on an Android 16 emulator with 6 GB of RAM. A temporary loader supplied catalog records, downloaded artwork, locale, starting screen, playback and queue state. Brink rendered six folders with three shows each and native frosted blur. The store images add captions and a phone frame. The Romansh set uses partial UI translations in the capture build only. Some controls fall back to English. Review it against the shipping app before publishing.

The 1,440 library placements include 1,198 Apple Podcasts country chart entries, 48 category chart entries and 194 directory results. Charting shows may be international. Directory searches supplemented charts for language relevance or limited coverage, including Persian searches for Iran. Publisher titles, notes and artwork retain their source languages. Latin American Spanish uses Mexico, Arabic uses Saudi Arabia, Catalan and Basque use Spain, and generic Persian uses the UAE.

These files record prepared assets. Check Google Play Console separately for upload and publishing status.

## Restoring the two large ZIP downloads

From this directory, run these commands before opening the archive links.

```sh
cat Brink-Play-86.zip.part-* > Brink-Play-86.zip
cat Brink-regional-translations.zip.part-* > Brink-regional-translations.zip
shasum -a 256 -c archives.sha256
```
