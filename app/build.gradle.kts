plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// GitHub Actions の実行番号を版の番号にする（Releases のタグは v＋versionName）
val buildNumber = (project.findProperty("buildNumber") as String?)?.toIntOrNull() ?: 1
// 前に手で番号を付けていたアプリだけ gradle.properties に書く（ふつうは書かない＝0 と 1）
val versionOffset = (project.findProperty("versionOffset") as String?)?.toIntOrNull() ?: 0
val versionMajor = (project.findProperty("versionMajor") as String?)?.toIntOrNull() ?: 1
val appVersionName = "$versionMajor.0.$buildNumber"
// build.yml がリリースのタグを作るのに使う
tasks.register("printVersionName") { doLast { println(appVersionName) } }

android {
    namespace = "app.interpreter"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.interpreter"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber + versionOffset
        versionName = appVersionName
    }

    // 鍵のファイルはリポジトリに入れない（GitHub の Secret から build.yml が作る）。
    // パスワードは鍵のファイルがなければ使えないので、ここに書いてよい（共通ルール 3）
    signingConfigs {
        create("release") {
            storeFile = file("release.keystore")
            storePassword = "interpreter"
            keyAlias = "interpreter"
            keyPassword = "interpreter"
        }
    }

    buildTypes {
        release {
            // 使っていない部品・画像などを削って小さくする
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        // 自分用のアプリなので、警告でビルドを止めない
        checkReleaseBuilds = false
        abortOnError = false
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
