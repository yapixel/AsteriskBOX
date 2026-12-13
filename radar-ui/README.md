# midori-radar-ui

Standalone Jetpack Compose Android library module providing the Midori radar visual field (`midori.radar.ui.MidoriRadarField`) and azimuthal vector world map backdrop (`midori.radar.ui.MidoriRadarMap`).

## Features

- Concentric breathing radar shells with atmospheric bloom
- Conical scanner sweep with traffic-responsive cadence and calm-sentry bypass mode (`isVpnBypass`)
- HUD-yielding 24-tick orbital compass dial and counter-rotating tracking arcs (`heroRadarHudYield`, `heroRadarArcSweep`)
- Connection-mapped phosphor echo blips (`HeroRadarBlipAngles`, `HeroRadarBlipFractions`)
- Dual outward sonar waves, translucent center crosshair, and tactile lock-in pulse
- Reduced-motion support (`reduceMotion`) and exploration dimming (`radarDimFraction`)
- Full-bleed azimuthal vector world map (`MidoriRadarMap`, `MidoriRadarMapCameraController`) with bundled binary coastline data (`res/raw/world_map.bin`), drag-to-explore camera spring, directional geodesic flow arcs, and collision-free flow pills

## Integration

Include this repository as a Git submodule (e.g. `radar-ui`) in a Gradle project providing `ProjectConfig` and `libs.plugins.android.library`, `libs.plugins.compose.compiler`, `libs.compose.foundation`, and `libs.compose.ui`:

```kotlin
// settings.gradle.kts
include(":radar-ui")

// app/build.gradle.kts
dependencies {
    implementation(project(":radar-ui"))
}
```

## License

GPL-3.0. See [LICENSE](LICENSE).
