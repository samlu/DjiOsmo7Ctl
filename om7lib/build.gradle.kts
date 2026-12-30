import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.vanniktech.maven.publish)
}

val libGroup = "io.github.samlu"
val libArtifactId = "om7lib"
val libVersion = "1.0.0"

group = libGroup
version = libVersion

android {
    namespace = "com.a0soft.gphone.om7ctl.om7"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-rules.pro")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    testFixtures {
        enable = true
    }
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    implementation(libs.androidx.core.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

mavenPublishing {
    publishToMavenCentral(automaticRelease = false)
    signAllPublications()

    coordinates(libGroup, libArtifactId, libVersion)

    configure(
        AndroidSingleVariantLibrary(
            variant = "release",
            sourcesJar = SourcesJar.Sources(),
            javadocJar = JavadocJar.Javadoc(),
        ),
    )

    pom {
        name.set("Om7Lib")
        description.set("UI-independent Android BLE/DUML v1 controller library for DJI Osmo Mobile 7 (OM7).")
        inceptionYear.set("2026")
        url.set("https://github.com/samlu/DjiOsmo7Ctl")
        licenses {
            license {
                name.set("The Apache Software License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("repo")
            }
        }
        developers {
            developer {
                id.set("samlu")
                name.set("sam")
                email.set("ysl.sam.lu@gmail.com")
                url.set("https://github.com/samlu")
            }
        }
        scm {
            url.set("https://github.com/samlu/DjiOsmo7Ctl")
            connection.set("scm:git:git://github.com/samlu/DjiOsmo7Ctl.git")
            developerConnection.set("scm:git:ssh://git@github.com/samlu/DjiOsmo7Ctl.git")
        }
    }
}
