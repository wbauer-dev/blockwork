# Indoor Cycling App – Project Plan

Status: draft v1 · 2026-11-16 · Phase 0–6 done (Play Store prep deferred), Phase 7 (adaptive plan) in progress · open source on GitHub, releases via GitHub Actions

## 1. Goal & scope

An Android app for structured indoor cycling. It runs on a phone and controls a Wahoo KICKR Core in ERG mode while recording heart rate from a Polar H9.

**First release: personal use.** A Play Store release may come later. Design choices should not block that, but Play-Store-only work (backend, policies) waits until then.

### Fixed requirements

| Topic | Decision |
|---|---|
| Target device | Android phone, Android 17 (API 37); portrait first |
| HR sensor | Polar H9, using the standard BLE Heart Rate Service (no Polar SDK) |
| Trainer | Wahoo KICKR Core over FTMS, **ERG mode only** |
| Cadence | Taken from the KICKR Core only (no separate sensor) |
| Training plans | Rule-based generator, plus import of workouts and plans |
| Export | FIT export through the share sheet; optional automatic upload to intervals.icu (personal API key). Strava API dropped (access requires a subscription) – parked on branch `feature/strava-upload` |

### Out of scope (for now)
- Slope/resistance simulation, virtual routes, multiplayer
- ANT+, other trainers or sensors (the architecture still allows adding them)
- Cloud accounts, sync, or any network access beyond the optional intervals.icu upload and the opt-in update check
- iOS, Wear OS

## 2. Tech stack

- **Kotlin**, **Jetpack Compose** (Material 3), single activity
- **Coroutines + Flow**, MVVM (ViewModel + immutable UI state)
- **Hilt** for dependency injection
- **Room** for persistence; **DataStore** for settings (FTP, max HR, paired devices)
- **Nordic Android BLE library** for the GATT layer
- **Vico** for charts (workout profile, ride graphs)
- **Garmin FIT SDK (Java)** for FIT export
- Gradle with Kotlin DSL and a version catalog. Use the latest stable AGP, Kotlin and Compose BOM when the project is created
- `minSdk 31` (Android 12, which has the modern Bluetooth permissions), `targetSdk`/`compileSdk` = latest stable (37)

## 3. Architecture

```
┌─────────────────────────── :app ────────────────────────────┐
│ Compose UI (screens, ViewModels) · Hilt wiring · Navigation  │
│ TrainingService (foreground, type connectedDevice)           │
└──────────────┬───────────────────────┬──────────────────────┘
               │                       │
┌──────────── :ble ───────────┐ ┌──────── :data ──────────────┐
│ DeviceScanner               │ │ Room DB (workouts, plans,   │
│ HeartRateSensor (0x180D)    │ │   rides, samples)           │
│ FtmsTrainer (0x1826)        │ │ Settings (DataStore)        │
│ Simulated devices (dev/test)│ │ FIT export                  │
└──────────────┬──────────────┘ └──────────────┬──────────────┘
               │                               │
┌──────────────┴───────── :domain (pure Kotlin/JVM) ───────────┐
│ Workout model · WorkoutEngine (state machine) · Zones/FTP    │
│ PlanGenerator (rules) · Importers (.zwo, .erg/.mrc, JSON)    │
│ Interfaces: HeartRateSource, Trainer, RideRecorder           │
└──────────────────────────────────────────────────────────────┘
```

- **:domain** has no Android dependencies. It holds the important logic (engine, generator, parsers), so all of it can be unit-tested quickly on the JVM.
- **:ble** implements the domain's `HeartRateSource` and `Trainer` interfaces. **Simulated** versions of both let us build and test the full training flow without hardware.
- **TrainingService** owns the running session (engine, devices, recorder), so a ride keeps going when the screen turns off or the app goes to the background. The UI only observes its state.

### 3.1 BLE details

**Polar H9 – Heart Rate Service 0x180D**
- Subscribe to notifications on Heart Rate Measurement `0x2A37`. Parse the flags byte: UINT8/UINT16 heart rate, optional energy expended, and RR intervals in 1/1024 s.
- Read Battery Level `0x180F/0x2A19` for display.
- The H9 may not allow more than one BLE connection at a time. A watch or another app that is already connected can block it, so the UI must explain this when connecting fails.

**KICKR Core – Fitness Machine Service 0x1826**
- Data: notifications on Indoor Bike Data `0x2AD2`. Parse the flags field: speed, cadence (0.5 rpm resolution), power, and so on, in the order the flags dictate.
- Capabilities: read Fitness Machine Feature `0x2ACC` and Supported Power Range `0x2AD8`.
- Control: write to the Fitness Machine Control Point `0x2AD9` with indications on.
  1. `0x00` Request Control → wait for response `0x80 00 01`
  2. `0x07` Start/Resume
  3. `0x05` Set Target Power (SINT16, watts) at every target change
  4. `0x08` Stop/Pause at the end
- Status: Fitness Machine Status `0x2ADA` notifications (for example, control lost).
- Fallback, only if needed: the Cycling Power Service `0x1818/0x2A63` for power data, with cadence derived from crank revolution data.
- Before development, update the trainer firmware with the Wahoo app. Close Wahoo, Zwift and similar apps during rides, because they can hold the control connection.

**Connection handling**
- Save paired devices by MAC address and reconnect automatically on app start and after a drop, with backoff.
- During a ride, a dropout must not stop the workout. Show a warning, keep the timer running, and send the current target power again after reconnecting.
- Permissions: `BLUETOOTH_SCAN` (`neverForLocation`), `BLUETOOTH_CONNECT`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE`, `POST_NOTIFICATIONS`.

### 3.2 Workout engine

- **Model:** a `Workout` is a list of `Segment`s: steady, ramp, or repeat block (N × [on, off]). Targets are stored as **% of FTP** and turned into watts at ride time, so changing the FTP rescales every workout.
- **Engine:** a 1 Hz tick-based state machine with the states `Idle → Countdown → Running ⇄ Paused → Finished`.
  - Each tick it emits the current segment, time left in the segment, the next segment(s), the target watts, and overall progress.
  - On a segment change it sends the new target to the trainer. Ramps send a new target every few seconds.
  - User controls: pause/resume, skip segment, intensity ±5 % (applies to all following targets), extend the current segment.
- **Recorder:** a 1 Hz sample (time, power, cadence, speed, heart rate, target power) saved to Room. A lap marker is written per segment.

### 3.3 Training screen (core UX)

Portrait layout, readable from about 1 m away on the handlebar:
- **Top:** current power (3 s average) shown large next to the **target power**, colour-coded (under, on, or over target)
- **Middle:** heart rate (with zone colour), cadence, segment time left (large), total time elapsed/remaining
- **Upcoming:** a card for the next interval ("Next: 4:00 @ 280 W") with a countdown
- **Bottom:** workout profile chart with a progress marker and the actual power line drawn over it
- **Cues:** beep and vibration 3-2-1 before each segment change; optional spoken cue ("Next: 4 minutes at 280 watts")
- Screen stays on during the ride; notification controls (pause/skip) come from the foreground service

### 3.4 Workout import

| Format | Notes |
|---|---|
| `.zwo` (Zwift XML) | SteadyState, Warmup/Cooldown (ramps), IntervalsT, Ramp, FreeRide (shown as "free", ERG off) |
| `.erg` / `.mrc` | Absolute watts (`.erg`) or % FTP (`.mrc`) |
| JSON (own format) | Full workouts **and whole plans** (weeks → days → workout references); also used for export/backup |

Import works through the Android file picker and "Open with / Share to app". Imported workouts go into the workout library.

### 3.5 Rule-based plan generator

**Inputs:** FTP, goal, plan length (4–12 weeks), sessions per week, typical session length, preferred days.

**Goals (first set):** *Base endurance*, *FTP build*, *VO2max*, *General fitness*; later added *Polarized (80/20)* with 4×8 long intervals (Seiler et al., 2013) and 30/15 short intervals (Rønnestad et al., 2015).

**Rules:**
- Zones: Coggan power zones (Z1 < 55 %, Z2 56–75 %, Z3 76–90 %, Z4 91–105 %, Z5 106–120 %, Z6 > 120 % FTP)
- Periodization in 3:1 blocks (3 build weeks, 1 recovery week at about 60 % volume)
- Goal-specific mix of session types, for example FTP build = 2 × threshold/sweet spot + 1 × endurance (+ 1 × VO2 in later blocks)
- Progression: each build week makes the time-in-zone harder in a fixed order (more reps → longer reps → higher % FTP)
- No two hard sessions on consecutive days
- An FTP test (ramp test; FTP = 75 % of the best 1-minute power) in week 1 and after each block. The test result can update the FTP after the user confirms it. A ramp test ends at exhaustion, so it counts as done from 10 min on (warmup + 5 ramp minutes) instead of 80 % of its length

**Implementation:** a library of parameterized workout templates (for example `threshold(reps, repMin, pct, restMin)`). The generator picks templates and parameters from the rules. Everything is deterministic and unit-tested.

**Plan view:** a calendar or week list with "today's workout". Completed rides are linked to their planned session.

**Rescheduling:** move a session to another day (or swap two), or shift every open session from a day on by days or weeks (e.g. a pause week); undo via snackbar. Done sessions stay put, nothing moves into the past; session ids stay stable so ride links survive.

### 3.6 History & export

- Ride list and detail view: power/target and heart-rate charts, averages, normalized power, IF, TSS, average and max HR
- **FIT export:** FileId, Activity, Session (sport cycling, sub-sport indoor cycling), one Lap per segment, Record messages at 1 Hz, shared through the Android share sheet
- Upload to Strava or Garmin Connect is done manually with the exported file
- **intervals.icu upload (opt-in):** personal API key (HTTP Basic, athlete id `0`), stored Keystore-encrypted. `POST /api/v1/athlete/0/activities` with the FIT file (incl. HRV/RR messages); 201 = created, 200 = duplicate (intervals.icu de-duplicates by file hash). Auto upload after each ride ≥ 5 min via WorkManager (network constraint, exponential backoff, gives up after 8 attempts); manual upload/retry on the ride screen. Status per ride in `rides.intervals*` (DB v7)
- **Strava API: dropped** (API access requires a subscription). The implementation (OAuth, Keystore-encrypted tokens, upload with polling) is parked on branch `feature/strava-upload`
- **Update check (opt-in, Settings → App updates):** at most once a day on app start (release builds, never during a workout), `GET api.github.com/repos/wbauer-dev/blockwork/releases/latest` without an account; if the tag is newer than the installed versionName, a notice on the home screen links to the release page. Notify only: the user downloads and installs the APK by hand (no `REQUEST_INSTALL_PACKAGES`)
- Network access is used only for intervals.icu and the update check

### 3.7 Daily readiness & plan adaptation

The plan stays the long-term frame. Each day is adjusted to how the rider feels, and later sessions follow how the rider copes with them. Everything is rule-based, runs on the phone, and is deterministic and unit-tested like the generator. No AI service: the inputs are health data (Art. 9 GDPR), and the decision is small enough for rules that can explain themselves.

**Before the ride: readiness.** An optional check-in with four questions, each 1–5 (higher = better): sleep, legs, stress, motivation. It follows short self-report questionnaires (Hooper & Mackinnon, 1995; McLean et al., 2010), which reflect training stress better than most objective markers (Saw et al., 2016).
- Check-in: any answer 1, or three or more answers 2 → red; any answer 2 → amber
- Form "Very tired" (fatigue model, §3.6 overview) → amber; only with ≥ 42 days of ride history, before that the model overstates fatigue
- Hard ride yesterday → amber
- Readiness is the worst of these; two amber signals make red. Every answer ≤ 2 and every other signal is listed as a reason

**Today's session:**

| Readiness | Hard session | Easy session | FTP test |
|---|---|---|---|
| Green | as planned | as planned | as planned |
| Amber | one interval (30/15: one set) less, same intensity and duration | as planned | moved |
| Red | moved; recovery spin today | recovery spin instead | moved |

- **Moved:** to the next free day of the same plan week with no hard session the day before or after. If there is none, the session is left out and shows as missed. Missed work is not made up by stacking sessions
- Imported sessions have no template, so amber leaves them as planned
- The app shows the advice with its reasons ("Poor sleep, hard ride yesterday → …") and applies plan changes with undo, like rescheduling

**After the ride: progression.** One question: "How hard was the session?" (session RPE on the CR-10 scale, Foster et al., 2001). For each hard session type, the last two rides of that type count, but only rides started at green readiness or without a check-in (reduced or moved days say nothing about the plan):

| Outcome | Next sessions of that type |
|---|---|
| Struggled once: stopped during the intervals, intensity lowered for ≥ 25 % of the hard time, or RPE above the type's expected range | repeat that level |
| Struggled twice in a row | one level below the last |
| An eased session went as expected (or easy) | eased sessions one step back toward their planned level: at most one level less eased than the ridden one |
| Too easy twice in a row: completed, and intensity raised for ≥ 50 % of the hard time or RPE below the expected range | skip one level ahead |

- A ride stopped before the first interval, or stopped early but rated below the expected range, does not count: the stop had another reason (time, interruption, a test). It is skipped like an amber day
- Later sessions of the type move by the same number of levels, so the progression continues from there; the return toward the plan moves each eased session toward its own planned level, never above it. An eased ride rated easy counts only for that return, not as the first of two easy rides. Other rides that go as expected change nothing. Each change is shown with its reason and can be undone; an undone change is remembered with the plan and not applied again
- Two easy rides skip a level only within 14 days of the last one; after a break they say little about today (§3.8)
- Only sessions made from a template carry a level (generated plans; older stored plans get it by matching their workouts against the templates). Session types, weeks and recovery weeks never change automatically
- Not planned for now: morning HRV measurement with the H9, wellness data from intervals.icu, a plan-free "workout of the day"

### 3.8 Plan update after missed and off-plan rides

"Update plan to my rides" on the plan screen compares the plan with every ride recorded since it started (on and off the plan) and proposes changes. The rider sees them first and applies or cancels; an applied update can be undone. Rule-based and deterministic like §3.7. Steps, in this order:

1. **Count off-plan rides.** An off-plan ride counts for an open session of the same plan week if it did that session's work; each ride counts once, the most demanding sessions first
   - Hard session: at least 75 % of its interval time at no more than 5 % of FTP below its mean interval target. From 106 % of FTP on all intervals count alike, so 4-min VO2max intervals and 30/15 replace each other. Also counts for a session still ahead this week
   - Easy session: at least 80 % of its duration; only if missed or ridden on its day (an extra easy ride does not cancel the next one). A hard ride never counts as recovery
   - FTP test: only another ramp test, from 10 min on; also counts for a test still ahead this week
2. **Keep hard days apart.** A hard session on the day of, or the day after, a hard ride that was not planned for that day moves to a free day of the week, or swaps with an easy session (not the long ride). If neither fits it stays, and the check-in (§3.7) makes it lighter
3. **Make up missed hard sessions** of the current week on a free day with no hard day before or after, unless other hard rides already took their place. All other missed sessions are left out: missed work is not stacked
4. **Apply open ride results** (progression, §3.7), if the question after a ride was never answered
5. **Resume the progression.** If sessions of a hard type were missed since the last one ridden, the next one takes the first missed level and later ones follow, but not below a level earned by two easy rides. After 14 days without any ride it starts one level lower (an assumption; fitness losses are reported within the first four weeks without training, Mujika & Padilla, 2000). A type that starts later in the plan drops along only if all others fell behind

- Weeks, session types, recovery weeks and the end date stay; for a planned pause there is "Shift plan"
- Counting links the ride to the session (`rides.plannedSessionId`). It does not feed the progression, because another workout says nothing about the session's level
- Only rides recorded in Blockwork are seen. Off-plan rides under 15 min (ramp tests: 10 min) are ignored

## 4. Phases & milestones

### Phase 0 – Setup (½ day)
- Install Android Studio, set up the phone for USB debugging, `git init`
- Use nRF Connect to check the **actual** services on the H9 and KICKR Core (does FTMS exist? Does Indoor Bike Data contain cadence?) and record the results in `docs/devices.md`
- Create the project skeleton: modules `:app`, `:domain`, `:ble`, `:data`, version catalog, Hilt, an empty Compose app on the phone

**Done when:** the app installs on the phone and the device facts are written down.

### Phase 1 – Devices & live data
- Scan/pair screen for both devices, saved pairing, auto-reconnect
- Parse HR Measurement and Indoor Bike Data
- "Live" dashboard: heart rate, power, cadence, speed, connection status, battery
- Simulated HR and trainer devices (switchable in a debug menu)

**Done when:** while pedalling, live heart rate, power and cadence show reliably for 30+ minutes.

### Phase 2 – ERG workouts (MVP)
- Domain: workout model, engine, unit tests
- FTMS control: request control, start, set target power, stop
- TrainingService (foreground), recorder
- Training screen as in §3.3, with a few built-in workouts (for example 4×4 min, sweet spot 3×10, endurance 60 min)
- FTP setting

**Done when:** a complete interval workout runs in ERG mode with the screen off or the app in the background, with cues and saved samples. **← First usable version.**

### Phase 3 – Library & import
- Workout library (list, detail with profile chart, delete)
- Import `.zwo`, `.erg`/`.mrc` and JSON; parser unit tests with sample files
- Simple workout editor (add, edit and reorder segments)
- Ramp FTP test workout with result evaluation
- Note: whole-plan JSON import moved to Phase 5 (together with the plan model); Phase 3 imports single workouts. "Open with / Share to app" is not done yet; import works through the file picker.

### Phase 4 – History & export
- Ride history and ride detail with metrics and charts
- Recovery of rides interrupted by an app kill
- FIT export + share sheet (manual upload to Strava, Garmin Connect, intervals.icu)
- ~~Strava OAuth + upload~~ – dropped: Strava API access requires a subscription. The finished implementation is parked on branch `feature/strava-upload`.

### Phase 5 – Plan generator
- Template library, rule engine, generator unit tests
- Plan creation wizard, calendar/week view, "today's workout", linking rides to planned sessions
- Plan import/export (JSON)

### Phase 6 – Polish (done) / Play Store prep (deferred)
- Done: settings for max heart rate (HR zone colours), workout cues (beeps, vibration, voice announcements 10 s before each interval), theme (system/light/dark); landscape training layout; getting-started card; "Open with Blockwork" / share-to-app import for workout and plan files
- Done later: signed, R8-shrunk release APKs built by GitHub Actions (docs/RELEASING.md)
- Not done: units (metric only)
- Deferred – Play Store: privacy policy, Data Safety form (heart rate counts as **health data**), signing, crash reporting without personal data

### Phase 7 – Adaptive plan (§3.7)
- Domain: readiness from check-in, form and recent rides; today's advice (decision table, move or leave out); progression from ride outcomes; reduced template variants; template level stored on plan sessions
- Data: check-ins in their own table (one per day), readiness and session RPE stored per ride (DB v8). "Delete all rides" also removes the check-ins
- UI: check-in and advice on today's session screen (the today card shows the readiness), moves with undo; RPE question in the ride summary after every ride except ramp tests – for plan rides it adapts the plan and shows what changed, with undo; adapted sessions are marked in the plan ("eased/raised – planned as …")
- Status: built, unit-tested and tried on the phone with simulated rides (debug build)

**Done when:** a red check-in moves the day's hard session, and two struggled rides of a type lower that type's next session, both with undo.

### Phase 8 – Plan update (§3.8)
- Domain: `PlanUpdater` (counting, spacing, making up, resuming), unit-tested including a sweep over random ride histories
- Data: time per intensity in the ride profile; linking rides to sessions later (no schema change)
- UI: "Update plan to my rides" with a preview sheet and undo; the plan header shows the number of missed sessions

**Done when:** after a missed week with an off-plan ride, one tap shows what changes and why, and applying it can be undone.

## 5. Testing strategy

- **Unit tests (JVM):** engine timing and transitions, zone calculation, plan generator rules, all importers, BLE byte parsers (with captured sample packets), FIT writer
- **Simulated devices:** a full training session without hardware, used in instrumented tests and during development
- **Manual device test checklist** per phase: real H9 + KICKR, screen off, connection drop (switch the trainer off and on), a 60-minute ride

## 6. Data protection

- All ride and heart-rate data stays on the phone. It only leaves the phone as a FIT file the user explicitly exports, or as an upload to intervals.icu after the user connected their own API key (opt-in, can be disconnected anytime). The opt-in update check sends no app data; GitHub sees only the phone's IP address and a generic User-Agent.
- Heart-rate data is health data (Art. 9 GDPR). During development, use **simulated or synthetic data only** for tests, sample files and AI-assisted work, and never paste real ride recordings or HR exports into prompts.

## 7. Risks & open points

| Risk | Mitigation |
|---|---|
| KICKR Core firmware without FTMS, or no cadence in Indoor Bike Data | Check in Phase 0; fallback to CPS or the Wahoo proprietary protocol |
| H9 blocked by another connection (watch/app) | Clear error message, note in onboarding |
| Android background/BLE restrictions on Android 17 | Foreground service from Phase 2; test the screen-off case early |
| ERG at low cadence (spiral of death) | Ramp the target smoothly; "ERG off/pause" button |
