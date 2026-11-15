package io.github.mmhelloworld.idrisintellij.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class IdrisJvmImportsTest {

    private val ipkg = """
        package demo

        sourcedir = "src"
        main = Main
        executable = demo
    """.trimIndent() + "\n"

    @Test
    fun `absent field reads as no classes`() {
        assertEquals(emptyList<String>(), IdrisJvmImports.classes(ipkg))
    }

    @Test
    fun `adds the field when missing`() {
        val updated = IdrisJvmImports.withClass(ipkg, "java/util/ArrayList")
        assertEquals(listOf("java/util/ArrayList"), IdrisJvmImports.classes(updated))
        assertEquals(true, updated.startsWith(ipkg))
        assertEquals(true, updated.endsWith("jvmimports = \"java/util/ArrayList\"\n"))
    }

    @Test
    fun `appends to an existing field and keeps the rest intact`() {
        val content = ipkg + "jvmimports = \"java/util/ArrayList, java/util/HashMap\"\n\n-- trailing comment\n"
        val updated = IdrisJvmImports.withClass(content, "org/apache/commons/lang3/StringUtils")
        assertEquals(
            listOf("java/util/ArrayList", "java/util/HashMap", "org/apache/commons/lang3/StringUtils"),
            IdrisJvmImports.classes(updated),
        )
        assertEquals(content.replace("HashMap\"", "HashMap, org/apache/commons/lang3/StringUtils\""), updated)
    }

    @Test
    fun `is idempotent for a listed class`() {
        val content = ipkg + "jvmimports = \"java/util/ArrayList\"\n"
        assertEquals(content, IdrisJvmImports.withClass(content, "java/util/ArrayList"))
    }

    @Test
    fun `tolerates an empty field`() {
        val content = ipkg + "jvmimports = \"\"\n"
        assertEquals(ipkg + "jvmimports = \"java/util/HashMap\"\n", IdrisJvmImports.withClass(content, "java/util/HashMap"))
    }
}
