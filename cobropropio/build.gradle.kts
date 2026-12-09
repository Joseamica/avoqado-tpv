// SDK propio de cobro (fase 2): la PAX habla directo con Blumon. :app depende de él (hito 1 v4), inerte sin la bandera del SERVIDOR.
plugins {
    id("com.android.library")
    alias(libs.plugins.kotlin.android)
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.avoqado.cobropropio"
    compileSdk = 36
    defaultConfig {
        minSdk = 27
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Task 0 (DP8): los simuladores, las lecturas de prueba y la fábrica de pruebas los comparten estas pruebas y las de :app.
    testFixtures { enable = true }
    // Task 1: MigrationTestHelper (LibretaV1aV2Test) lee los esquemas exportados como assets; bajo Robolectric sólo llegan si AGP
    // fusiona los assets de las pruebas.
    sourceSets { getByName("test").assets.srcDir("$projectDir/schemas") }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

// Fase 3, bloque 1: la superficie pública es una lista cerrada (GuardasTest); cada declaración pública lleva `public` escrito.
kotlin { explicitApi() }

// La libreta (Room) exporta su esquema: es el DDL canónico para cualquier migración futura.
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

// El recorrido real del sandbox (SesionSandboxTest) lee un archivo fuera de git: con él, las pruebas nunca salen de caché.
tasks.withType<Test>().configureEach {
    if (System.getenv("COBRO_PROPIO_SANDBOX_FILE") != null) {
        outputs.upToDateWhen { false }
        outputs.cacheIf { false }
    }
    // Las guardias (GuardasTest, SuperficieTest) leen estos archivos como TEXTO: quitar `explicitApi()` no cambia el bytecode,
    // y sin declararlos la prueba saldría verde del caché.
    inputs.file("build.gradle.kts").withPropertyName("guardasBuildScript").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/main/java").withPropertyName("guardasFuentes").withPathSensitivity(PathSensitivity.RELATIVE)
    // Ola final, 6ª parte: si una prueba truena, el log del CI dice por qué (el mensaje del assert y su pila completa).
    testLogging {
        events(org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED)
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

dependencies {
    compileOnly("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.13.1")
    implementation("androidx.room:room-runtime:2.7.0")
    implementation("androidx.room:room-ktx:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
    ksp("androidx.room:room-compiler:2.7.0")
    // v4: LibretaAlTerminarTest monta la libreta sobre una base AJENA (la de la app, en chico): Room la genera para las pruebas.
    kspTest("androidx.room:room-compiler:2.7.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation("app.cash.turbine:turbine:1.0.0")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.robolectric:robolectric:4.11.1")
    testImplementation("androidx.test:core:1.5.0")
    testImplementation("androidx.room:room-testing:2.7.0") // MigrationTestHelper (LibretaV1aV2Test)

    // DP8: lo que usan los testFixtures (ven los `internal` de main; nada de esto llega a producción).
    testFixturesApi("com.squareup.okhttp3:mockwebserver:4.12.0")
    testFixturesApi("com.squareup.okhttp3:okhttp:4.12.0")
    testFixturesImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testFixturesImplementation("com.google.code.gson:gson:2.13.1")
    testFixturesImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
    testFixturesImplementation("androidx.room:room-runtime:2.7.0")

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core) // sólo trae el AndroidJUnitRunner, con la versión de :app
    androidTestImplementation("com.squareup.okhttp3:okhttp:4.12.0")
    androidTestImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
}
