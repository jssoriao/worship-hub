// The API as the app uses it (sign-in, churches, songs, services), on the generated client. Plain Kotlin (no Android), so
// its tests run against a fake server on any machine.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    api(project(":api"))
    api(project(":music"))
    api(project(":audio"))
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
}

kotlin { jvmToolchain(21) }
