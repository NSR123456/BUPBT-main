# BUPBT — Bus & Public Transport Tracker

> Android application for real-time, volunteer-driven GPS tracking of public transport buses. Built for the University of Dhaka campus shuttle system with offline-first support, offline map tiles, and a live bus heatmap view.

---

## 📖 Description

**BUPBT (Bus & Public Bus Tracker)** is a **Kotlin-native Android application** that crowdsources real-time bus location data directly from volunteer drivers. Instead of relying on expensive, proprietary GPS hardware on each bus, BUPBT turns any driver's phone into a tracking node. The app streams GPS coordinates (filtered for noise and stationary periods) to a Supabase Postgres backend, where "Viewer" users can watch the buses move on a live MapLibre map.

The project ships with **offline MBTiles maps** (Dhaka metro area) so the tracker and map UI remain fully usable even in low-connectivity areas. A dedicated Foreground Service keeps tracking alive when the driver locks the screen, and uploads are retried via a persistent queue to guarantee data delivery once the network comes back.

---

## ✨ Features

### 🔐 Authentication & Roles
- **Email / Password registration** and login via Supabase Auth
- **Role Selection on first launch**: **Volunteer (Driver)** or **Viewer (Passenger)**
- Role-based UI gating — tracking screens are hidden from Viewers
- Persistent session with proactive token refresh

### 🚍 Driver Side — Tracking
- **Foreground Service** with persistent Android notification (survives Doze / screen-off)
- Configurable GPS **update interval**, **minimum accuracy**, **minimum distance**, **speed cap**
- Dual filtering pipeline (separate filters for local GPX capture vs. server upload)
- **Stationary skip logic** — no junk points when the bus is idling at a stop
- **Pending upload queue** with retries — uploads resume automatically after network loss
- GPX file export of tracked routes to local storage
- Custom tracking mode (for any route, not just predefined ones)
- 2-minute "heartbeat" forced upload to keep the "live" status fresh

### 🚏 Passenger Side — Live View
- **Live Bus Map** — all actively tracked buses rendered on a MapLibre map
- **Heatmap / trail overlay** showing the last N minutes of travel for each bus
- **Sidebar list** of active routes with last-seen timestamp and current driver
- Route-specific focus mode (zoom to a single bus)
- 5-second polling refresh interval for a real-time feel
- Color-coded routes (unique color per route for quick visual distinction)

### 🗺️ Offline-First Maps
- Bundled **MBTiles** vector tile packs (`dhaka2.mbtiles`, `blr.mbtiles`)
- Glyph packs embedded for Arabic / Bengali / Latin script rendering
- Bright-style JSON styling loaded from assets
- Fully offline panning & zooming, no internet required to browse the map

### 🛠️ Other
- **Settings screen** with all tracker / map / upload parameters exposed
- **POI layer** (Points of Interest) loaded from Supabase
- **Tracking History** viewer with GPX replay
- **Error Log** viewer for in-app debugging (no adb required)
- Onboarding carousel for first-time users
- Material 3 (Material You) design components

### Tech Stack
| Layer | Tools |
|---|---|
| Language | **Kotlin 2.x** |
| UI | **ViewBinding**, Fragments, Navigation Component, Material 3 |
| Architecture | MVVM (ViewModel + LiveData), Repository pattern |
| Maps | **MapLibre GL Android 9.6.0** + MBTiles offline packs |
| Location | **Google Play Services Fused Location 20.0.0** |
| Backend | **Supabase Postgrest + Auth** (BOM 3.0.3) |
| Async | **Kotlin Coroutines** + SupervisorJob, Channels, HandlerThreads |
| Serialization | **kotlinx-serialization-json** |
| HTTP client | **Ktor Android 3.0.0** |
| Local I/O | SharedPreferences, Room-adjacent helpers, GPX file writer |

---

## 🔄 Project Workflow

```
┌──────────────────────┐       ┌─────────────────────────┐       ┌──────────────────────┐
│  1. Splash Screen     │       │  2. Auth (Login/Reg)    │       │  3. Role Select +    │
│  (checks auth token) │──────▶│  (Supabase Auth)        │──────▶│     Onboarding       │
└──────────────────────┘       └─────────────────────────┘       └──────────┬───────────┘
                                                                             │
                                                                             ▼
                                                              ┌────────────────────────────┐
                                                              │  4. MainActivity Drawer    │
                                                              │  (Navigation Component)    │
                                                              └──────────┬─────────────────┘
                                                                         │
                       ┌─────────────────────────────────────────────────┼────────────────────────────────────────────┐
                       │                                                 │                                            │
                       ▼                                                 ▼                                            ▼
        ┌──────────────────────────┐                  ┌──────────────────────────────┐            ┌───────────────────────────┐
        │  Volunteer (Driver) Path │                  │       Viewer (Passenger) Path │            │       Shared Screens        │
        │                          │                  │                              │            │                             │
        │  • TrackingFragment      │                  │  • LiveBusesFragment         │            │  • HomeFragment             │
        │  • TrackingSettingsFr.   │                  │  • Live Map + Heatmap        │            │  • PoiFragment              │
        │  • start Foreground Svc. │                  │  • 5s Supabase polling       │            │  • TrackingHistoryFragment  │
        │  • LocalFilter → GPX     │                  │  • GeoJSON → Route coloring  │            │  • SettingsFragment         │
        │  • UploadFilter → Queue  │                  │                              │            │  • Onboarding / Auth        │
        │    → Supabase Postgrest  │                  │                              │            │                             │
        └──────────────────────────┘                  └──────────────────────────────┘            └───────────────────────────┘
```

**Driver workflow (detail):**
1. Driver logs in → selects "Volunteer" role → opens **Tracking Fragment**.
2. Taps **Start** → `TrackingService` is started as a **foreground service** with a persistent notification.
3. `FusedLocationProviderClient` feeds raw GPS into **`LocationFilter`**.
4. The **local filter** (more permissive) writes cleaned points to `TrackingSession` → later exported as **GPX**.
5. The **upload filter** (more strict, distance-gated) pushes into a `PendingUpload` queue.
6. A **background HandlerThread** retries the queue every 10 s; on success, points are inserted into the Supabase `route_locations` table.
7. Driver taps **Stop** → service is torn down, notification is removed, GPX is flushed to disk.

**Viewer workflow (detail):**
1. Passenger logs in → selects "Viewer" role → opens **Live Buses** from the drawer.
2. `MbtilesStyleLoader` loads the offline map style + tiles.
3. A 5-second `Handler` loops fetches the latest rows from `route_locations` grouped by `route_id`.
4. A **GeoJSON FeatureCollection** is built → heatmap trail layer + bus symbol layer are updated atomically.
5. The sidebar RecyclerView shows route names, driver emails, and "last seen N s ago".

---

## 🤝 Contribution & Learning as a CS Student

This project is structured specifically to be **accessible and educational** for Computer Science students. Here is how you can learn and contribute:

### 📚 Learning Opportunities

| Concept | Where to find it in the codebase |
|---|---|
| **Android Foreground Services** | `TrackingService.kt` — notifications, wake locks, WiFi locks, Doze-mode survival |
| **Kotlin Coroutines & Structured Concurrency** | `SupervisorJob`, scoped launch, handler integration inside `TrackingService.kt` |
| **Repository pattern + Offline-first** | `RouteRepository.kt`, `PoiStore.kt`, `TrackStorage.kt` |
| **MapLibre / Mapbox GL customization** | `MbtilesStyleLoader.kt`, `MapLayerUtils.kt` — GeoJSON sources, heatmap layers, symbol layers, filters, expressions |
| **GPS / sensor noise filtering** | `LocationFilter.kt` — Kalman-style smoothing, stationary detection, accuracy capping, distance culling |
| **Offline vector tiles (MBTiles)** | `app/src/main/assets/*.mbtiles` + style JSON, glyph PBF rendering pipeline |
| **Supabase BaaS integration** | `AuthManager.kt`, `DBUtils.kt` — Postgrest REST, Auth tokens, Row-Level-Security friendly inserts |
| **MVVM + Navigation Component** | `MainActivity.kt`, `ui/home`, `ui/slideshow` — drawer, nav graph, ViewModel scoping |
| **Role-based access control (app-level)** | `RoleManager.kt`, drawer menu hiding in `MainActivity.kt` |
| **GPX file format + I/O** | `GpxUtils.kt` — XML building, latitude-longitude-time serialization |

### 🏗️ Contribution Workflow

1. **Fork the repo** on your GitHub account.
2. Clone your fork locally:
   ```bash
   git clone https://github.com/NSR123456/BUPBT-main.git
   cd BUPBT-main
   ```
3. Create a **feature branch**:
   ```bash
   git checkout -b feature/your-feature-name
   ```
4. Work in the relevant package under `app/src/main/java/com/example/tacker/`.
5. Keep your commits **semantic and small** — each commit one logical change.
   ```
   feat(live): add nearest-bus button to LiveBusesFragment
   fix(tracking): clamp LocationFilter speed to < 120 km/h
   docs(readme): add contribution section
   ```
6. Build and test on a **physical Android device** (emulators have terrible GPS emulation).
7. Open a **Pull Request** describing *why* the change is needed, *what* it does, and attach screenshots if it touches UI.

### 🎯 Good First Issues for Students

- [ ] Refactor the refresh loop in `LiveBusesFragment` to use `Flow` instead of `Handler` + `Runnable`.
- [ ] Add a **Route Start / End time** pill to the driver tracking UI.
- [ ] Improve `LocationFilter` with a proper **Kalman filter** implementation.
- [ ] Add a **dark theme** toggle in settings and update the map style.
- [ ] Migrate the upload queue from `ConcurrentLinkedQueue` to a Room database for truly crash-safe persistence.
- [ ] Benchmark `processPendingUploadsAsync()` and add batching to reduce HTTP round-trips.
- [ ] Translate the onboarding screens to Bengali (strings.xml).

---

## 🔬 Reproducibility

This section provides an exact, deterministic recipe for getting the app to build, install, and run with zero surprises.

### 1. Prerequisites (Exact versions)

| Tool | Version | Download / Check |
|---|---|---|
| **Android Studio** | Ladybug (2024.2) or newer | `Help → About` |
| **Android Gradle Plugin** | Bundled with Studio | project/build.gradle.kts |
| **JDK** | **17** (recommended) — Studio ships a compatible JDK | `File → Project Structure → SDK Location → JDK` |
| **Android SDK** | **Platform 36** (Android 16 / Upside Down Cake-ish) | SDK Manager → Show Package Details |
| **minSdk** | **24** (Android 7.0 Nougat) | [build.gradle.kts](app/build.gradle.kts#L13) |
| **targetSdk / compileSdk** | **36** | [build.gradle.kts](app/build.gradle.kts#L9-L14) |

### 2. Supabase setup (Backend)

1. Go to [supabase.com](https://supabase.com) and create a free project.
2. Note down your **Project URL** and **anon key** (Settings → API).
3. Open the SQL Editor and run the **schema seed** (create `routes`, `route_locations`, `pois` tables + RLS policies).
4. In the `app/src/main/java/com/example/tacker/DBUtils.kt` file, update:
   ```kotlin
   const val SUPABASE_URL = "https://YOUR-PROJECT.supabase.co"
   const val SUPABASE_ANON_KEY = "eyJhbGciOi..."
   ```
   *(Or wire it via `local.properties` + BuildConfig for better separation.)*

### 3. MBTiles (Offline Maps)

The project ships **`dhaka2.mbtiles`** and **`blr.mbtiles`** as examples. To rebuild or swap them:

1. Generate an MBTiles pack using [TileMill](https://tilemill-project.github.io/tilemill/), [Planetiler](https://github.com/onthegomap/planetiler), or download a regional extract from [OpenMapTiles](https://data.maptiler.com/downloads/tileset/osm/).
2. Place your `.mbtiles` file under:
   ```
   app/src/main/assets/<your-region>.mbtiles
   ```
3. In the Fragment that loads your map (e.g. `LiveBusesFragment.Companion`), change:
   ```kotlin
   private const val MBTILES_NAME = "your-region.mbtiles"
   ```

### 4. Exact build steps (CLI)

You can reproduce the APK without touching Android Studio by running these commands in the project root:

```bash
# 0. Make sure ANDROID_HOME is set
export ANDROID_HOME=$HOME/Android/Sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties

# 1. Clean, download deps, run unit tests
./gradlew clean assembleDebug testDebugUnitTest --no-daemon

# 2. Locate the output APK
ls -lh app/build/outputs/apk/debug/app-debug.apk

# 3. Install on a connected device (USB debugging enabled)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### 5. Verify runtime behaviour

1. Open the app on **two devices**.
2. **Device A** → sign up as **Volunteer** → go to Tracking → tap **Start**.
3. **Device B** → sign up as **Viewer** → go to **Live Buses**.
4. After ~15 seconds, Device B should render a marker for Device A's route and a growing heatmap trail.
5. Disable WiFi on Device A for 2 minutes, re-enable it → pending uploads are flushed and Device B jumps to the latest position (queue resilience confirmed).

### 6. Known Determinism Guarantees (and where to watch)

- **Pinned Gradle Wrapper**: `gradle/wrapper/gradle-wrapper.properties` — no surprise upgrades.
- **Pinned Supabase BOM**: `3.0.3` — no transitive version drift between auth / postgrest modules.
- **Explicit `play-services-location:20.0.0`** — pinned *below* 21.x because MapLibre 9.6.0 expects `FusedLocationProviderClient` to be a concrete class.
- **`kotlinx-serialization-json 1.6.3`** matched to Kotlin language version in plugins.

If a build fails for you "out of nowhere", 9 times out of 10 it is because the Supabase URL / key in `DBUtils.kt` was not replaced. Check logcat for `SupabaseClient` initialization errors.

---

### 📄 License

Academic / educational use case — check with the project authors before redistribution in a commercial product.
