plugins {
    // AGP 9 compiles Kotlin itself (built-in Kotlin). Declaring the Kotlin plugin here only
    // pins the compiler version it uses; it must be at least the kotlin-stdlib that
    // dependencies (GeckoView, AndroidX) pull in.
    id("com.android.application") version "9.5.0" apply false
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
}
