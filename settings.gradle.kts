// Один Gradle-мультипроект с модулями shop-api и operator-mock (ADR-0006).
plugins {
    // Резолвер toolchain: если JDK 21 нет на машине, Gradle подтянет его через Foojay.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "payment-reconciliation"

include("shop-api", "operator-mock")
