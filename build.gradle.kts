buildscript {
    dependencies {
        classpath("com.android.tools.build:gradle:8.2.0")
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.22")
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
}

allprojects {
    configurations {
        all {
            resolutionStrategy.eachDependency {
                details ->
                    if (details.requested.group == "androidx.compose.compiler") {
                        details.useVersion("1.5.8")
                    }
            }
        }
    }
}

tasks.register("clean", Delete) {
    delete(rootProject.buildDir)
}
