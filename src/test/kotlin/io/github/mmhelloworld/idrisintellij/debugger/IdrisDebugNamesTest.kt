package io.github.mmhelloworld.idrisintellij.debugger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdrisDebugNamesTest {

    @Test
    fun `module header wins over file name`() {
        assertEquals(
            listOf("Data", "Helper"),
            IdrisDebugNames.moduleSegments("module Data.Helper\n\ntriple : Int -> Int\n", "Helper"),
        )
    }

    @Test
    fun `literate bird-track module header is recognized`() {
        assertEquals(
            listOf("Lit"),
            IdrisDebugNames.moduleSegments("prose\n\n> module Lit\n> main : IO ()\n", "Lit"),
        )
    }

    @Test
    fun `file base name is the fallback when no header`() {
        assertEquals(listOf("Main"), IdrisDebugNames.moduleSegments("main : IO ()\nmain = pure ()\n", "Main"))
    }

    @Test
    fun `a later mention of the word module does not confuse the scan`() {
        assertEquals(
            listOf("A", "B"),
            IdrisDebugNames.moduleSegments("module A.B\n-- import module notes\n", "B"),
        )
    }

    @Test
    fun `multi-segment modules mangle every segment with M_`() {
        assertEquals("M_Data.M_Helper", IdrisDebugNames.mangledClassName(listOf("Data", "Helper")))
        assertNull(IdrisDebugNames.mangledClassName(listOf("Main")))
    }

    // Observed with idris-jvm 0.8.x: module Data.Helper -> M_Data.M_Helper
    // (SourceFile Helper.idr); module Main2 in program `prog` -> prog.Main2
    // plus the synthetic entry class M_prog.M_Main.

    @Test
    fun `loaded classes are matched for multi-segment modules including constructors`() {
        val segments = listOf("Data", "Helper")
        assertTrue(IdrisDebugNames.classMatchesModule("M_Data.M_Helper", segments))
        assertTrue(IdrisDebugNames.classMatchesModule("M_Data.M_Helper.Node", segments))
        assertFalse(IdrisDebugNames.classMatchesModule("M_Data.M_Helpers", segments))
        assertFalse(IdrisDebugNames.classMatchesModule("M_Prelude.M_Types", segments))
    }

    @Test
    fun `loaded classes are matched for single-segment modules under the program package`() {
        val segments = listOf("Main2")
        assertTrue(IdrisDebugNames.classMatchesModule("prog.Main2", segments))
        assertTrue(IdrisDebugNames.classMatchesModule("prog.Main2.Con", segments))
        assertFalse(IdrisDebugNames.classMatchesModule("prog.PrimIO", segments))
        assertFalse(IdrisDebugNames.classMatchesModule("prog.JvmMain", segments))
    }

    @Test
    fun `the synthetic entry class belongs to the Main module`() {
        assertTrue(IdrisDebugNames.classMatchesModule("M_main.M_Main", listOf("Main")))
        assertTrue(IdrisDebugNames.classMatchesModule("main.Main", listOf("Main")))
        assertFalse(IdrisDebugNames.classMatchesModule("M_prog.M_Main", listOf("Main2")))
    }

    @Test
    fun `prepare patterns cover the module class and nested constructor classes`() {
        assertEquals(
            listOf("M_Data.M_Helper", "M_Data.M_Helper.*"),
            IdrisDebugNames.classPreparePatterns(listOf("Data", "Helper")),
        )
        assertEquals(
            listOf("*.Main", "*.M_Main"),
            IdrisDebugNames.classPreparePatterns(listOf("Main")),
        )
    }

    // Method names below are real ones from javap/jdb output of compiled samples.

    @Test
    fun `frame names peel codegen wrappers down to the Idris function`() {
        assertEquals("main", IdrisDebugNames.functionDisplayName("lambda\$main$1"))
        assertEquals("main", IdrisDebugNames.functionDisplayName("extr\$main$2"))
        assertEquals("unsafeCreateWorld", IdrisDebugNames.functionDisplayName("unsafeCreateWorld\$sp0"))
        assertEquals("jvm\$idrisMain", IdrisDebugNames.functionDisplayName("lambda\$jvm\$idrisMain$0"))
        assertEquals("describe", IdrisDebugNames.functionDisplayName("describe"))
    }

    @Test
    fun `frame names undo operator escaping`() {
        assertEquals("+", IdrisDebugNames.functionDisplayName("\$add"))
        assertEquals("::", IdrisDebugNames.functionDisplayName("\$col\$col"))
        assertEquals(">>=", IdrisDebugNames.functionDisplayName("\$gt\$gt\$eq"))
    }

    @Test
    fun `constructor display names drop spec suffixes and demangle operators`() {
        assertEquals("Circle", IdrisDebugNames.constructorDisplayName("M_Shapes.Circle\$D"))
        assertEquals("Rectangle", IdrisDebugNames.constructorDisplayName("M_Shapes.Rectangle"))
        assertEquals("::", IdrisDebugNames.constructorDisplayName("M_Prelude.M_Types.\$col\$col"))
        assertEquals("PrefixMinus", IdrisDebugNames.constructorDisplayName("M_Prelude.M_Show.PrefixMinus"))
    }

    @Test
    fun `module display names drop the mangling prefix`() {
        assertEquals("Data.Helper", IdrisDebugNames.moduleDisplayName("M_Data.M_Helper"))
        assertEquals("main.Main", IdrisDebugNames.moduleDisplayName("main.Main"))
    }

    @Test
    fun `source directory hint demangles package segments`() {
        assertEquals(listOf("Data"), IdrisDebugNames.sourceDirectoryHint("M_Data.M_Helper"))
        assertEquals(listOf("Data", "Helper"), IdrisDebugNames.sourceDirectoryHint("M_Data.M_Helper.Node"))
        assertEquals(listOf("prog"), IdrisDebugNames.sourceDirectoryHint("prog.Main2"))
    }
}
