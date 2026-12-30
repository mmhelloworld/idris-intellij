package io.github.mmhelloworld.idrisintellij.navigation

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class IdrisClassImportsTest {

    private fun withImport(source: String, module: String): String {
        val text = IdrisClassImports.importText(source, module) ?: return source
        val offset = IdrisClassImports.insertionOffset(source)
        return source.substring(0, offset) + text + source.substring(offset)
    }

    @Test
    fun `module name capitalises the package and keeps the class`() {
        assertEquals("Java.Util.ArrayList", IdrisClassImports.moduleName("java/util/ArrayList"))
        assertEquals(
            "Org.Apache.Commons.Lang3.StringUtils",
            IdrisClassImports.moduleName("org/apache/commons/lang3/StringUtils"),
        )
    }

    @Test
    fun `nested and reserved class names follow the generator`() {
        assertEquals("Java.Util.Map_Entry", IdrisClassImports.moduleName("java/util/Map\$Entry"))
        assertEquals("Org.Objectweb.Asm.Type_", IdrisClassImports.moduleName("org/objectweb/asm/Type"))
    }

    @Test
    fun `a class the compiler cannot map back has no module name`() {
        assertNull(IdrisClassImports.moduleName("Toplevel"))
        assertNull(IdrisClassImports.moduleName("com/Example/Thing"))
        assertNull(IdrisClassImports.moduleName("com/example/thing"))
    }

    @Test
    fun `an import goes after the last import`() {
        val source = "module Main\n\nimport Data.List\nimport public Java.Util.HashMap\n\nmain : IO ()\n"
        assertEquals(
            "module Main\n\nimport Data.List\nimport public Java.Util.HashMap\nimport Java.Util.ArrayList\n\nmain : IO ()\n",
            withImport(source, "Java.Util.ArrayList"),
        )
    }

    @Test
    fun `an existing import is left alone`() {
        val source = "module Main\n\nimport public Java.Util.HashMap\n"
        assertNull(IdrisClassImports.importText(source, "Java.Util.HashMap"))
    }

    @Test
    fun `the first import follows the module line`() {
        assertEquals(
            "module Main\n\nimport Java.Util.ArrayList\n\nmain : IO ()\n",
            withImport("module Main\n\nmain : IO ()\n", "Java.Util.ArrayList"),
        )
        assertEquals("module Main\n\nimport Java.Util.ArrayList\n", withImport("module Main", "Java.Util.ArrayList"))
    }

    @Test
    fun `a file without a module line gets the import at the top`() {
        assertEquals(
            "import Java.Util.ArrayList\n\nmain : IO ()\n",
            withImport("main : IO ()\n", "Java.Util.ArrayList"),
        )
    }
}
