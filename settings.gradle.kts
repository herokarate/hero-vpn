// Hero VPN — إعدادات المستودعات.
//
// على شبكة عادية (GitHub Actions أو جهاز أي مطوّر) تُستخدم المستودعات
// الرسمية google() + mavenCentral() + gradlePluginPortal() مباشرة.
//
// الاستثناء الوحيد: بيئة البناء الخاصة بصاحب المشروع لا تستطيع الوصول
// إلى تلك المستودعات من عميل HTTP الخاص بـ Gradle، فتُستخدم نسخة محلية
// منها إن وُجدت على القرص. وجود متغير البيئة HERO_LOCAL_MAVEN مشيراً لمجلد موجود هو الشرط، فلا يتأثر أي
// بناء آخر بهذا الاستثناء. (يُحسب الشرط داخل كل كتلة لأن كتلة
// pluginManagement لا ترى متغيرات أعلى الملف.)
pluginManagement {
    repositories {
        val localMaven = System.getenv("HERO_LOCAL_MAVEN")?.let { java.io.File(it) }
        if (localMaven != null && localMaven.isDirectory) {
            maven { url = uri(localMaven) }
        } else {
            google()
            mavenCentral()
            gradlePluginPortal()
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        val localMaven = System.getenv("HERO_LOCAL_MAVEN")?.let { java.io.File(it) }
        if (localMaven != null && localMaven.isDirectory) {
            maven { url = uri(localMaven) }
        } else {
            google()
            mavenCentral()
        }
    }
}

rootProject.name = "HeroVPN"
include(":app")
