// The player's rules and its mixer, with no Android in them: the mix rules (the web's mix.ts), the mixing of every stem
// at one sample position, the click, the end of the song, key and tempo steps. The app gives it decoders and an output.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    testImplementation(libs.junit)
}

kotlin { jvmToolchain(21) }
