import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.io.OutputStream

// The API client, generated from contracts/openapi.json at build time (never edit the output, never hand-write request or
// answer types). The generator is the OpenAPI Generator CLI, run as a plain Java program so its version is the latest one,
// not the Gradle plugin's. It reads OpenAPI 3.1 only in part, so a copy of the spec is smoothed first (see `smooth`); the
// contract itself is not touched.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

val generator: Configuration by configurations.creating

dependencies {
    generator(libs.openapi.generator.cli)
    api(libs.okhttp)
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
}

kotlin { jvmToolchain(21) }

val spec = rootProject.layout.projectDirectory.file("../../contracts/openapi.json")
val smoothed = layout.buildDirectory.file("openapi/openapi.json")
val generated = layout.buildDirectory.dir("generated/openapi")

// What the generator cannot read, taken out of the copy: `const`, empty `additionalProperties` (it makes a class extend
// HashMap), `propertyNames`, `default: {}`.
fun smooth(node: Any?): Any? = when (node) {
    is Map<*, *> -> {
        val out = linkedMapOf<String, Any?>()
        for ((k, v) in node) {
            val key = k as String
            if (key == "const" || key == "propertyNames") continue
            if (key == "additionalProperties" && (v == true || (v is Map<*, *> && v.isEmpty()))) continue
            if (key == "default" && v is Map<*, *> && v.isEmpty()) continue
            out[key] = smooth(v)
        }
        out
    }
    is List<*> -> node.map { smooth(it) }
    else -> node
}

// Files whose JSON is read by hand (arrays with a meaning per position): left as plain JSON objects.
val asJson = listOf("Analysis", "StemManifest", "SaveAnalysisRequest", "Arrangement", "SaveArrangementRequest")

val smoothSpec by tasks.registering {
    inputs.file(spec)
    outputs.file(smoothed)
    doLast {
        val parsed = JsonSlurper().parse(spec.asFile)
        val out = smoothed.get().asFile
        out.parentFile.mkdirs()
        out.writeText(JsonOutput.toJson(smooth(parsed)))
    }
}

val generateApi by tasks.registering(JavaExec::class) {
    group = "build"
    description = "Generates the Kotlin client from contracts/openapi.json"
    dependsOn(smoothSpec)
    inputs.file(smoothed)
    outputs.dir(generated)
    classpath = generator
    mainClass.set("org.openapitools.codegen.OpenAPIGenerator")
    args(
        "generate", "-g", "kotlin", "-i", smoothed.get().asFile.absolutePath, "-o", generated.get().asFile.absolutePath,
        "--library", "jvm-okhttp4",
        "--global-property", "apiTests=false,modelTests=false,apiDocs=false,modelDocs=false",
        "--additional-properties", "serializationLibrary=kotlinx_serialization,useCoroutines=true,packageName=dev.jssoriao.worshiphub.api",
        "--schema-mappings", asJson.joinToString(",") { "$it=kotlinx.serialization.json.JsonObject" },
        // JSON numbers as Double (not BigDecimal); a value of any shape as a JsonElement (kotlinx has no serializer for Any)
        "--type-mappings", "number=kotlin.Double,AnyType=JsonElement,object=JsonElement",
        "--import-mappings", "JsonElement=kotlinx.serialization.json.JsonElement",
    )
    standardOutput = OutputStream.nullOutputStream() // its log is long and only noise
    doFirst { generated.get().asFile.deleteRecursively() }
}

sourceSets.main { kotlin.srcDir(generated.map { it.dir("src/main/kotlin") }) }
tasks.named("compileKotlin") { dependsOn(generateApi) }
