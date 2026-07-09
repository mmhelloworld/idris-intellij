package io.github.mmhelloworld.idrisintellij.ide

import com.intellij.openapi.diagnostic.Logger
import org.w3c.dom.Element
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Builds a [CompilerLaunch] for the compiler distribution the idris-maven-plugin
 * has cached for a Maven-built Idris project, so such projects work without
 * configuring an executable path.
 *
 * The Maven plugin derives the compiler version from the project's
 * `io.github.mmhelloworld:idris-jvm-runtime` dependency (overridable with the
 * `idris.compilerVersion` property) and unpacks the distribution under
 * `~/.idris-maven/compiler/<version>/`. This resolver re-derives the version by
 * reading the `pom.xml` files on the ipkg root's ancestor path (nearest first,
 * so child declarations override parent ones, matching Maven). It never
 * downloads anything — if the distribution is not cached yet (the project has
 * never been built), resolution fails and the caller falls back to PATH; a
 * `mvn compile` populates the cache.
 *
 * The compiler is started directly as `java -cp` over the distribution's
 * `idris2_app` directory and its jars, invoking `idris2.JvmMain` — the same
 * invocation the distribution's launcher script and the Maven plugin use —
 * rather than through the launcher script, because zip extraction does not
 * preserve the script's execute bit and a direct launch needs no shell at all.
 * The IDE's own JRE runs the compiler (as the Maven plugin does with Maven's),
 * and `IDRIS2_PREFIX` is pointed at the distribution's `env/`, where the Maven
 * plugin installs Idris package dependencies.
 */
object MavenCompilerResolver {

    private val LOG = Logger.getInstance(MavenCompilerResolver::class.java)
    private const val RUNTIME_ARTIFACT_ID = "idris-jvm-runtime"
    private const val VERSION_PROPERTY = "idris.compilerVersion"
    private const val MAX_PROPERTY_EXPANSIONS = 5

    fun defaultCompilerHome(): Path =
        Path.of(System.getProperty("user.home"), ".idris-maven", "compiler")

    /**
     * A launch of the cached compiler for the Maven project containing [root]
     * (an ipkg directory), or null when [root] is not part of a Maven build,
     * the compiler version cannot be derived, or the distribution is not
     * cached.
     */
    fun resolveFor(root: Path, compilerHome: Path = defaultCompilerHome()): CompilerLaunch? {
        val poms = ancestorPoms(root)
        if (poms.isEmpty()) return null
        val version = deriveCompilerVersion(poms) ?: return null
        val distribution = findDistributionRoot(compilerHome.resolve(version)) ?: run {
            LOG.info("idris-jvm $version derived from ${poms.first()} but no cached distribution under $compilerHome; build the project with Maven once")
            return null
        }
        val appDir = distribution.resolve("exec").resolve("idris2_app")
        if (!Files.isDirectory(appDir)) return null
        // The launcher script's own invocation, minus -Xms3g: preallocating 3g
        // is fine for a batch build but unfriendly for a long-lived IDE helper.
        val classpath = "$appDir${File.pathSeparator}$appDir${File.separator}*"
        return CompilerLaunch(
            command = listOf(javaExecutable(), "-Xss92m", "-Xmx3g", "-cp", classpath, "idris2.JvmMain"),
            environment = mapOf("IDRIS2_PREFIX" to distribution.resolve("env").toString()),
            appDir = appDir,
            displayName = "idris2-jvm $version at $distribution",
        )
    }

    /** The IDE's own JRE — always present, and known to be modern enough. */
    private fun javaExecutable(): String {
        val exe = if (System.getProperty("os.name").startsWith("Windows")) "java.exe" else "java"
        val candidate = Path.of(System.getProperty("java.home"), "bin", exe)
        return if (Files.isRegularFile(candidate)) candidate.toString() else "java"
    }

    /** pom.xml files on the ancestor path of [root], nearest first. */
    private fun ancestorPoms(root: Path): List<Path> =
        generateSequence(root.toAbsolutePath()) { it.parent }
            .map { it.resolve("pom.xml") }
            .filter { Files.isRegularFile(it) }
            .toList()

    /**
     * The compiler version, following the Maven plugin's own precedence: the
     * `idris.compilerVersion` property, else the version of the
     * `idris-jvm-runtime` dependency; `${...}` references are resolved against
     * the merged properties of all poms (nearest pom wins, as in Maven).
     */
    private fun deriveCompilerVersion(poms: List<Path>): String? {
        val properties = LinkedHashMap<String, String>()
        var dependencyVersion: String? = null
        for (pom in poms) {
            val document = parse(pom) ?: continue
            childElement(document, "properties")?.let { propertiesElement ->
                elementChildren(propertiesElement).forEach { property ->
                    properties.putIfAbsent(property.tagName, property.textContent.trim())
                }
            }
            if (dependencyVersion == null) {
                dependencyVersion = runtimeDependencyVersion(document)
            }
        }
        val version = properties[VERSION_PROPERTY] ?: dependencyVersion ?: return null
        return expandProperties(version, properties)
    }

    private fun runtimeDependencyVersion(project: Element): String? {
        val dependencies = project.getElementsByTagName("dependency")
        for (index in 0 until dependencies.length) {
            val dependency = dependencies.item(index) as? Element ?: continue
            if (childText(dependency, "artifactId") != RUNTIME_ARTIFACT_ID) continue
            return childText(dependency, "version") ?: continue
        }
        return null
    }

    private fun expandProperties(value: String, properties: Map<String, String>): String? {
        var current = value
        repeat(MAX_PROPERTY_EXPANSIONS) {
            if (!current.contains("\${")) return current.ifBlank { null }
            var unresolved = false
            current = Regex("""\$\{([^}]+)}""").replace(current) { match ->
                properties[match.groupValues[1]] ?: match.value.also { unresolved = true }
            }
            if (unresolved) return null
        }
        return if (current.contains("\${")) null else current.ifBlank { null }
    }

    /**
     * The unpacked distribution under [cacheDir]: itself, or its single
     * `idris2-*` child, whichever contains `exec/` — mirroring the Maven
     * plugin's findDistributionRoot.
     */
    private fun findDistributionRoot(cacheDir: Path): Path? {
        if (!Files.isDirectory(cacheDir)) return null
        if (Files.isDirectory(cacheDir.resolve("exec"))) return cacheDir
        return Files.newDirectoryStream(cacheDir).use { children ->
            children.firstOrNull { Files.isDirectory(it.resolve("exec")) }
        }
    }

    private fun parse(pom: Path): Element? = try {
        val factory = DocumentBuilderFactory.newInstance().apply {
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            isNamespaceAware = false
        }
        factory.newDocumentBuilder().parse(pom.toFile()).documentElement
    } catch (e: Exception) {
        LOG.debug("Failed to parse $pom", e)
        null
    }

    private fun childElement(parent: Element, name: String): Element? =
        elementChildren(parent).firstOrNull { it.tagName == name }

    private fun childText(parent: Element, name: String): String? =
        childElement(parent, name)?.textContent?.trim()?.ifBlank { null }

    private fun elementChildren(parent: Element): List<Element> {
        val children = parent.childNodes
        return (0 until children.length).mapNotNull { children.item(it) as? Element }
    }
}
