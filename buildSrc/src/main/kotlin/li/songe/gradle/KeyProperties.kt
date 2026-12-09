package li.songe.gradle

import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters

abstract class KeyPropertiesValueSource : ValueSource<String, KeyPropertiesValueSource.Parameters> {
    interface Parameters : ValueSourceParameters {
        val propertiesFile: RegularFileProperty
    }

    override fun obtain(): String {
        val file = parameters.propertiesFile.get().asFile
        return if (file.exists()) file.readText() else ""
    }
}

fun Project.keystoreProperties(): Map<String, String> =
    providers.of(KeyPropertiesValueSource::class.java) {
        parameters.propertiesFile.set(rootProject.layout.projectDirectory.file("key.properties"))
    }.get()
        .lineSequence()
        .mapNotNull { line ->
            line.substringBefore('#').split('=', limit = 2)
                .takeIf { it.size == 2 }
                ?.let { (k, v) -> k.trim() to v.trim() }
                ?.takeIf { (_, v) -> v.isNotEmpty() }
        }
        .toMap()
