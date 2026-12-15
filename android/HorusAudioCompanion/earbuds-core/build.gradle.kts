plugins {
    id("org.jetbrains.kotlin.jvm")
}

tasks.test {
    useJUnit()
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
