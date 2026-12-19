# Repeated audio detection · 17 December 2026

The host probe passed mono 8 kHz PCM through Brink’s GlassCast PrintBuilder, PrintMatcher and AdRules with two different show IDs. Each row below used one of six start offsets in a 60-second synthetic episode. The reference began at 2 seconds. Both tracks used independent background noise outside the insertion. These are six placements of each pair, not six independent ads.

- **spot** is a 21.014-second synthetic coffee promotion spoken by macOS Samantha.
- **aac** is the same take encoded to AAC at 64 kbps then decoded with afconvert.
- **read** uses the same script spoken by Daniel at 165 words per minute.
- **theme** is a generated 20-second instrumental melody, a negative control.
- **short** is the first eight seconds of the promotion.

The same take and AAC copy each matched 6/6. The shared theme falsely matched 6/6. The different reader, unrelated audio and eight-second overlap each matched 0/6. The ad end was sometimes about a third of a second early. This exercise measures recognition of repeated recordings. It does not establish ad classification accuracy on live feeds or test Android decoding, background scheduling, player seeks or device performance.

| Reference | Candidate | Actual start (ms) | Detected interval (ms) |
|---|---|---:|---|
| spot | spot | 10240.0 | [10368..30976] |
| spot | spot | 10125.375 | [10112..30976] |
| spot | spot | 10136.25 | [10368..30976] |
| spot | spot | 10151.25 | [10368..30912] |
| spot | spot | 10164.0 | [10368..30912] |
| spot | spot | 10178.75 | [10304..30976] |
| spot | aac | 10240.0 | [10368..30976] |
| spot | aac | 10125.375 | [10112..30976] |
| spot | aac | 10136.25 | [10368..30976] |
| spot | aac | 10151.25 | [10112..30912] |
| spot | aac | 10164.0 | [10368..30912] |
| spot | aac | 10178.75 | [10304..30912] |
| spot | read | 10240.0 | [] |
| spot | read | 10125.375 | [] |
| spot | read | 10136.25 | [] |
| spot | read | 10151.25 | [] |
| spot | read | 10164.0 | [] |
| spot | read | 10178.75 | [] |
| theme | theme | 10240.0 | [10176..30144] |
| theme | theme | 10125.375 | [10048..30016] |
| theme | theme | 10136.25 | [10048..30016] |
| theme | theme | 10151.25 | [10112..30016] |
| theme | theme | 10164.0 | [10112..30016] |
| theme | theme | 10178.75 | [10112..30080] |
| spot | theme | 10240.0 | [] |
| spot | theme | 10125.375 | [] |
| spot | theme | 10136.25 | [] |
| spot | theme | 10151.25 | [] |
| spot | theme | 10164.0 | [] |
| spot | theme | 10178.75 | [] |
| short | spot | 10240.0 | [] |
| short | spot | 10125.375 | [] |
| short | spot | 10136.25 | [] |
| short | spot | 10151.25 | [] |
| short | spot | 10164.0 | [] |
| short | spot | 10178.75 | [] |
