plugins {
    kotlin("jvm") version "1.9.22"
    // Compose renders with Skia, the text and shape engine Chrome uses, for crisp desktop UI.
    id("org.jetbrains.compose") version "1.6.0"
    application
}

version = "7.3.1"

kotlin {
    jvmToolchain(17)
    sourceSets.named("main") {
        kotlin.srcDir("../app/src/main/java")
        kotlin.include(
            "com/whitegame/desktop/**", "com/whitegame/app/network/RouteTlsPlatform.kt", "com/whitegame/app/i18n/**",
            "com/whitegame/app/log/**", "com/whitegame/app/connection/Failover.kt",
            "com/whitegame/app/connection/LivePing.kt", "com/whitegame/app/connection/RelayPath.kt",
            "com/whitegame/app/network/PublicIp.kt", "com/whitegame/app/network/ConsoleProxy.kt", "com/whitegame/app/network/DnsInterception.kt",
            "com/whitegame/app/connection/ShareInfo.kt", "com/whitegame/app/connection/TunnelDns.kt"
        )
        kotlin.include(
            listOf(
                "connection/AwgConfig", "connection/Curve25519", "connection/EnrollmentKey",
                "connection/WarpProvisioning", "connection/HostedProvisioning", "connection/WireGuardProbe",
                "connection/TunnelExport", "data/DnsData", "data/SubscriptionSource", "data/SubscriptionScan",
                "model/Models", "network/CloudflareSpeedTest", "network/Dns", "network/ProbeStats",
                "network/RouteProbe", "network/UdpRouteProbe", "network/NetworkProber", "network/GameComparison", "xray/XrayConfig"
            ).map { "com/whitegame/app/$it.kt" }
        )
    }
}

sourceSets.named("main") {
    resources.srcDir("../app/src/main/assets")
    resources.srcDir("../app/src/main/res")
    resources.include("dns.json", "games_online.json", "*.png", "flags/*.png", "whitegame/*.ps1", "whitegame/*.sh", "font/*.ttf")
}

tasks.processResources {
    from("../app/src/main/res/drawable/logo_bw.png")
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.1")
    implementation("org.json:json:20240303")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.zxing:core:3.5.3")
    // Windows: asks DWM for a dark native title bar to match the dark theme.
    implementation("net.java.dev.jna:jna-platform:5.14.0")
    implementation(compose.desktop.currentOs)
    testImplementation("junit:junit:4.13.2")
    testImplementation(compose.desktop.uiTestJUnit4)
}

application {
    mainClass.set("com.whitegame.desktop.MainKt")
}

// The status bar reads the version from the jar manifest.
tasks.jar {
    manifest { attributes("Implementation-Version" to project.version) }
}
