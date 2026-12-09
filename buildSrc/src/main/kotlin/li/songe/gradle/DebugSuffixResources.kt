package li.songe.gradle

import org.gradle.api.Project
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import javax.xml.parsers.DocumentBuilderFactory

abstract class DebugSuffixResourcesValueSource :
    ValueSource<String, DebugSuffixResourcesValueSource.Parameters> {
    interface Parameters : ValueSourceParameters {
        val stringsFile: RegularFileProperty
    }

    override fun obtain(): String {
        val stringsFile = parameters.stringsFile.get().asFile
        val stringNodes = DocumentBuilderFactory
            .newInstance()
            .newDocumentBuilder()
            .parse(stringsFile)
            .documentElement
            .getElementsByTagName("string")

        return buildString {
            for (index in 0 until stringNodes.length) {
                val node = stringNodes.item(index)
                if (node.attributes.getNamedItem("debug_suffix") != null) {
                    val name = node.attributes.getNamedItem("name").nodeValue
                    append(name).append('\t').append(node.textContent).append('\n')
                }
            }
        }
    }
}

fun Project.readDebugSuffixResources(): List<Pair<String, String>> =
    providers.of(DebugSuffixResourcesValueSource::class.java) {
        parameters.stringsFile.set(layout.projectDirectory.file("src/main/res/values/strings.xml"))
    }.get()
        .lineSequence()
        .filter { it.isNotEmpty() }
        .map { line ->
            val tab = line.indexOf('\t')
            line.substring(0, tab) to "${line.substring(tab + 1)}-debug"
        }
        .toList()
