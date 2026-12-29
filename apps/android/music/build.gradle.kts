// Chord, chart and analysis-sheet rules: ports of the web's chords.ts, chart.ts, chart-view.ts, analysis.ts, lyric-rows.ts
// and lyric-layout.ts, checked against contracts/golden/chords.json. Plain Kotlin (no Android) so the tests run anywhere.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}

kotlin { jvmToolchain(21) }
