plugins {
    java
    id("org.springframework.boot") version "4.1.2"
    id("io.spring.dependency-management") version "1.1.7"
    id("com.diffplug.spotless") version "8.12.0"
    id("info.solidsoft.pitest") version "1.19.0"
    id("org.pastalab.fray.gradle") version "0.9.3"
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("org.springframework.boot:spring-boot-starter-validation")

    runtimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("com.tngtech.archunit:archunit-junit5:1.5.1")
    testImplementation("net.jqwik:jqwik:1.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

spotless {
    java {
        targetExclude("src/main/java/**/generated/**")
        palantirJavaFormat()
        removeUnusedImports()
        forbidWildcardImports()
    }
}

pitest {
    pitestVersion.set("1.30.2")
    junit5PluginVersion.set("1.2.3")
    addJUnitPlatformLauncher.set(false)
    targetClasses.set(
        setOf(
            "com.example.overbooking.guarded.controller.RequestTraceFilter",
            "com.example.overbooking.guarded.domain.*",
            "com.example.overbooking.guarded.exception.*",
            "com.example.overbooking.guarded.logging.*",
            "com.example.overbooking.guarded.service.PriorityAdmissionQueue*",
        ),
    )
    targetTests.set(setOf("com.example.overbooking.guarded.*UnitTest"))
    threads.set(4)
    timeoutConstInMillis.set(1000)
    outputFormats.set(setOf("HTML", "XML"))
    timestampedReports.set(false)
    mutationThreshold.set(85)
}

tasks.withType<Test> {
    useJUnitPlatform()
}
