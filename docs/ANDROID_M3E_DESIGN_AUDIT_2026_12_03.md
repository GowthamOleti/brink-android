# Android Material 3 Expressive design audit — 2026-12-03

Scope: every phone screen, sheet and shared component in `android/app`, plus Wear, TV and Automotive at module level.
Method: read-only code review against Material 3 Expressive (M3E) as shipped in `androidx.compose.material3:1.5.0`,
every recommended API checked against the 1.5.0 AAR. Brand rules in `AGENTS.md` (monochrome chrome, pastel accents on
Profile/Stats/Settings, artwork-supplied colour, low-RAM fallbacks) were treated as requirements, not defects.
Not done: no screenshots, emulator or device runs. Items marked *visual check* need eyes on a device.

## Verdict

**The foundation is at M3E level, but the screens aren't there yet.** The hero surfaces are expressive. Most other
screens are solid M3 with expressive touches, and they fall short in the same few shared places.

- **Foundation — A.** `MaterialExpressiveTheme` with `MotionScheme.expressive()` (standard on low-RAM), Google Sans
  Flex with the full emphasized scale, MaterialShapes roles with layer-only morphs, springs everywhere (only 2 `tween`
  in the whole app), wavy progress, `LoadingIndicator`, native `ButtonGroup`/`ToggleButton`/carousel/search bar.
- **Best screens — A:** Home inbox + hero carousel, Continue listening rail, full player, player strip, playback
  settings sheet, player bookmarks, Profile, Settings root, Listening stats, onboarding Topics, loading/empty-state kit.
- **Where it falls short:** menus are baseline M3 everywhere. Pushed-page headers scroll away. The artwork and
  monochrome colour schemes flatten container roles. Error states are bare text. Press morphs are applied unevenly.
  In-page drill-downs have no motion. Each of these is fixed once in a shared helper, which lifts most B screens to A.

**Grades across 66 live surfaces:** 13 A · 39 B · 14 C (+2 unused components graded C/D, listed under dead code).

## Scorecard

| Area | Surface | Grade | Biggest gap |
|---|---|---|---|
| Foundation | Theme, type, shape, motion, tokens | A | Monochrome container roles collide; increased shape tokens unused |
| Shell | Bottom nav + floating toolbar + mini player | B | Hand-rolled icon-only tab capsule; `forceExpanded = true` makes compact chrome unreachable |
| Shell | Page headers / toolbars | B | Headers are list items, so Back scrolls away on pushed pages |
| Shell | Adaptive (rail / sidebar) | C | Baseline `NavigationRailItem`/drawer; selected indicator ≈1.09:1 |
| Shell | Dialogs, sheets, snackbars, menus | B | No M3E menus anywhere; four sheet-header styles |
| Shell | Loading / skeleton / empty states | A | Empty-state CTA ≈1.05:1 on its card |
| Shell | List rows and cards | B | One-action groups get lopsided connected shape, no press morph |
| Home | Inbox feed | A | Dark-mode "Played" label is near-black on dark card (bug) |
| Home | Hero carousel | A | Front-card stroke is a Card border, clipped by the mask mid-swipe |
| Home | Continue listening rail | A | Cover cut-out is picked by position, so it changes on reorder |
| Home | Expected releases sheet | C | Flat rows on same-colour sheet; bespoke header |
| Home | Inbox filters | B | Sort/Show menu hand-built with text headers + manual checks |
| Search | Search bar + results | B | Collapsed bar scrolls away; three row styles in one result list |
| Search | Discover charts / topics | B | Shelves are LazyRows; tile corners jump 12→24→28 dp |
| Search | YouTube discovery | C | Hand-built heading; generic flat rows |
| Up Next | Up Next list | B | Lifted row snaps its shadow; no scale/shape lift |
| Up Next | Queue history sheet | B | Back from a snapshot closes the whole sheet |
| Library | Library main | B | Opening a folder swaps content with no transition |
| Library | Collection entry tiles | B | No press response beyond ripple |
| Library | Playlist grid + detail | B | Grid → playlist swap has no transition; manual playlists reorder one step at a time |
| Library | Smart playlist editor | C | Dropdown-with-check for every choice; numeric fields for duration |
| Library | Folder tiles | B | Ripple clip 24 dp vs body 30/16 dp |
| Library | Folder create/edit sheet | C | Cancel/Save render as two equal filled pills |
| Collections | Downloads | B | Storage, auto-download, filter are three loose blocks |
| Collections | Fix downloads sheet | C | Segmented column splits status/progress/caption into slivers |
| Collections | Bookmarks | B | Title shown twice; bare-text failure states |
| Collections | Bookmark note page | B | Play pair is a Row, not a `ButtonGroup` |
| Collections | History | B | Selection bar at bottom here, top elsewhere |
| Collections | Saved / Liked / Files / Archive | B | Failed first read shows skeleton forever (bug) |
| Collections | Continue Listening page | C | Flat progress on a progress page; no hero; no long-press |
| Show | Show header | B | Toolbar is list item 0, so actions scroll away and no title appears when scrolled |
| Show | Show episode list + filters | B | Sort/group buried four levels deep in settings |
| Show | Show settings sheet | B | Overview ↔ subpage swap is instant |
| Show | Show notes / details | C | Bare-text failure; skeleton→text snap |
| Episode | Episode page | B | Toolbar scrolls away; Play has no more emphasis than Download/More |
| Player | Full player layout | A | Muted ink at 72% alpha can fall to ~3.3:1 |
| Player | Transport controls | B | Hero play button never morphs with play state |
| Player | Secondary actions / More sheet | B | More sheet inherits artwork scheme: flat groups, saturated switches |
| Player | Chapters panel | B | Same artwork-scheme leak; bare-text error |
| Player | Transcript panel | B | Inactive text at 22% alpha (~1.7:1); Bold active cue reflows |
| Player | Player bookmarks | A | Hand-picked 52 dp button height |
| Player | Player strip | A | Play fill contrast checked against pastel, drawn on black |
| Player | Playback settings sheet | A | Speed only applies on Save |
| Player | Sleep timer sheet | B | Custom values typed into a text field; no countdown visual |
| Profile | Profile | A | Section headings lack the pastel chips Settings/Stats use |
| Settings | Settings root | A | Storage and Import & export share a pastel side by side |
| Settings | Settings detail pages | B | `BrinkSettingsChoice` (27 uses) is a legacy dropdown |
| Stats | Listening stats | A | Bare-text load failure |
| Stats | Yearly recap | B | Same scale as the everyday card |
| Account | Library Backup (Drive) | C | Backup list is loose ListItems; raw error text |
| Account | Google / Apple account | B | Four row systems on one page; mismatched button heights |
| Account | Paywall (Brink+) | B | Plan picker is a hand-built Row + RadioButton |
| Account | Help | C | Current error is buried in a subtitle |
| Account | Open source licences | B | Bare red error text |
| Account | Account deletion | C | Destructive confirm is a plain TextButton |
| Onboarding | Flow shell | B | No predictive back between steps; canvas snaps white→black |
| Onboarding | Welcome + sign-in | B | Static hero image; weight override on the headline |
| Onboarding | Intro | B | Ad-hoc 42 sp display style |
| Onboarding | Import hub | B | Hand-made rows, no press morph |
| Onboarding | Import review / progress | C | Wavy indicators without low-RAM fallback (rule) |
| Onboarding | Topics | A | — |
| Onboarding | Suggestions | B | Hand-styled search field; only the corner button toggles |
| Onboarding | Setup / finish | B | Static burst; no progress while saving |
| Wear | Module | B | No `EdgeButton`; scroll transforms on only some screens |
| TV | Module | C | Rebuilds tv-material buttons/cards/list items by hand |
| Automotive | Settings activity (driving UI is the system media centre) | C | Hand-made radio pills and switch rows |

## Highest-leverage fixes (shared code, ranked)

1. **Adopt M3E menus.** There are 29 `DropdownMenu` / 139 `DropdownMenuItem` calls and zero `DropdownMenuPopup`,
   `DropdownMenuGroup`, `SelectableDropdownMenuItem`, `CheckableDropdownMenuItem` or `MenuDefaults` uses.
   Selection is drawn with a manual trailing check, toggles flip their label text, and long menus are flat lists
   (episode menu BrinkComponents.kt:378-427 has up to 12 items; bulk menu BrinkBulkActions.kt:105-123 has 11).
   Also convert `BrinkSettingsChoice` (BrinkSettingsComponents.kt:88-113, 27 call sites): ≤4 options → share the
   private connected-toggle `BrinkSettingsSegmentedChoice` (BrinkPlaybackSettingsSheet.kt:374); longer lists →
   `DropdownMenuPopup` + `SelectableDropdownMenuItem(shapes = MenuDefaults.itemShape(i, n))`.
   Touches every screen.
2. **Pushed-page top bars.** Every header is a LazyColumn item, so Back and actions scroll off on Show
   (BrinkScreens.kt:513), Episode (BrinkEpisodeDestination.kt:234), Settings detail, History, Drive and collections.
   Siblings also use six different header patterns. Pushed pages:
   `LargeFlexibleTopAppBar`/`MediumFlexibleTopAppBar` + `TopAppBarDefaults.exitUntilCollapsedScrollBehavior()`.
   Show/Episode heroes: keep the full-bleed hero as a list item, and put the toolbar in a pinned overlay `TopAppBar`
   with `enterAlwaysScrollBehavior` and the title revealed after the hero. Search: `TopSearchBar` +
   `SearchBarDefaults.enterAlwaysSearchBarScrollBehavior()`. No unflexible APIs are in use anywhere today.
3. **Fix the artwork colour scheme once** (`artworkColorScheme`, BrinkPlayerPalette.kt:233-261). It sets every
   `surfaceContainer*` role to `background` and muted ink to 72% alpha. Containers vanish on show pages and player
   sheets, and muted text drops to ~3.2–4.4:1 on mid-tone artwork. Derive `surfaceContainerLow` as a small ink step
   and pick the muted alpha by a 4.5:1 loop, the same loop as `actionFill`. Wrap the player More sheet
   (BrinkPlayer.kt:182) and Chapters sheet in `monochromeColors(...)` like Bookmarks/Playback/Bedtime already are.
   This also ends the saturated accent on their switches and checkboxes.
4. **Separate the monochrome container roles** (BrinkTheme.kt:36-48). `primaryContainer`, `secondaryContainer` and
   `surfaceContainerHigh` are all #F0F0F0 / #282828. The empty-state CTA (BrinkEmptyStates.kt:66) on its #F5F5F5 card
   is ≈1.05:1 across 41 call sites. Bulk-bar group buttons match the bar at 1:1. Move `secondaryContainer` to the
   #E8E8E8 / #353535 step. *Visual check.*
5. **Play/pause and middle-slot morphs.** The two most prominent play buttons don't morph with play state: the full
   player's middle slot (BrinkPlayerControls.kt:164) and the strip (BrinkPlayerStrip.kt:214). Five sibling surfaces
   do. Connected middle buttons use `shapes.small` both at rest and pressed (BrinkButtonGroups.kt:45-50,
   PocketCastsUi.kt:231-236, BrinkToolbars.kt:224). Use `ButtonGroupDefaults.connectedMiddleButtonPressShape`, and
   add a middle variant of `rememberBrinkPlayPauseShape` or `FilledIconToggleButton` + `toggleableShapes`.
6. **Press-shape coverage.** 76 of 302 button calls omit `shapes =`, 67 of them `TextButton`s, mostly dialog
   buttons. Default the shapes inside `BrinkAlertDialog`, then sweep. Worst files: BrinkScreens.kt, BrinkPlaylists.kt,
   BrinkQueueHistorySheet.kt, BrinkShareUi.kt, BrinkExtras.kt.
7. **Designed failure states.** About a dozen errors are bare `Text` + `TextButton`: Downloads, Bookmarks, Stats,
   Drive, Chapters, playlist grid, queue history, show notes, licences, episode page, Help. Use
   `EmptyCollection(…, BrinkEmptyStyle.Offline)` with `BrinkEmptyAction` retry. History is the model to copy.
8. **Motion for in-page drill-downs.** Library folder (BrinkLibraryScreen.kt:183), playlist detail
   (BrinkPlaylists.kt:210), show settings subpages, the queue-history snapshot and two-pane Settings all swap instantly.
   Wrap them in `BrinkSubpageTransition`, as Profile/Settings/Stats already do. Add a `LazyGridItemScope` twin of
   `brinkAnimateItem()` so grid tiles stop jumping on sort or filter.
9. **Bulk-selection bar** (BrinkBulkActions.kt:79). It's a flat rectangular `Surface`, placed at the top on some pages
   and the bottom on others, and it appears without animation. Use `HorizontalFloatingToolbar` at the bottom inside
   `AnimatedVisibility`, with a `titleMediumEmphasized` count.
10. **Navigation components.** The floating tab capsule (BrinkToolbars.kt:93-127) is hand-rolled and icon-only.
    Floating is a brand rule, so a custom capsule is partly justified, but it could sit on `HorizontalFloatingToolbar`
    and show the selected tab's label. Large screens: `WideNavigationRail` with an `inverseSurface` indicator.
11. **Shape tokens.** `largeIncreased`/`extraLargeIncreased`/`extraExtraLarge` are never used, but 20/32 dp are
    hard-coded. Literals 18, 22 and 24 dp and cover radii 9, 10 and 13 dp drift off the scale. Onboarding and folders
    hand-build connected shapes.
12. **Pick one segmented-list system.** Native `SegmentedListItem` (16 dp, morphs on press/selection) is used on
    Profile and the Settings root. `BrinkSegmentedColumn` + `ListItem` (24/4 dp, static) is used on detail pages,
    Drive, Account and sheets. One screen shows both.

## Bugs and rule breaches found along the way

**Fixed later on 2026-12-03 (uncommitted):** the first six items below, plus the Brink-owned dead code. Notes:
- Transcript inactive text now has a 3:1 floor rather than 4.5:1. On mid-tone covers, 4.5:1 would make it match the
  active phrase.
- The three ported Pocket Casts functions stay, because removing them means updating the MPL notices.
- The cover placeholder is unchanged.

Verified in code:
- **Dark-mode Inbox card.** The card drops its pastel in dark theme (BrinkInboxHome.kt:875), but the footer still
  uses the light pastel scheme (:823). The "Played" label renders black at 72% on a dark card (:826-827).
- **Saved / Liked / Files / Archive.** A failed first read is swallowed (BrinkSavedEpisodeCollection.kt:55-56), so
  `ready == null` keeps skeletons up forever (:124).
- **Low-RAM rule.** Four onboarding wavy indicators have no fallback (BrinkOnboarding.kt:569, 573, 788, 806). Use
  `BrinkLinearProgress`.
- **Transcript contrast.** Inactive phrases are drawn at 22% alpha (BrinkPlayerTranscript.kt:395), and the active
  phrase goes Bold (:396), so the paragraph reflows on every cue.
- **Accent rule.** The player More sheet (BrinkPlayer.kt:182) and Chapters sheet inherit the artwork scheme, putting
  the saturated accent on Switches, Checkboxes and TextButtons.
- **Settings pastels.** Categories take `brinkPastelPair(category.ordinal)` (BrinkScreens.kt:745), so ordinals 7 and
  12 (Storage, Import & export) share sky. The reviewer reports they sit next to each other.
- **Cover placeholder.** It's hard-coded #242424 with a #BDBDBD glyph in light mode too (BrinkComponents.kt:142-145).
  This may be intentional.

Reported by reviewers, *visual check* needed:
- Show-page tonal controls (back, Follow group) can fall to ~1.03–1.14:1 on light low-chroma covers
  (BrinkPlayerPalette.kt:240). The Inbox already guards this with `BrinkArtworkTones.separated(…, 1.2f)`.
- The player strip's play fill is contrast-checked against a pastel reference but drawn on black
  (BrinkPlayerStrip.kt:185).
- Unpadded text inside segmented groups on Storage settings may clip at the corners (BrinkStorageSettings.kt:85-90).

## Dead code to delete
- `BrinkDownloadAutomationSettingsCard.kt` — no callers; an off-system duplicate of the Settings section.
- `BrinkArchiveSettingsCard` / `BrinkArchiveSettingsSheet` (BrinkArchiveSettingsSheet.kt) — no callers. Keep the two
  label helpers, which are used elsewhere.
- `TranscriptPanel` / `ChaptersPanel` (BrinkTranscript.kt) — no callers.
- `PocketShowHeader`, `PocketPodcastRow`, `PocketPlayerControls`, `EpisodeRail` — no callers.

## Decisions for the owner
- **Pastels beyond Profile/Stats/Settings.** Library collection tiles, empty states/status cards, the Bedtime sheet
  and the suggested Downloads hero all use `brinkPastelPair`. AGENTS.md names only Profile, Stats and Settings.
  Either widen the rule or pull these back.
- **Episode page Play emphasis.** Play has the same weight as Download and More in the loved light trio.
  `BrinkIconActionGroup(primaryPlaying, primaryColor)` already supports an accent play button.
- **Tab labels.** Should the selected tab show its label inside the expanded pill?
- **Live speed preview.** The speed draft applies only on Save (BrinkPlaybackSettingsSheet.kt:124-136).

## Other form factors
- **Wear (B).** `AppScaffold`, `TransformingLazyColumn`, expressive motion and animated icon-button shapes are in
  place. Missing: `EdgeButton` for Play/Sync, scroll transforms on Phone, Up Next, Episode, Player and Options rows,
  `SwitchButton`/`ButtonGroup` on the hand-rolled Options screen, and a confirmation on "Remove from watch". The
  tile is raw protolayout, not protolayout-material3. Wear Options strings are hard-coded English.
- **TV (C).** `TvAction`/`TvTile` re-implement tv-material `Button`, `Card` and `ListItem`. There are no screen
  transitions and the loader is the phone spinner. Strings are hard-coded English.
- **Automotive.** The driving UI is the system media centre, so M3E doesn't apply there. The settings activity
  needs connected toggles in place of hand-made radio pills.
