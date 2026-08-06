package io.github.mmhelloworld.idrisintellij.debugger

import io.github.mmhelloworld.idrisintellij.debugger.IdrisFragmentSupport.TypedVariable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdrisFragmentSupportTest {

    @Test
    fun `referenced names skip literals and pick up identifiers`() {
        assertEquals(
            setOf("area", "shape", "radius"),
            IdrisFragmentSupport.referencedNames("area shape > radius * 2.0"),
        )
        assertEquals(
            setOf("name"),
            IdrisFragmentSupport.referencedNames("""name ++ "not an ident" ++ 'x'"""),
        )
        // qualifier segments are included; frame-variable intersection filters them
        assertEquals(
            setOf("Shapes", "area", "s"),
            IdrisFragmentSupport.referencedNames("Shapes.area s"),
        )
        assertEquals(setOf("x'"), IdrisFragmentSupport.referencedNames("x' + 1"))
    }

    @Test
    fun `jvm arg types follow the backend erasure`() {
        assertEquals("double", IdrisFragmentSupport.jvmArgType("Double"))
        assertEquals("int", IdrisFragmentSupport.jvmArgType("Int"))
        assertEquals("int", IdrisFragmentSupport.jvmArgType("Bool"))
        assertEquals("int", IdrisFragmentSupport.jvmArgType("Char"))
        assertEquals("long", IdrisFragmentSupport.jvmArgType("Bits64"))
        assertEquals("java/lang/String", IdrisFragmentSupport.jvmArgType("String"))
        assertEquals("java/math/BigInteger", IdrisFragmentSupport.jvmArgType("Integer"))
        assertEquals("java/math/BigInteger", IdrisFragmentSupport.jvmArgType("Nat"))
        assertEquals("java/lang/Object", IdrisFragmentSupport.jvmArgType("Shape"))
        assertEquals("java/lang/Object", IdrisFragmentSupport.jvmArgType("List Int"))
    }

    @Test
    fun `fragment source shape`() {
        val source = IdrisFragmentSupport.fragmentSource(
            "area shape > radius * radius",
            listOf("Shapes"),
            listOf(TypedVariable("radius", "Double"), TypedVariable("shape", "Shape")),
        )
        assertTrue(source.contains("module DebugFragment"))
        assertTrue(source.contains("import Shapes"))
        assertTrue(source.contains("import Java.Lang"))
        // typed application binds the variables at their source types
        assertTrue(
            source.contains(
                "(\\radius, shape => area shape > radius * radius) " +
                    "(the (Double) (believe_me debugArg0)) (the (Shape) (believe_me debugArg1))",
            ),
        )
        // both entries exported with explicit return types, all-Object signatures
        assertTrue(source.contains("jvm:public static debugEval"))
        assertTrue(source.contains("jvm:public static debugEvalObj"))
        assertTrue(source.contains(""""returnType": "boolean""""))
        assertTrue(source.contains(""""returnType": "java/lang/Object""""))
        assertTrue(source.contains(""""arguments": [ { "type": "double" }, { "type": "java/lang/Object" } ]"""))
        assertTrue(source.contains("debugEvalCondition : Object -> Object -> Object"))
        assertTrue(source.contains("%noinline"))
        assertTrue(source.contains("main = pure ()"))
    }

    @Test
    fun `zero-variable fragment keeps a dummy argument`() {
        val source = IdrisFragmentSupport.fragmentSource("1 + 1", emptyList(), emptyList())
        assertTrue(source.contains("debugEvalCondition : Object -> Object"))
        assertTrue(source.contains("debugEvalCondition debugArgUnused = believe_me (1 + 1)"))
        assertTrue(source.contains(""""arguments": [ { "type": "java/lang/Object" } ]"""))
    }

    @Test
    fun `ipkg source and depends parsing`() {
        assertEquals(
            "package debugfragment\nmodules = DebugFragment\nmain = DebugFragment\nexecutable = debugfragment\n",
            IdrisFragmentSupport.ipkgSource(emptyList()),
        )
        assertTrue(IdrisFragmentSupport.ipkgSource(listOf("contrib")).contains("depends = contrib\n"))
        assertEquals(
            listOf("contrib", "network"),
            IdrisFragmentSupport.parseDepends("package foo\ndepends = contrib, network >= 0.5\nmain = Main\n"),
        )
        assertEquals(emptyList<String>(), IdrisFragmentSupport.parseDepends("package foo\n"))
    }

    @Test
    fun `result type probe and bool detection`() {
        val variables = listOf(TypedVariable("radius", "Double"), TypedVariable("shape", "Shape"))
        assertEquals(
            ":t (\\radius : Double, shape : Shape => (area shape > radius))",
            IdrisFragmentSupport.resultTypeProbe("area shape > radius", variables),
        )
        assertEquals(":t (1 + 1)", IdrisFragmentSupport.resultTypeProbe("1 + 1", emptyList()))

        assertTrue(IdrisFragmentSupport.isBoolResult("\\radius, shape => ... : Double -> Shape -> Bool", 2))
        assertFalse(IdrisFragmentSupport.isBoolResult("\\radius, shape => ... : Double -> Shape -> Double", 2))
        // arrows inside parens don't count as parameter arrows
        assertTrue(IdrisFragmentSupport.isBoolResult("f : (Double -> Double) -> Bool", 1))
        assertFalse(IdrisFragmentSupport.isBoolResult("f : (Double -> Bool) -> Double", 1))
        // qualified Bool
        assertTrue(IdrisFragmentSupport.isBoolResult("x : Prelude.Basics.Bool", 0))
        // too few segments means the probe reply didn't match expectations
        assertFalse(IdrisFragmentSupport.isBoolResult("garbage", 2))
    }

    @Test
    fun `io results are detected for unsafePerformIO wrapping`() {
        assertEquals("unsafePerformIO (printLn x)", IdrisFragmentSupport.ioWrapped("printLn x"))

        assertTrue(IdrisFragmentSupport.isIoResult("putStrLn s : IO ()", 0))
        assertTrue(IdrisFragmentSupport.isIoResult("\\s : String => putStrLn s : String -> IO ()", 1))
        assertTrue(IdrisFragmentSupport.isIoResult("printLn x : HasIO io => io ()", 0))
        assertFalse(IdrisFragmentSupport.isIoResult("area shape : Double", 0))
        assertFalse(IdrisFragmentSupport.isIoResult("x : Bool", 0))
        // IO appearing only inside a parameter is not an IO result
        assertFalse(IdrisFragmentSupport.isIoResult("f : (IO ()) -> Double", 1))
        assertFalse(IdrisFragmentSupport.isIoResult("garbage", 2))
    }

    @Test
    fun `occurrence candidates prefer positions near the paused line`() {
        val text = """
            module Shapes

            area : Shape -> Double
            area (Circle radius) =
                let radiusSquared = radius * radius
                in pi * radiusSquared
        """.trimIndent()
        val candidates = IdrisFragmentSupport.occurrenceCandidates(text, "radius", 5)
        assertTrue(candidates.isNotEmpty())
        assertEquals(5, candidates.first().first)
        // word-boundary: 'radiusSquared' does not match 'radius'
        assertTrue(candidates.none { (line, col) -> line == 5 && col == 8 })
        assertEquals(emptyList<Pair<Int, Int>>(), IdrisFragmentSupport.occurrenceCandidates(text, "missing", 1))
    }

    @Test
    fun `injection policy by class kind`() {
        val inject = IdrisFragmentSupport.InjectionPolicy.INJECT
        val ifMissing = IdrisFragmentSupport.InjectionPolicy.IF_MISSING
        val skip = IdrisFragmentSupport.InjectionPolicy.SKIP

        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("DebugEval"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("DebugEvalObj"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("debugfragment.DebugFragment"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("debugfragment.Shapes"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("debugfragment.Fn\$I\$L"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("debugfragment.JvmMain"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("M_debugfragment.M_Main"))
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("M_Prelude.M_EqOrd"))
        // function-type interfaces under M_ packages are code, not identity
        assertEquals(inject, IdrisFragmentSupport.injectionPolicy("M_Shapes.Fn\$I\$L"))
        // runtime: identity must come from the debuggee
        assertEquals(skip, IdrisFragmentSupport.injectionPolicy("io.github.mmhelloworld.idrisjvm.runtime.IdrisObject"))
        // constructor classes: the debuggee's copy wins, but a variant the
        // program never instantiated must be defined with the fragment
        assertEquals(ifMissing, IdrisFragmentSupport.injectionPolicy("M_Shapes.Circle\$D"))
        assertEquals(ifMissing, IdrisFragmentSupport.injectionPolicy("M_Shapes.Rectangle\$D\$D"))
        assertEquals(ifMissing, IdrisFragmentSupport.injectionPolicy("M_Shapes.Shape\$F"))
        assertEquals(ifMissing, IdrisFragmentSupport.injectionPolicy("M_Prelude.M_Types.\$col\$col"))
    }
}
