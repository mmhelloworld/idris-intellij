package io.github.mmhelloworld.idrisintellij.debugger

import java.math.BigInteger

/**
 * The value model the interpreter computes over. The JVM backend erases
 * `Bool`, `Char` and enum-like types to JVM ints and `Integer` to
 * `BigInteger`, so a frame variable's JDI type does not determine its Idris
 * type; the operators below therefore coerce between integrals, booleans and
 * characters where one side's intent is known from a literal (e.g.
 * `flag == True`, `c == 'x'` both work on int-erased locals).
 *
 * `origin` carries the underlying JDI value (where one exists) so results
 * that pass through unchanged keep their identity — and their custom
 * renderers — in the Variables/Watches views.
 */
sealed interface IdrisDebugValue {
    data class IntNum(val value: Long, val origin: Any? = null) : IdrisDebugValue
    data class BigNum(val value: BigInteger, val origin: Any? = null) : IdrisDebugValue
    data class Dbl(val value: Double, val origin: Any? = null) : IdrisDebugValue
    data class Bool(val value: Boolean, val origin: Any? = null) : IdrisDebugValue
    data class Chr(val value: Char, val origin: Any? = null) : IdrisDebugValue
    data class Str(val value: String, val origin: Any? = null) : IdrisDebugValue

    /** An opaque debuggee value (constructor value, thunk, closure...). */
    data class Obj(val origin: Any?, val label: String) : IdrisDebugValue
}

class IdrisEvaluationException(message: String) : RuntimeException(message)

/** Variable resolution against the paused frame (or a test fake). */
fun interface IdrisFrameEnvironment {
    /** The variable's value, or null if no such variable is visible. */
    fun lookup(name: String): IdrisDebugValue?
}

class IdrisExpressionInterpreter(private val environment: IdrisFrameEnvironment) {

    fun evaluate(expr: IdrisExpr): IdrisDebugValue = when (expr) {
        is IdrisExpr.IntLit ->
            if (expr.value.bitLength() < Long.SIZE_BITS) IdrisDebugValue.IntNum(expr.value.toLong())
            else IdrisDebugValue.BigNum(expr.value)
        is IdrisExpr.DoubleLit -> IdrisDebugValue.Dbl(expr.value)
        is IdrisExpr.StringLit -> IdrisDebugValue.Str(expr.value)
        is IdrisExpr.CharLit -> IdrisDebugValue.Chr(expr.value)
        is IdrisExpr.BoolLit -> IdrisDebugValue.Bool(expr.value)
        is IdrisExpr.Var -> environment.lookup(expr.name)
            ?: throw IdrisEvaluationException("No variable '${expr.name}' is visible in the current frame")
        is IdrisExpr.Negate -> negate(evaluate(expr.operand))
        is IdrisExpr.Binary -> binary(expr)
        is IdrisExpr.Call -> call(expr)
    }

    private fun binary(expr: IdrisExpr.Binary): IdrisDebugValue {
        // && and || are lazy in their right operand, like the prelude's.
        when (expr.op) {
            IdrisBinaryOp.AND -> return IdrisDebugValue.Bool(
                asBool(evaluate(expr.left), "&&") && asBool(evaluate(expr.right), "&&"),
            )
            IdrisBinaryOp.OR -> return IdrisDebugValue.Bool(
                asBool(evaluate(expr.left), "||") || asBool(evaluate(expr.right), "||"),
            )
            else -> {}
        }
        val left = evaluate(expr.left)
        val right = evaluate(expr.right)
        return when (expr.op) {
            IdrisBinaryOp.ADD -> arithmetic(left, right, "+")
            IdrisBinaryOp.SUB -> arithmetic(left, right, "-")
            IdrisBinaryOp.MUL -> arithmetic(left, right, "*")
            IdrisBinaryOp.DIV -> divide(left, right)
            IdrisBinaryOp.APPEND -> append(left, right)
            IdrisBinaryOp.EQ -> IdrisDebugValue.Bool(compare(left, right, "==") == 0)
            IdrisBinaryOp.NEQ -> IdrisDebugValue.Bool(compare(left, right, "/=") != 0)
            IdrisBinaryOp.LT -> IdrisDebugValue.Bool(compare(left, right, "<") < 0)
            IdrisBinaryOp.LE -> IdrisDebugValue.Bool(compare(left, right, "<=") <= 0)
            IdrisBinaryOp.GT -> IdrisDebugValue.Bool(compare(left, right, ">") > 0)
            IdrisBinaryOp.GE -> IdrisDebugValue.Bool(compare(left, right, ">=") >= 0)
            IdrisBinaryOp.AND, IdrisBinaryOp.OR -> error("handled above")
        }
    }

    private fun call(expr: IdrisExpr.Call): IdrisDebugValue {
        val args = expr.arguments.map(::evaluate)
        return when (expr.function) {
            IdrisBuiltin.NOT -> IdrisDebugValue.Bool(!asBool(args[0], "not"))
            IdrisBuiltin.ABS -> when (val v = args[0]) {
                is IdrisDebugValue.IntNum -> IdrisDebugValue.IntNum(Math.abs(v.value))
                is IdrisDebugValue.BigNum -> IdrisDebugValue.BigNum(v.value.abs())
                is IdrisDebugValue.Dbl -> IdrisDebugValue.Dbl(Math.abs(v.value))
                else -> throw notNumeric(v, "abs")
            }
            IdrisBuiltin.MIN -> if (compare(args[0], args[1], "min") <= 0) args[0] else args[1]
            IdrisBuiltin.MAX -> if (compare(args[0], args[1], "max") >= 0) args[0] else args[1]
            // Int div/mod on the JVM backend are plain truncated Java
            // division (IdrisMath), so match that.
            IdrisBuiltin.DIV -> integralOp(args[0], args[1], "div", { a, b -> a / b }, BigInteger::divide)
            IdrisBuiltin.MOD -> integralOp(args[0], args[1], "mod", { a, b -> a % b }, BigInteger::mod)
        }
    }

    private fun negate(value: IdrisDebugValue): IdrisDebugValue = when (value) {
        is IdrisDebugValue.IntNum -> IdrisDebugValue.IntNum(-value.value)
        is IdrisDebugValue.BigNum -> IdrisDebugValue.BigNum(value.value.negate())
        is IdrisDebugValue.Dbl -> IdrisDebugValue.Dbl(-value.value)
        else -> throw notNumeric(value, "-")
    }

    private fun arithmetic(left: IdrisDebugValue, right: IdrisDebugValue, op: String): IdrisDebugValue {
        if (left is IdrisDebugValue.Dbl || right is IdrisDebugValue.Dbl) {
            val l = toDouble(left, op)
            val r = toDouble(right, op)
            return IdrisDebugValue.Dbl(
                when (op) {
                    "+" -> l + r
                    "-" -> l - r
                    else -> l * r
                },
            )
        }
        if (left is IdrisDebugValue.BigNum || right is IdrisDebugValue.BigNum) {
            val l = toBig(left, op)
            val r = toBig(right, op)
            return IdrisDebugValue.BigNum(
                when (op) {
                    "+" -> l.add(r)
                    "-" -> l.subtract(r)
                    else -> l.multiply(r)
                },
            )
        }
        val l = toLong(left, op)
        val r = toLong(right, op)
        return IdrisDebugValue.IntNum(
            when (op) {
                "+" -> l + r
                "-" -> l - r
                else -> l * r
            },
        )
    }

    private fun divide(left: IdrisDebugValue, right: IdrisDebugValue): IdrisDebugValue {
        if (left is IdrisDebugValue.Dbl || right is IdrisDebugValue.Dbl) {
            return IdrisDebugValue.Dbl(toDouble(left, "/") / toDouble(right, "/"))
        }
        return integralOp(left, right, "/", { a, b -> a / b }, BigInteger::divide)
    }

    private fun integralOp(
        left: IdrisDebugValue,
        right: IdrisDebugValue,
        op: String,
        longOp: (Long, Long) -> Long,
        bigOp: (BigInteger, BigInteger) -> BigInteger,
    ): IdrisDebugValue {
        if (left is IdrisDebugValue.Dbl || right is IdrisDebugValue.Dbl) throw notNumeric(left, op)
        if (isZero(right)) throw IdrisEvaluationException("Division by zero")
        if (left is IdrisDebugValue.BigNum || right is IdrisDebugValue.BigNum) {
            return IdrisDebugValue.BigNum(bigOp(toBig(left, op), toBig(right, op)))
        }
        return IdrisDebugValue.IntNum(longOp(toLong(left, op), toLong(right, op)))
    }

    private fun isZero(value: IdrisDebugValue): Boolean = when (value) {
        is IdrisDebugValue.IntNum -> value.value == 0L
        is IdrisDebugValue.BigNum -> value.value.signum() == 0
        else -> false
    }

    private fun append(left: IdrisDebugValue, right: IdrisDebugValue): IdrisDebugValue {
        if (left is IdrisDebugValue.Str && right is IdrisDebugValue.Str) {
            return IdrisDebugValue.Str(left.value + right.value)
        }
        throw IdrisEvaluationException(
            "'++' needs two Strings here, got ${describe(left)} and ${describe(right)}",
        )
    }

    /** Total order over comparable value pairs; throws for incomparable ones. */
    private fun compare(left: IdrisDebugValue, right: IdrisDebugValue, op: String): Int {
        if (left is IdrisDebugValue.Str && right is IdrisDebugValue.Str) {
            return left.value.compareTo(right.value)
        }
        if (left is IdrisDebugValue.Bool || right is IdrisDebugValue.Bool) {
            return asBool(left, op).compareTo(asBool(right, op))
        }
        if (left is IdrisDebugValue.Dbl || right is IdrisDebugValue.Dbl) {
            return toDouble(left, op).compareTo(toDouble(right, op))
        }
        if (left is IdrisDebugValue.BigNum || right is IdrisDebugValue.BigNum) {
            return toBig(left, op).compareTo(toBig(right, op))
        }
        if (left is IdrisDebugValue.Chr && right is IdrisDebugValue.Chr) {
            return left.value.compareTo(right.value)
        }
        return toLong(left, op).compareTo(toLong(right, op))
    }

    private fun toDouble(value: IdrisDebugValue, op: String): Double = when (value) {
        is IdrisDebugValue.Dbl -> value.value
        is IdrisDebugValue.IntNum -> value.value.toDouble()
        is IdrisDebugValue.BigNum -> value.value.toDouble()
        else -> throw notNumeric(value, op)
    }

    private fun toBig(value: IdrisDebugValue, op: String): BigInteger = when (value) {
        is IdrisDebugValue.BigNum -> value.value
        is IdrisDebugValue.IntNum -> BigInteger.valueOf(value.value)
        else -> throw notNumeric(value, op)
    }

    /** Chars participate as code points: Bool/Char/Int all erase to JVM int. */
    private fun toLong(value: IdrisDebugValue, op: String): Long = when (value) {
        is IdrisDebugValue.IntNum -> value.value
        is IdrisDebugValue.Chr -> value.value.code.toLong()
        else -> throw notNumeric(value, op)
    }

    private fun asBool(value: IdrisDebugValue, op: String): Boolean = when (value) {
        is IdrisDebugValue.Bool -> value.value
        // Bool erases to int 0/1; anything else is a genuine Int, not a Bool.
        is IdrisDebugValue.IntNum -> when (value.value) {
            0L -> false
            1L -> true
            else -> throw IdrisEvaluationException("'$op' needs a Bool, got Int ${value.value}")
        }
        else -> throw IdrisEvaluationException("'$op' needs a Bool, got ${describe(value)}")
    }

    private fun notNumeric(value: IdrisDebugValue, op: String): IdrisEvaluationException =
        IdrisEvaluationException("'$op' needs numbers, got ${describe(value)}")

    private fun describe(value: IdrisDebugValue): String = when (value) {
        is IdrisDebugValue.IntNum -> "Int ${value.value}"
        is IdrisDebugValue.BigNum -> "Integer ${value.value}"
        is IdrisDebugValue.Dbl -> "Double ${value.value}"
        is IdrisDebugValue.Bool -> "Bool ${value.value}"
        is IdrisDebugValue.Chr -> "Char '${value.value}'"
        is IdrisDebugValue.Str -> "String \"${value.value}\""
        is IdrisDebugValue.Obj -> value.label
    }
}
