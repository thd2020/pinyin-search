plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

tasks.register<JavaExec>("runCoreTests") {
    group = "verification"
    description = "Runs the standalone PinyinMatcher unit test and latency benchmark suite."
    dependsOn("testClasses")
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("io.github.thd2020.pinyinsearch.core.PinyinMatcherTest")
    jvmArgs("-ea")
}

tasks.named("check") {
    dependsOn("runCoreTests")
}
