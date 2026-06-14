plugins {
    java
}

group = project.property("group") as String
version = project.property("version") as String

val paperApiVersion = project.property("paperApiVersion") as String
val euryalusVersion = project.property("euryalusVersion") as String

repositories {
    mavenCentral()
    maven("https://repo.papermc.io/repository/maven-public/") {
        name = "papermc"
    }
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("org.jetbrains:annotations:26.0.1")

    // Provided at runtime by the Euryalus core plugin (depend: [Euryalus]).
    // The composite build substitutes this with the sibling ../euryalus project.
    // This is the ONLY dependency: the core supplies the connection pool AND the JDBC
    // driver, so EuryalusPex carries no database library of its own.
    compileOnly("gg.euryalus:euryalus:$euryalusVersion")
}

java {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.release.set(21)
    options.compilerArgs.add("-parameters")
}

tasks.named<ProcessResources>("processResources") {
    val props = mapOf(
        "version" to version,
        "apiVersion" to paperApiVersion.substringBefore("-").substringBeforeLast("."),
    )
    inputs.properties(props)
    filesMatching("plugin.yml") {
        expand(props)
    }
}

tasks.named<org.gradle.jvm.tasks.Jar>("jar") {
    archiveClassifier.set("")
}
