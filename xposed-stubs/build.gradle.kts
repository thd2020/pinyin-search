import java.util.Properties

plugins {
    `java-library`
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

fun resolveAndroidJar(): File {
    val localProps = rootProject.file("local.properties")
    val props = Properties()
    if (localProps.exists()) {
        localProps.inputStream().use { props.load(it) }
    }
    val sdkPath = props.getProperty("sdk.dir")
        ?: System.getenv("ANDROID_SDK_ROOT")
        ?: System.getenv("ANDROID_HOME")
        ?: error("Set sdk.dir in local.properties or ANDROID_SDK_ROOT / ANDROID_HOME")
    val platformsDir = File(sdkPath, "platforms")
    val jar = platformsDir.listFiles()
        ?.filter { it.isDirectory && it.name.startsWith("android-") }
        ?.sortedBy { it.name.removePrefix("android-").toIntOrNull() ?: 0 }
        ?.lastOrNull()
        ?.let { File(it, "android.jar") }
        ?: error("No android.jar found under $platformsDir")
    require(jar.isFile) { "Missing $jar" }
    return jar
}

dependencies {
    compileOnly(files(resolveAndroidJar()))
}
