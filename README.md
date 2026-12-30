# Revela

A personal behavioral pattern engine for Android. Single-user, on-device,
local-first. Revela quietly observes how you use your phone and surfaces the
patterns you can't see from the inside — rhythms, routines, triggers, and
drift over time. A mirror, not a scold.

See [PLAN.md](PLAN.md) for the full implementation plan and
milestone breakdown.

## What it does

Five tabs:

- **Map** — how the phone pulls you in: the three to five strongest loops, from
  the app you open to the app that holds you to what it adds up to, each with
  its steps, hours, latest examples and how sure Revela is. Below it, the hours
  you are most easily pulled in, kinds of sessions, what leads to what, how soon
  you come back, and how evenings and nights go together. Mark anything "True
  for me" or "Wrong"; the map follows
- **Today** — screen time so far compared with a usual day at the same hour,
  pickups, most used apps, and the past seven days
- **Insights** — a short feed of findings you can check against your own life:
  this week against the last four, apps you picked up or dropped, when the
  phone goes down at night, heaviest weekday, weekend apps, busiest hours.
  Each card names real apps and times, and most show the evidence as a chart
- **Rhythm** — what a weekday and a weekend day look like, part by part
- **Ask** — optional chat over the summary tables, with your own OpenAI key

## How it works

- `:capture` appends usage events to an encrypted, append-only log every 15
  minutes and whenever the app opens (optional: notification timing, places,
  calendar)
- `:pipeline` folds the log into daily and hourly tables. It is incremental:
  opening the app re-reads the last couple of days, not the whole history.
  Bump `RollupRunner.RULES_VERSION` when the rules change to rebuild everything
- `:analysis` (pure JVM, no Android) turns those tables into insights. Every
  finding needs a difference that is large enough to matter and unlikely to be
  chance. `HabitEngineTest` runs the engine on 200 simulated people without
  patterns to make sure it does not invent any. `MapEngine` builds the map from
  episodes (app use with breaks under 30 seconds); every link must beat what the
  same hours of the same kind of day would give by chance, and `MapEngineTest`
  holds it to that on 60 more people who open apps at random
- `:insights` stores the feed and holds the OpenAI client. A card disappears
  when the data no longer supports it; dismissed cards stay dismissed

`ScreensTest` runs months of simulated history through all of this and draws
the screens to `app/build/screens`.

## Privacy posture

- All raw data stays on this device, encrypted at rest.
- Only the chat uses the network, and only `api.openai.com`; CI enforces both.
  It sends your question and rows from the summary tables, never raw events,
  contacts or places. Every request is logged first, under Settings → What left
  the device. Without a key there is no network traffic at all.
- No analytics, no telemetry, no accounts, no ads.

## Building

```
./gradlew build          # assembles + runs JVM unit tests + lint
./gradlew :app:assembleDebug
```

Requires JDK 17+ and the Android SDK (compileSdk 35). minSdk is 28
(Android 9).
