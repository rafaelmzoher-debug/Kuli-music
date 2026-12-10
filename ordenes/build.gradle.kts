plugins { id("com.android.application") }
// V263: con -Pequipo=true sale la versión para compañeros (otro paquete, otra carpeta, sin tu NAS ni tus albaranes).
val equipo = project.hasProperty("equipo")
if (equipo) { base.archivesName.set("ordenes-equipo") }
android {
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file(".kuli/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    packaging {
        resources {
            excludes += setOf("META-INF/versions/**", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/LICENSE*", "META-INF/NOTICE*", "META-INF/*.kotlin_module")
            pickFirsts += setOf("META-INF/MANIFEST.MF", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
        }
    }
    namespace = "com.kuli.ordenes"
    compileSdk = 35
    defaultConfig {
        applicationId = if (equipo) "com.kuli.ordenes.equipo" else "com.kuli.ordenes"
        buildConfigField("boolean", "EQUIPO", equipo.toString())
        buildConfigField("String", "RAIZ", if (equipo) "\"Almacen Circet\"" else "\"Almacen de Rafa\"")
        buildConfigField("String", "IP_NAS", if (equipo) "\"\"" else "\"192.168.1.46\"")
        manifestPlaceholders["etiqueta"] = if (equipo) "CIRCET ORDENES EQUIPO" else "CIRCET ORDENES"
        minSdk = 26
        targetSdk = 28
        versionCode = 77
        versionName = "2.64"
    }
    buildFeatures { buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation("com.google.zxing:core:3.5.3")
    // Una sola versión de Kotlin para todas las librerías (evita "Duplicate class kotlin...").
    implementation(platform("org.jetbrains.kotlin:kotlin-bom:1.8.22"))
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
    implementation("com.hierynomus:smbj:0.13.0")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
    implementation("androidx.activity:activity:1.9.3")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0") { exclude(group = "org.bouncycastle") }
}
