import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// لو حابب تطلّع APK موقّع للتوزيع: اعمل ملف keystore.properties
// جانب build.gradle.kts الرئيسي (شوف keystore.properties.example)
val keystoreFile = rootProject.file("keystore.properties")
val keystoreProps = Properties().apply {
    if (keystoreFile.exists()) {
        FileInputStream(keystoreFile).use { load(it) }
    }
}

android {
    namespace = "com.auravpn.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.auravpn.app"
        minSdk = 24
        targetSdk = 35
        versionCode = 29
        versionName = "1.15.0"
    }

    signingConfigs {
        if (keystoreFile.exists()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // التصغير مغلق حالياً؛ قواعد keep جاهزة في proguard-rules.pro عند تفعيله
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        // واجهة خدمة Shizuku الاختيارية (IHeroShellService)
        aidl = true
    }

    testOptions {
        unitTests.all {
            // اتصالات Java dual-stack إلى 127.0.0.1 تُعترض في بيئة البناء
            it.jvmArgs("-Djava.net.preferIPv4Stack=true")
        }
    }

    // حزم ABI رسمي من Gradle: APK arm64 خفيف + APK شامل.
    // مهم: لا تُصنع نسخة arm64 يدوياً بإعادة ضغط APK الشامل، لأن
    // أندرويد 11+ يرفض تثبيت تطبيق targetSdk 30+ إذا كان
    // resources.arsc مضغوطاً (INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED)
    // وهو ما حدث في ملف 1.14.3 arm64 المسلّم.
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = true
        }
    }

    packaging {
        // libheroopenvpn.so ثنائي OpenVPN يُشغَّل كعملية من nativeLibraryDir،
        // فيجب استخراج jniLibs فعلياً عند التثبيت (أندرويد 10+ يمنع التنفيذ
        // من مجلد البيانات). انظر docs/NATIVE.md.
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        resources.excludes += "/META-INF/versions/**"
        resources.excludes += "/META-INF/*.SF"
        resources.excludes += "/META-INF/*.DSA"
        resources.excludes += "/META-INF/*.RSA"
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.10.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")


    // وضع TLS/SSH: hev-socks5-tunnel (MIT) من app/libs — انظر docs/NATIVE.md
    implementation(files("libs/hev-socks5-tunnel-2.21.0.aar"))
    // وضع VMess/VLESS: نواة Xray عبر libXray (MIT) + Xray-core (MPL-2.0) — انظر docs/NATIVE.md
    implementation(files("libs/libXray-26.11.9.aar"))
    // JSch fork mwiede مثبّت الإصدار (Revised BSD/ISC)
    implementation("com.github.mwiede:jsch:2.28.9")
    // Bouncy Castle لخوارزميات Ed25519/chacha على أندرويد قديم (MIT-style)
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")

    // QR: ZXing (Apache-2.0) فك/توليد + CameraX (Apache-2.0) لمسح الكاميرا
    implementation("com.google.zxing:core:3.5.4")
    val cameraxVersion = "1.5.3"
    implementation("androidx.camera:camera-core:$cameraxVersion")
    implementation("androidx.camera:camera-camera2:$cameraxVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraxVersion")
    implementation("androidx.camera:camera-view:$cameraxVersion")

    // Shizuku اختياري (MIT): Private DNS نظامي وAlways-on/Kill Switch
    // وSSID دون موقع وإعفاء بطارية؛ التطبيق يعمل كاملاً بدونه — انظر NOTICES
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
}
