// Pure Kotlin/JVM: no Android dependencies, so all analysis runs in plain unit tests.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("junit:junit:4.13.2")
}

// Desktop runner for form recipes (tools/agent/recipe_tool.py):
//   ./gradlew -q :analysis:formRecipe --args="RECIPE.form.json CLIP.pose.json [CLIP.json]"
tasks.register<JavaExec>("formRecipe") {
    group = "motcap"
    description = "Run a form recipe on a clip's pose and print the form results as JSON"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("com.motcap.analysis.FormRecipeCliKt")
}
