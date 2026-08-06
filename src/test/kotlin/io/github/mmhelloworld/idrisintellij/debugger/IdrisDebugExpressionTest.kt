package io.github.mmhelloworld.idrisintellij.debugger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class IdrisDebugExpressionParserTest {

    private fun parse(text: String): IdrisExpr = IdrisDebugExpressionParser.parse(text)

    @Test
    fun `literals`() {
        assertEquals(IdrisExpr.IntLit(BigInteger.valueOf(42)), parse("42"))
        assertEquals(IdrisExpr.IntLit(BigInteger.valueOf(255)), parse("0xFF"))
        assertEquals(IdrisExpr.IntLit(BigInteger.valueOf(5)), parse("0b101"))
        assertEquals(IdrisExpr.IntLit(BigInteger.valueOf(8)), parse("0o10"))
        assertEquals(IdrisExpr.IntLit(BigInteger.valueOf(1000)), parse("1_000"))
        assertEquals(IdrisExpr.DoubleLit(1.5), parse("1.5"))
        assertEquals(IdrisExpr.DoubleLit(2e3), parse("2e3"))
        assertEquals(IdrisExpr.DoubleLit(2.5e-3), parse("2.5e-3"))
        assertEquals(IdrisExpr.StringLit("hi"), parse("\"hi\""))
        assertEquals(IdrisExpr.CharLit('x'), parse("'x'"))
        assertEquals(IdrisExpr.BoolLit(true), parse("True"))
        assertEquals(IdrisExpr.BoolLit(false), parse("False"))
    }

    @Test
    fun `string and char escapes`() {
        assertEquals(IdrisExpr.StringLit("a\nb"), parse("\"a\\nb\""))
        assertEquals(IdrisExpr.StringLit("tab\there"), parse("\"tab\\there\""))
        assertEquals(IdrisExpr.StringLit("q\"q"), parse("\"q\\\"q\""))
        assertEquals(IdrisExpr.CharLit('\n'), parse("'\\n'"))
        assertEquals(IdrisExpr.CharLit('A'), parse("'\\65'"))
    }

    @Test
    fun `variables allow primes and underscores`() {
        assertEquals(IdrisExpr.Var("radius"), parse("radius"))
        assertEquals(IdrisExpr.Var("x'"), parse("x'"))
        assertEquals(IdrisExpr.Var("my_var2"), parse("my_var2"))
        // uniqueness-suffixed LVT names as pasted by "Add to Watches"
        assertEquals(IdrisExpr.Var("radius\$1"), parse("radius\$1"))
    }

    @Test
    fun `arithmetic precedence and associativity`() {
        // 1 + 2 * 3 == 1 + (2 * 3)
        assertEquals(
            IdrisExpr.Binary(
                IdrisBinaryOp.ADD,
                IdrisExpr.IntLit(BigInteger.ONE),
                IdrisExpr.Binary(
                    IdrisBinaryOp.MUL,
                    IdrisExpr.IntLit(BigInteger.TWO),
                    IdrisExpr.IntLit(BigInteger.valueOf(3)),
                ),
            ),
            parse("1 + 2 * 3"),
        )
        // 1 - 2 - 3 == (1 - 2) - 3, left associative
        assertEquals(
            IdrisExpr.Binary(
                IdrisBinaryOp.SUB,
                IdrisExpr.Binary(
                    IdrisBinaryOp.SUB,
                    IdrisExpr.IntLit(BigInteger.ONE),
                    IdrisExpr.IntLit(BigInteger.TWO),
                ),
                IdrisExpr.IntLit(BigInteger.valueOf(3)),
            ),
            parse("1 - 2 - 3"),
        )
    }

    @Test
    fun `boolean operators bind looser than comparisons`() {
        val expr = parse("x > 1 && y <= 2 || flag")
        assertEquals(
            IdrisExpr.Binary(
                IdrisBinaryOp.OR,
                IdrisExpr.Binary(
                    IdrisBinaryOp.AND,
                    IdrisExpr.Binary(IdrisBinaryOp.GT, IdrisExpr.Var("x"), IdrisExpr.IntLit(BigInteger.ONE)),
                    IdrisExpr.Binary(IdrisBinaryOp.LE, IdrisExpr.Var("y"), IdrisExpr.IntLit(BigInteger.TWO)),
                ),
                IdrisExpr.Var("flag"),
            ),
            expr,
        )
    }

    @Test
    fun `append binds looser than plus and tighter than comparison`() {
        val expr = parse("a ++ b == c")
        assertEquals(
            IdrisExpr.Binary(
                IdrisBinaryOp.EQ,
                IdrisExpr.Binary(IdrisBinaryOp.APPEND, IdrisExpr.Var("a"), IdrisExpr.Var("b")),
                IdrisExpr.Var("c"),
            ),
            expr,
        )
    }

    @Test
    fun `unary minus`() {
        assertEquals(IdrisExpr.Negate(IdrisExpr.Var("x")), parse("-x"))
        assertEquals(
            IdrisExpr.Binary(IdrisBinaryOp.SUB, IdrisExpr.Var("x"), IdrisExpr.IntLit(BigInteger.ONE)),
            parse("x - 1"),
        )
    }

    @Test
    fun `builtin application`() {
        assertEquals(IdrisExpr.Call(IdrisBuiltin.NOT, listOf(IdrisExpr.Var("flag"))), parse("not flag"))
        assertEquals(
            IdrisExpr.Call(IdrisBuiltin.MIN, listOf(IdrisExpr.Var("a"), IdrisExpr.Var("b"))),
            parse("min a b"),
        )
        // application binds tighter than operators: not a && b == (not a) && b
        assertEquals(
            IdrisExpr.Binary(
                IdrisBinaryOp.AND,
                IdrisExpr.Call(IdrisBuiltin.NOT, listOf(IdrisExpr.Var("a"))),
                IdrisExpr.Var("b"),
            ),
            parse("not a && b"),
        )
    }

    @Test
    fun `parenthesized expressions`() {
        assertEquals(
            IdrisExpr.Binary(
                IdrisBinaryOp.MUL,
                IdrisExpr.Binary(IdrisBinaryOp.ADD, IdrisExpr.Var("a"), IdrisExpr.Var("b")),
                IdrisExpr.IntLit(BigInteger.TWO),
            ),
            parse("(a + b) * 2"),
        )
    }

    @Test
    fun `friendly errors`() {
        assertParseError("area shape", "Calling 'area' is not supported")
        assertParseError("if x then y else z", "'if' expressions are not supported")
        assertParseError("shape.radius", "Record projection is not supported")
        assertParseError("x $ y", "not supported")
        assertParseError("min a", "'min' takes 2 arguments, got 1")
        assertParseError("(a + b", "Expected ')'")
        assertParseError("\"unterminated", "Unterminated string")
    }

    @Test
    fun `trailing garbage is rejected`() {
        assertThrows(IdrisExprParseException::class.java) { parse("1 2 3") }
        assertThrows(IdrisExprParseException::class.java) { parse("x )") }
    }

    private fun assertParseError(text: String, messagePart: String) {
        val error = assertThrows(IdrisExprParseException::class.java) { parse(text) }
        assertTrue(
            "expected message containing '$messagePart', got: ${error.message}",
            error.message.orEmpty().contains(messagePart),
        )
    }
}

class IdrisExpressionInterpreterTest {

    private val frame = mapOf<String, IdrisDebugValue>(
        "radius" to IdrisDebugValue.Dbl(2.0),
        "width" to IdrisDebugValue.Dbl(3.0),
        "count" to IdrisDebugValue.IntNum(7),
        "flag" to IdrisDebugValue.IntNum(1), // erased Bool True
        "off" to IdrisDebugValue.IntNum(0), // erased Bool False
        "letter" to IdrisDebugValue.IntNum('x'.code.toLong()), // erased Char
        "name" to IdrisDebugValue.Str("idris"),
        "big" to IdrisDebugValue.BigNum(BigInteger("123456789012345678901234567890")),
        "shape" to IdrisDebugValue.Obj("handle", "Circle"),
    )

    private fun eval(text: String): IdrisDebugValue =
        IdrisExpressionInterpreter { name -> frame[name] }
            .evaluate(IdrisDebugExpressionParser.parse(text))

    private fun assertBool(expected: Boolean, text: String) {
        assertEquals(IdrisDebugValue.Bool(expected), eval(text))
    }

    @Test
    fun `arithmetic with promotion`() {
        assertEquals(IdrisDebugValue.IntNum(21), eval("count * 3"))
        assertEquals(IdrisDebugValue.Dbl(4.0), eval("radius * radius"))
        assertEquals(IdrisDebugValue.Dbl(9.0), eval("count + radius"))
        assertEquals(
            IdrisDebugValue.BigNum(BigInteger("123456789012345678901234567897")),
            eval("big + count"),
        )
        assertEquals(IdrisDebugValue.IntNum(3), eval("count / 2"))
        assertEquals(IdrisDebugValue.Dbl(3.5), eval("count / 2.0"))
        assertEquals(IdrisDebugValue.IntNum(1), eval("mod count 2"))
        assertEquals(IdrisDebugValue.IntNum(3), eval("div count 2"))
        assertEquals(IdrisDebugValue.IntNum(-7), eval("-count"))
        assertEquals(IdrisDebugValue.IntNum(7), eval("abs (-7)"))
    }

    @Test
    fun `comparisons across numeric kinds`() {
        assertBool(true, "count == 7")
        assertBool(true, "count /= 8")
        assertBool(true, "radius < width")
        assertBool(true, "count > radius")
        assertBool(true, "big > count")
        assertBool(true, "count <= 7")
        assertBool(false, "count >= 8")
    }

    @Test
    fun `bools erased to ints compare against literals`() {
        assertBool(true, "flag == True")
        assertBool(true, "off == False")
        assertBool(false, "flag == False")
        assertBool(true, "flag && True")
        assertBool(true, "off || flag")
        assertBool(false, "not flag")
    }

    @Test
    fun `chars erased to ints compare against char literals`() {
        assertBool(true, "letter == 'x'")
        assertBool(false, "letter == 'y'")
        assertBool(true, "letter < 'z'")
    }

    @Test
    fun `strings compare and append`() {
        assertBool(true, "name == \"idris\"")
        assertBool(true, "name < \"java\"")
        assertEquals(IdrisDebugValue.Str("idris2"), eval("name ++ \"2\""))
        assertBool(true, "name ++ \"!\" == \"idris!\"")
    }

    @Test
    fun `short circuit does not evaluate the right operand`() {
        // 'missing' is not in the frame: only reachable if short-circuiting fails
        assertBool(false, "off == True && missing == 1")
        assertBool(true, "flag == True || missing == 1")
    }

    @Test
    fun `min max`() {
        assertEquals(IdrisDebugValue.Dbl(2.0), eval("min radius width"))
        assertEquals(IdrisDebugValue.Dbl(3.0), eval("max radius width"))
    }

    @Test
    fun `errors are idris flavored`() {
        assertEvalError("missing + 1", "No variable 'missing'")
        assertEvalError("count / 0", "Division by zero")
        assertEvalError("shape == 1", "needs numbers, got Circle")
        assertEvalError("name && flag", "needs a Bool, got String")
        assertEvalError("count && flag", "needs a Bool, got Int 7")
        assertEvalError("name ++ count", "'++' needs two Strings")
    }

    private fun assertEvalError(text: String, messagePart: String) {
        val error = assertThrows(IdrisEvaluationException::class.java) { eval(text) }
        assertTrue(
            "expected message containing '$messagePart', got: ${error.message}",
            error.message.orEmpty().contains(messagePart),
        )
    }
}
