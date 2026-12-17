plugins {
    java
    id("org.springframework.boot") version "4.0.5"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.workdone"
version = "0.0.1-SNAPSHOT"
description = "AI Recruitment Assistant Backend"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

configurations {
    compileOnly {
        extendsFrom(configurations.annotationProcessor.get())
    }
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.ai:spring-ai-bom:2.0.0-M4")
    }
}

dependencies {
    // === AI & WEKTORY ===
    implementation("org.springframework.ai:spring-ai-starter-model-openai")
    implementation("org.springframework.ai:spring-ai-starter-model-google-genai")
    implementation("org.apache.httpcomponents.client5:httpclient5")
    implementation("com.cohere:cohere-java:1.10.1")
    implementation("org.springframework.ai:spring-ai-starter-vector-store-pgvector")
    implementation("org.apache.pdfbox:pdfbox:3.0.5")
    implementation("org.springframework.boot:spring-boot-starter-jdbc")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jsr310")

    // === BAZA DANYCH ===
    implementation("org.postgresql:postgresql")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-database-postgresql")

    // === WEB & CORE ===
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jdbc")

    // === RSS PARSING ===
    implementation("com.rometools:rome:2.1.0")
    implementation("org.jsoup:jsoup:1.22.1")

    // === SECURITY (Discord Interactions) ===
    implementation("org.bouncycastle:bcprov-jdk18on:1.81.1")

    // === NARZĘDZIA (OpenAPI / Swagger) ===
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.0.2")

    // === LOMBOK & MAPSTRUCT ===
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok-mapstruct-binding:0.2.0")
    implementation("org.mapstruct:mapstruct:1.6.3")
    annotationProcessor("org.mapstruct:mapstruct-processor:1.6.3")

    // === TESTY ===
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    developmentOnly("com.h2database:h2")
    testRuntimeOnly("com.h2database:h2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

fun Test.isolateRuntime() {
    // A developer's runtime configuration must not select real endpoints or databases in tests.
    val runtimePrefixes = listOf("SPRING_", "WORKDONE_", "DB_", "DISCORD_", "JOOBLE_",
        "OPENAI_", "GEMINI_", "GROQ_", "OPENROUTER_", "COHERE_")
    setEnvironment(environment.filterKeys { name -> runtimePrefixes.none { name.startsWith(it, ignoreCase = true) } })
}

tasks.test {
    useJUnitPlatform { excludeTags("live", "ai-postgres", "notification-postgres", "gmail-postgres") }
    isolateRuntime()
}

tasks.register<Test>("liveTest") {
    description = "Runs opt-in live job-provider checks"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("live") }
    shouldRunAfter(tasks.test)
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    archiveFileName.set("workdone-backend.jar")
}

springBoot {
    buildInfo()
}

tasks.register<Jar>("postgresFixtures") {
    description = "Packages the isolated PostgreSQL integration probe"
    from(sourceSets.test.get().output)
    include("com/workdone/backend/joboffer/storage/PostgresOfferProbe*.class")
    include("com/workdone/backend/joboffer/storage/PostgresEmailAlertProbe*.class")
    include("com/workdone/backend/joboffer/orchestration/PostgresMatchingProbe*.class")
    include("com/workdone/backend/joboffer/ingestion/employer/PostgresEmployerProbe*.class")
    include("com/workdone/backend/configuration/PostgresConfigurationProbe*.class")
    include("com/workdone/backend/profile/storage/PostgresCandidateProbe*.class")
    archiveFileName.set("workdone-postgres-fixtures.jar")
}

tasks.register<JavaExec>("semanticHashBenchmark") {
    description = "Calculates local-v1 cosine scores for the synthetic semantic corpus"
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.workdone.backend.joboffer.matching.semantic.SemanticHashBenchmark"
    args(layout.buildDirectory.file("reports/semantic-hash-v1.json").get().asFile)
}

tasks.register<JavaExec>("offlineMatchingEvaluation") {
    description = "Evaluates offline recommendation quality on labeled matching fixtures"
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.workdone.backend.joboffer.matching.OfflineMatchingEvaluation"
    args(layout.buildDirectory.file("reports/matching-quality-v1.json").get().asFile)
    args(layout.buildDirectory.file("reports/opportunity-coverage-v1.json").get().asFile)
}

tasks.register<JavaExec>("offlineRealMatchingEvaluation") {
    description = "Evaluates approved private observations against an approved local candidate context"
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.workdone.backend.joboffer.matching.OfflineRealMatchingEvaluation"
}

tasks.register<JavaExec>("validateIndependentInputs") {
    description = "Checks private validation inputs without evaluating offers"
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.workdone.backend.joboffer.matching.ValidateIndependentInputs"
}

tasks.register<Test>("aiBudgetPostgresTest") {
    description = "Checks AI reservations, cache and administration against a disposable local PostgreSQL with pgvector"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("ai-postgres") }
    isolateRuntime()
    outputs.upToDateWhen { false }
}

tasks.register<Test>("notificationPostgresTest") {
    description = "Checks the notification outbox against the local PostgreSQL fixture"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("notification-postgres") }
    isolateRuntime()
    outputs.upToDateWhen { false }
}

tasks.register<JavaExec>("gmailIndeedProbe") {
    description = "Runs an explicit private, read-only Gmail/Indeed diagnostic"
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.workdone.backend.joboffer.ingestion.email.GmailIndeedProbe"
}

mapOf(
    "gmailIndeedImport" to "indeed",
    "gmailLinkedInImport" to "linkedin",
    "gmailNoFluffJobsImport" to "nofluffjobs",
    "gmailJustJoinItImport" to "justjoinit",
).forEach { (taskName, portal) ->
    tasks.register<JavaExec>(taskName) {
        description = "Manually imports bounded Gmail alerts from $portal into the isolated local V25 database"
        group = "verification"
        classpath = sourceSets.test.get().runtimeClasspath
        mainClass = "com.workdone.backend.joboffer.ingestion.email.GmailAlertImport"
        args(portal)
    }
}

tasks.register<JavaExec>("gmailLeadPreview") {
    description = "Manually reviews incomplete leads in the isolated local Gmail database"
    group = "verification"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "com.workdone.backend.joboffer.matching.GmailLeadPreview"
}

tasks.register<Test>("gmailIndeedPostgresTest") {
    description = "Verifies Gmail imports and lead preview with synthetic data in disposable local PostgreSQL databases"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("gmail-postgres") }
    isolateRuntime()
    outputs.upToDateWhen { false }
}
