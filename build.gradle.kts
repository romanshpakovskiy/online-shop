// Корневой проект кода не содержит: только версии плагинов, которые наследуют модули.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.detekt) apply false
}

// Единый источник артефактов для всех проектов, включая конфигурацию detekt.
allprojects {
    repositories {
        mavenCentral()
    }
}
