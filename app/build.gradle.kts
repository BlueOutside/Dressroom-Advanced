plugins { id("com.android.application") }
val generatedLocaleResources = layout.buildDirectory.dir("generated/module-locales/res")
val generateModuleLocales by tasks.registering(Exec::class) {
    inputs.dir("src/main/res")
    inputs.file(rootProject.file("scripts/check-translations.py"))
    outputs.dir(generatedLocaleResources)
    commandLine("python", rootProject.file("scripts/check-translations.py"),
        "--write-locale-config", generatedLocaleResources.get().file("xml/module_locales.xml").asFile)
}
android {
    namespace = "dev.denver.dressroomadvanced"
    compileSdk = 36
    defaultConfig {
        applicationId = "dev.denver.dressroomadvanced"
        minSdk = 36
        targetSdk = 36
        versionCode = 30000999
        versionName = "3.0.0"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildTypes { release { isMinifyEnabled = false } }
    sourceSets.getByName("main").res.srcDir(generatedLocaleResources)
}
tasks.named("preBuild").configure { dependsOn(generateModuleLocales) }
dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")
    implementation("org.yaml:snakeyaml:2.7")
}
