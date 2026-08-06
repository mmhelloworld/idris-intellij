package io.github.mmhelloworld.idrisintellij.debugger

import java.math.BigInteger

/**
 * The Idris expression subset the debugger can evaluate against a paused
 * frame: literals, frame variables, arithmetic/comparison/boolean operators
 * (at the prelude's fixities) and a few total prelude functions. Function
 * application beyond [IdrisBuiltin] would mean invoking compiled Idris code
 * with the right calling convention (thunks, dispatch), so it is rejected
 * with a targeted message instead of a generic parse error.
 */
sealed interface IdrisExpr {
    data class IntLit(val value: BigInteger) : IdrisExpr
    data class DoubleLit(val value: Double) : IdrisExpr
    data class StringLit(val value: String) : IdrisExpr
    data class CharLit(val value: Char) : IdrisExpr
    data class BoolLit(val value: Boolean) : IdrisExpr
    data class Var(val name: String) : IdrisExpr
    data class Negate(val operand: IdrisExpr) : IdrisExpr
    data class Binary(val op: IdrisBinaryOp, val left: IdrisExpr, val right: IdrisExpr) : IdrisExpr
    data class Call(val function: IdrisBuiltin, val arguments: List<IdrisExpr>) : IdrisExpr
}

enum class IdrisBinaryOp(val symbol: String) {
    ADD("+"), SUB("-"), MUL("*"), DIV("/"), APPEND("++"),
    EQ("=="), NEQ("/="), LT("<"), LE("<="), GT(">"), GE(">="),
    AND("&&"), OR("||"),
}

enum class IdrisBuiltin(val functionName: String, val arity: Int) {
    NOT("not", 1), ABS("abs", 1),
    MIN("min", 2), MAX("max", 2), DIV("div", 2), MOD("mod", 2),
    ;

    companion object {
        fun byName(name: String): IdrisBuiltin? = entries.find { it.functionName == name }
    }
}

class IdrisExprParseException(message: String, val offset: Int) : Exception(message)

/**
 * Hand-rolled recursive-descent parser. Deliberately independent of the
 * IntelliJ lexer/PSI so it is unit-testable and usable from debugger threads
 * without read actions.
 */
object IdrisDebugExpressionParser {

    fun parse(text: String): IdrisExpr {
        val parser = Parser(Lexer(text).lex())
        val expression = parser.expression()
        parser.expectEnd()
        return expression
    }

    private enum class TokenType { NUMBER, DOUBLE, STRING, CHAR, IDENT, OPERATOR, LPAREN, RPAREN, END }

    private val ATOM_START = setOf(
        TokenType.NUMBER, TokenType.DOUBLE, TokenType.STRING,
        TokenType.CHAR, TokenType.IDENT, TokenType.LPAREN,
    )

    private data class Token(val type: TokenType, val text: String, val offset: Int) {
        val isAtomStart: Boolean get() = type in ATOM_START
    }

    private val KEYWORDS = setOf(
        "if", "then", "else", "let", "in", "case", "of", "do", "where",
        "with", "rewrite", "record", "data", "interface", "implementation",
    )

    private const val OPERATOR_CHARS = "+-*/=<>&|.:$~^?@#%\\!"

    private class Lexer(private val text: String) {
        private var pos = 0

        fun lex(): List<Token> {
            val tokens = mutableListOf<Token>()
            while (true) {
                skipWhitespace()
                if (pos >= text.length) break
                tokens += nextToken()
            }
            tokens += Token(TokenType.END, "", text.length)
            return tokens
        }

        private fun skipWhitespace() {
            while (pos < text.length && text[pos].isWhitespace()) pos++
        }

        private fun nextToken(): Token {
            val start = pos
            val c = text[pos]
            return when {
                c.isDigit() -> number(start)
                c.isLetter() || c == '_' -> {
                    // '$' is not legal in Idris names but appears in the
                    // compiler's uniqueness-suffixed variable names
                    // (radius$1), which "Add to Watches" pastes verbatim.
                    while (pos < text.length &&
                        (text[pos].isLetterOrDigit() || text[pos] == '_' || text[pos] == '\'' || text[pos] == '$')
                    ) {
                        pos++
                    }
                    Token(TokenType.IDENT, text.substring(start, pos), start)
                }
                c == '"' -> Token(TokenType.STRING, stringBody('"'), start)
                c == '\'' -> Token(TokenType.CHAR, stringBody('\''), start)
                c == '(' -> { pos++; Token(TokenType.LPAREN, "(", start) }
                c == ')' -> { pos++; Token(TokenType.RPAREN, ")", start) }
                c in OPERATOR_CHARS -> {
                    while (pos < text.length && text[pos] in OPERATOR_CHARS) pos++
                    Token(TokenType.OPERATOR, text.substring(start, pos), start)
                }
                else -> throw IdrisExprParseException("Unexpected character '$c'", start)
            }
        }

        /** Consumes a quoted literal and returns its *unescaped* content. */
        private fun stringBody(quote: Char): String {
            pos++ // opening quote
            val builder = StringBuilder()
            while (true) {
                if (pos >= text.length) throw IdrisExprParseException("Unterminated ${if (quote == '"') "string" else "character"} literal", pos)
                when (val c = text[pos]) {
                    quote -> { pos++; return builder.toString() }
                    '\\' -> { pos++; builder.append(escape()) }
                    else -> { pos++; builder.append(c) }
                }
            }
        }

        private fun escape(): Char {
            if (pos >= text.length) throw IdrisExprParseException("Unterminated escape", pos)
            val c = text[pos]
            if (c.isDigit()) { // Idris decimal escape, e.g. '\65'
                val start = pos
                while (pos < text.length && text[pos].isDigit()) pos++
                return text.substring(start, pos).toInt().toChar()
            }
            pos++
            return when (c) {
                'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'
                '\\' -> '\\'; '\'' -> '\''; '"' -> '"'
                else -> throw IdrisExprParseException("Unsupported escape '\\$c'", pos - 1)
            }
        }

        private fun number(start: Int): Token {
            if (text[pos] == '0' && pos + 1 < text.length && text[pos + 1] in "xXbBoO") {
                pos += 2
                while (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] == '_')) pos++
                return Token(TokenType.NUMBER, text.substring(start, pos), start)
            }
            while (pos < text.length && (text[pos].isDigit() || text[pos] == '_')) pos++
            var isDouble = false
            if (pos + 1 < text.length && text[pos] == '.' && text[pos + 1].isDigit()) {
                isDouble = true
                pos++
                while (pos < text.length && (text[pos].isDigit() || text[pos] == '_')) pos++
            }
            if (pos < text.length && (text[pos] == 'e' || text[pos] == 'E')) {
                val mark = pos
                pos++
                if (pos < text.length && (text[pos] == '+' || text[pos] == '-')) pos++
                if (pos < text.length && text[pos].isDigit()) {
                    isDouble = true
                    while (pos < text.length && text[pos].isDigit()) pos++
                } else {
                    pos = mark
                }
            }
            val type = if (isDouble) TokenType.DOUBLE else TokenType.NUMBER
            return Token(type, text.substring(start, pos), start)
        }
    }

    // Prelude fixities: application > (*, /):9 > (+, -):8 > (++):7 >
    // comparisons:6 > (&&):5 > (||):4. Comparisons are non-associative.
    private class Parser(private val tokens: List<Token>) {
        private var index = 0

        private val current: Token get() = tokens[index]

        fun expression(): IdrisExpr = orExpression()

        fun expectEnd() {
            when (current.type) {
                TokenType.END -> {}
                TokenType.OPERATOR ->
                    throw IdrisExprParseException(unsupportedOperatorMessage(current.text), current.offset)
                else -> throw IdrisExprParseException("Unexpected '${current.text}'", current.offset)
            }
        }

        private fun orExpression(): IdrisExpr {
            val left = andExpression()
            if (!isOperator("||")) return left
            advance()
            return IdrisExpr.Binary(IdrisBinaryOp.OR, left, orExpression())
        }

        private fun andExpression(): IdrisExpr {
            val left = comparison()
            if (!isOperator("&&")) return left
            advance()
            return IdrisExpr.Binary(IdrisBinaryOp.AND, left, andExpression())
        }

        private fun comparison(): IdrisExpr {
            val left = appendExpression()
            val op = when {
                isOperator("==") -> IdrisBinaryOp.EQ
                isOperator("/=") -> IdrisBinaryOp.NEQ
                isOperator("<=") -> IdrisBinaryOp.LE
                isOperator(">=") -> IdrisBinaryOp.GE
                isOperator("<") -> IdrisBinaryOp.LT
                isOperator(">") -> IdrisBinaryOp.GT
                else -> return left
            }
            advance()
            return IdrisExpr.Binary(op, left, appendExpression())
        }

        private fun appendExpression(): IdrisExpr {
            val left = additive()
            if (!isOperator("++")) return left
            advance()
            return IdrisExpr.Binary(IdrisBinaryOp.APPEND, left, appendExpression())
        }

        private fun additive(): IdrisExpr {
            var left = multiplicative()
            while (isOperator("+") || isOperator("-")) {
                val op = if (current.text == "+") IdrisBinaryOp.ADD else IdrisBinaryOp.SUB
                advance()
                left = IdrisExpr.Binary(op, left, multiplicative())
            }
            return left
        }

        private fun multiplicative(): IdrisExpr {
            var left = unary()
            while (isOperator("*") || isOperator("/")) {
                val op = if (current.text == "*") IdrisBinaryOp.MUL else IdrisBinaryOp.DIV
                advance()
                left = IdrisExpr.Binary(op, left, unary())
            }
            return left
        }

        private fun unary(): IdrisExpr {
            if (isOperator("-")) {
                advance()
                return IdrisExpr.Negate(unary())
            }
            return application()
        }

        private fun application(): IdrisExpr {
            val head = atom()
            if (!current.isAtomStart) return head
            val name = (head as? IdrisExpr.Var)?.name
                ?: throw IdrisExprParseException("Only named functions can be applied", current.offset)
            val builtin = IdrisBuiltin.byName(name) ?: throw IdrisExprParseException(
                "Calling '$name' is not supported; debug expressions can call: " +
                    IdrisBuiltin.entries.joinToString(", ") { it.functionName },
                current.offset,
            )
            val arguments = mutableListOf<IdrisExpr>()
            while (current.isAtomStart) arguments += atom()
            if (arguments.size != builtin.arity) {
                throw IdrisExprParseException(
                    "'$name' takes ${builtin.arity} argument${if (builtin.arity == 1) "" else "s"}, got ${arguments.size}",
                    current.offset,
                )
            }
            return IdrisExpr.Call(builtin, arguments)
        }

        private fun atom(): IdrisExpr {
            val token = current
            return when (token.type) {
                TokenType.NUMBER -> { advance(); intLiteral(token) }
                TokenType.DOUBLE -> { advance(); IdrisExpr.DoubleLit(token.text.replace("_", "").toDouble()) }
                TokenType.STRING -> { advance(); IdrisExpr.StringLit(token.text) }
                TokenType.CHAR -> {
                    advance()
                    if (token.text.length != 1) {
                        throw IdrisExprParseException("Character literal must contain exactly one character", token.offset)
                    }
                    IdrisExpr.CharLit(token.text[0])
                }
                TokenType.IDENT -> { advance(); identifier(token) }
                TokenType.LPAREN -> {
                    advance()
                    val inner = expression()
                    if (current.type != TokenType.RPAREN) {
                        throw IdrisExprParseException("Expected ')'", current.offset)
                    }
                    advance()
                    inner
                }
                TokenType.OPERATOR -> throw IdrisExprParseException(unsupportedOperatorMessage(token.text), token.offset)
                else -> throw IdrisExprParseException("Expected an expression", token.offset)
            }
        }

        private fun identifier(token: Token): IdrisExpr = when {
            token.text == "True" -> IdrisExpr.BoolLit(true)
            token.text == "False" -> IdrisExpr.BoolLit(false)
            token.text in KEYWORDS -> throw IdrisExprParseException(
                "'${token.text}' expressions are not supported in debug expressions",
                token.offset,
            )
            else -> IdrisExpr.Var(token.text)
        }

        private fun intLiteral(token: Token): IdrisExpr.IntLit {
            val text = token.text.replace("_", "")
            val value = when {
                text.startsWith("0x") || text.startsWith("0X") -> BigInteger(text.substring(2), 16)
                text.startsWith("0b") || text.startsWith("0B") -> BigInteger(text.substring(2), 2)
                text.startsWith("0o") || text.startsWith("0O") -> BigInteger(text.substring(2), 8)
                else -> BigInteger(text)
            }
            return IdrisExpr.IntLit(value)
        }

        private fun unsupportedOperatorMessage(op: String): String = when (op) {
            "." -> "Record projection is not supported in debug expressions yet"
            else -> "Operator '$op' is not supported in debug expressions"
        }

        private fun isOperator(symbol: String): Boolean =
            current.type == TokenType.OPERATOR && current.text == symbol

        private fun advance() {
            index++
        }
    }
}
