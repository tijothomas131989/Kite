// Licence report: lists every library that ships in the APK with the licence
// its Maven POM declares, and fails the build if one is forbidden.
// Rules: .claude/skills/licence-check/SKILL.md. Output: build/reports/licences.txt
//
// Run: ./gradlew :app:licenceReport

import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

val licenceConfiguration: String =
    (findProperty("licenceConfiguration") as String?) ?: "playReleaseRuntimeClasspath"

fun pomFile(group: String, name: String, version: String): File? = try {
    configurations.detachedConfiguration(dependencies.create("$group:$name:$version@pom"))
        .resolve().singleOrNull()
} catch (e: Exception) {
    null
}

fun Element.child(tag: String): Element? {
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n is Element && n.tagName == tag) return n
    }
    return null
}

fun Element.children(tag: String): List<Element> {
    val out = mutableListOf<Element>()
    val nodes = childNodes
    for (i in 0 until nodes.length) {
        val n = nodes.item(i)
        if (n is Element && n.tagName == tag) out += n
    }
    return out
}

// Returns the licence names, following <parent> POMs when a POM declares none.
fun licencesOf(pom: File, depth: Int = 0): List<String> {
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val root = factory.newDocumentBuilder().parse(pom).documentElement
    val names = root.child("licenses")?.children("license")
        ?.mapNotNull { it.child("name")?.textContent?.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
    if (names.isNotEmpty() || depth >= 5) return names
    val parent = root.child("parent") ?: return emptyList()
    val g = parent.child("groupId")?.textContent?.trim() ?: return emptyList()
    val a = parent.child("artifactId")?.textContent?.trim() ?: return emptyList()
    val v = parent.child("version")?.textContent?.trim() ?: return emptyList()
    val parentPom = pomFile(g, a, v) ?: return emptyList()
    return licencesOf(parentPom, depth + 1)
}

val allowed = Regex("Apache|\\bMIT\\b|\\bBSD\\b|\\bISC\\b|CC0|Public Domain", RegexOption.IGNORE_CASE)
val forbidden = Regex(
    "non.?commercial|\\bNC\\b|Affero|AGPL|(?<!Lesser )General Public License|\\bGPL",
    RegexOption.IGNORE_CASE,
)
val askOwner = Regex("Lesser|LGPL|Mozilla|\\bMPL\\b|Eclipse|\\bEPL\\b|CDDL", RegexOption.IGNORE_CASE)

fun verdict(names: List<String>): String {
    if (names.isEmpty()) return "CHECK"
    val ok = names.any { allowed.containsMatchIn(it) }
    val bad = names.any { forbidden.containsMatchIn(it) && !askOwner.containsMatchIn(it) }
    val ask = names.any { askOwner.containsMatchIn(it) }
    return when {
        ok && !bad && !ask -> "OK"
        ok -> "CHECK" // several licences listed: dual or combined, a person must read it
        bad -> "FORBIDDEN"
        ask -> "ASK"
        else -> "CHECK"
    }
}

tasks.register("licenceReport") {
    group = "verification"
    description = "Lists every shipped library with its POM licence. Fails on a forbidden licence."
    val outFile = layout.buildDirectory.file("reports/licences.txt")
    outputs.file(outFile)
    outputs.upToDateWhen { false }

    doLast {
        val ids = configurations.getByName(licenceConfiguration)
            .incoming.resolutionResult.allComponents
            .mapNotNull { it.id as? ModuleComponentIdentifier }
            .sortedBy { it.displayName }

        val rows = ids.map { id ->
            val pom = pomFile(id.group, id.module, id.version)
            val names = if (pom == null) emptyList() else licencesOf(pom)
            Triple(verdict(names), id.displayName, names.ifEmpty { listOf("no licence found in POM") })
        }

        val text = buildString {
            appendLine("Licence report for $licenceConfiguration (${rows.size} libraries)")
            appendLine("OK = allowed. ASK = owner must agree. CHECK = a person must read it. FORBIDDEN = build fails.")
            appendLine()
            rows.forEach { (v, coord, names) ->
                appendLine("${v.padEnd(10)} ${coord.padEnd(60)} ${names.joinToString(" / ")}")
            }
        }
        val file = outFile.get().asFile
        file.parentFile.mkdirs()
        file.writeText(text)
        println(text)

        val blocked = rows.filter { it.first == "FORBIDDEN" }
        if (blocked.isNotEmpty()) {
            throw GradleException("Forbidden licence: " + blocked.joinToString { it.second })
        }
        val review = rows.count { it.first == "ASK" || it.first == "CHECK" }
        if (review > 0) logger.warn("Licence report: $review libraries need a person to review them.")
    }
}
