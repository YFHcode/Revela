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
  what sets them off to the app you open, the app that holds you and what it
  adds up to, each with its steps, hours, latest examples and how sure Revela
  is. Below it: who starts it, you or the phone; which apps and people bring you
  back; how places, full days, walking, mood and nights go with your phone use;
  what comes before you order, shop or travel; who you hear from more or less.
  Mark anything "True for me" or "Wrong"; the map follows. From here:
  - **Experiments** turn a link into a two-week test. Revela draws which days are
    test days, says each day what the plan is, checks whether it was kept, and
    answers: cause, no effect, or not sure yet. Messaging apps are never to be left
    closed for a day, only kept under ten minutes each time. Proven links look different on the map
  - **Your manual** sums it all up on one page: triggers, traps, what the phone
    steers, what helps, what makes no difference
- **Today** — screen time so far compared with a usual day at the same hour,
  pickups, most used apps, and the past seven days. **Websites** (off until
  turned on) shows the sites opened in Chrome: how long, when, and what comes
  before and after. Sites from private tabs stay behind a tap
- **Insights** — a short feed of findings you can check against your own life:
  this week against the last four, apps you picked up or dropped, when the
  phone goes down at night, heaviest weekday, weekend apps, busiest hours.
  Each card names real apps and times, and most show the evidence as a chart
- **Rhythm** — what a weekday and a weekend day look like, part by part
- **Blocked sites** (Settings, off until turned on) — closes betting and porn sites, and
  any others the owner adds, on every connection. Turning it on and off takes a code
- **Ask** — optional chat over the summary tables, with your own OpenAI key

## How it works

- `:capture` appends usage events to an encrypted, append-only log every 15
  minutes and whenever the app opens. Optional signals, each with its own
  permission: notifications (app, sender, time, opened or swiped away), places,
  planned minutes per day from the calendar, and steps per day
- `SiteService`, an accessibility service that hears from browsers only, reads the
  site from the address bar. Android says when the browser was open, the recorded
  visits say what was in it, and `SiteSplitter` puts the two together, so the map and
  the experiments treat a site like an app. `SiteHistory` keeps to the days on which
  sites were recorded: a day without recording is not a day without a site. Private tabs
  are recognised by Chrome's badge up to version 159 and by its notification after that;
  in doubt a site counts as private
- Blocking works in `SiteService` too, on what the browser shows, so Wi-Fi, mobile data and
  VPN make no difference. `SiteRules` compares the address with 1.3 million names that ship
  in the app as hashes (`tools/blocklist/build.py` builds them), and with words such sites
  carry in their names. While blocking is on the service also hears from other browsers, which
  it closes because it can't check them, and from Android's settings, where it leaves the two
  pages that would end the blocking. `SiteBlock` keeps a salted hash of the code; `BlockAdmin`,
  a device admin without policies, keeps the app from being removed. Android can leave the
  service switched on without running it, after an update or a crash. `BlockAlarm` notices and
  tells the owner to switch it off and on; `SiteRepair` does so itself once allowed with
  `adb shell pm grant com.yfhcode.revela android.permission.WRITE_SECURE_SETTINGS`. On Xiaomi
  phones Autostart has to be on for Android to restart it. What stays possible: safe
  mode, a computer with USB debugging, a factory reset, and browsers built into other apps
- Quick questions (`CheckIns`, at most five a day, can be turned off) add what no
  sensor knows: why you picked up the phone, how a long session left you, and
  your energy in the morning
- `:pipeline` folds the log into daily and hourly tables. It is incremental:
  opening the app re-reads the last couple of days, not the whole history.
  Bump `RollupRunner.RULES_VERSION` when the rules change to rebuild everything
- `:analysis` (pure JVM, no Android) turns those tables into insights. Every
  finding needs a difference that is large enough to matter and unlikely to be
  chance. `HabitEngineTest` runs the engine on 200 simulated people without
  patterns to make sure it does not invent any. `MapEngine` builds the map from
  episodes (app use with breaks under 30 seconds); every link must beat what the
  same hours of the same kind of day would give by chance, and `MapEngineTest`
  holds it to that on 60 more people who open apps at random. The map covers eight
  weeks. `Handovers` counts an app and the player or viewer it opens as one thing, and
  what has no icon to tap and is gone within 30 seconds is left out. `WhyEngine` adds
  what surrounds the phone, compared with similar moments, days or people, and
  has the same kind of test
- `ExperimentEngine` judges experiments. Every weekday is once a test day and once
  a usual day, in random order. The difference has to stand out from 2,000 pretend
  experiments on the owner's own earlier days, when nothing was changed. In
  `ExperimentEngineTest`, following a plan that does nothing is called a cause for
  about 3 in 100 simulated people who go on for up to six weeks. "Causes" is said
  nowhere else in the app
- `:insights` stores the feed and holds the OpenAI client. A card disappears
  when the data no longer supports it; dismissed cards stay dismissed

`ScreensTest` runs months of simulated history through all of this and draws
the screens to `app/build/screens`.

## Privacy posture

- All raw data stays on this device, encrypted at rest.
- Only the chat uses the network, and only `api.openai.com`; CI enforces both.
  It sends your questions, app names and rows from the summary tables, never raw events,
  contacts, places, notifications, calendar, steps, websites, experiments or your answers. Every request is logged first, under Settings → What left
  the device. Without a key there is no network traffic at all.
- Of websites only the name is kept (`reddit.com`), encrypted with the rest: no full
  addresses, searches, page contents or typing. The chat has no access to them. One tap
  deletes them all, or one site for good.
- Blocking sites happens on the phone. Blocked sites are not recorded.
- Message texts and calendar titles are never read.
- No analytics, no telemetry, no accounts, no ads.

## Building

```
./gradlew build          # assembles + runs JVM unit tests + lint
./gradlew :app:assembleDebug
```

Requires JDK 17+ and the Android SDK (compileSdk 35). minSdk is 28
(Android 9).
