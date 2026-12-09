package app.yearbook.funfacts

import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.round

/**
 * Арифметические формулы конфига эквивалентов: числа, переменные (с точками: games.hours),
 * + - * / ^, скобки, функции min, max, round, floor, abs. Разбирается один раз, вычисляется много.
 */
sealed interface Expr {
    fun eval(vars: (String) -> Double?): Double

    data class Num(val v: Double) : Expr { override fun eval(vars: (String) -> Double?) = v }

    data class Var(val name: String) : Expr {
        override fun eval(vars: (String) -> Double?) = vars(name) ?: throw ExpressionException("Неизвестная переменная $name")
    }

    data class Unary(val arg: Expr) : Expr { override fun eval(vars: (String) -> Double?) = -arg.eval(vars) }

    data class Bin(val op: Char, val l: Expr, val r: Expr) : Expr {
        override fun eval(vars: (String) -> Double?): Double {
            val a = l.eval(vars)
            val b = r.eval(vars)
            return when (op) {
                '+' -> a + b
                '-' -> a - b
                '*' -> a * b
                '/' -> if (b == 0.0) 0.0 else a / b
                '^' -> a.pow(b)
                else -> throw ExpressionException("Оператор $op")
            }
        }
    }

    data class Call(val fn: String, val args: List<Expr>) : Expr {
        override fun eval(vars: (String) -> Double?): Double {
            val v = args.map { it.eval(vars) }
            return when (fn) {
                "min" -> v.min()
                "max" -> v.max()
                "round" -> round(v[0])
                "floor" -> floor(v[0])
                "abs" -> kotlin.math.abs(v[0])
                else -> throw ExpressionException("Неизвестная функция $fn")
            }
        }
    }

    fun variables(): Set<String> = when (this) {
        is Num -> emptySet()
        is Var -> setOf(name)
        is Unary -> arg.variables()
        is Bin -> l.variables() + r.variables()
        is Call -> args.flatMap { it.variables() }.toSet()
    }

    companion object {
        fun parse(text: String): Expr = ExprParser(text).parseAll()
    }
}

class ExpressionException(message: String) : Exception(message)

private class ExprParser(private val s: String) {
    private var pos = 0

    fun parseAll(): Expr {
        val e = sum()
        skip()
        if (pos != s.length) throw ExpressionException("Лишние символы в «$s» с позиции $pos")
        return e
    }

    private fun skip() { while (pos < s.length && s[pos] == ' ') pos++ }

    private fun peek(): Char? { skip(); return s.getOrNull(pos) }

    private fun sum(): Expr {
        var e = product()
        while (true) {
            val c = peek()
            if (c == '+' || c == '-') { pos++; e = Expr.Bin(c, e, product()) } else return e
        }
    }

    private fun product(): Expr {
        var e = power()
        while (true) {
            val c = peek()
            if (c == '*' || c == '/') { pos++; e = Expr.Bin(c, e, power()) } else return e
        }
    }

    private fun power(): Expr {
        val base = unary()
        return if (peek() == '^') { pos++; Expr.Bin('^', base, power()) } else base
    }

    private fun unary(): Expr = if (peek() == '-') { pos++; Expr.Unary(unary()) } else atom()

    private fun atom(): Expr {
        val c = peek() ?: throw ExpressionException("Неожиданный конец формулы «$s»")
        return when {
            c == '(' -> { pos++; sum().also { expect(')') } }
            c.isDigit() || c == '.' -> {
                val start = pos
                while (pos < s.length && (s[pos].isDigit() || s[pos] == '.')) pos++
                Expr.Num(s.substring(start, pos).toDouble())
            }
            c.isLetter() || c == '_' -> {
                val start = pos
                while (pos < s.length && (s[pos].isLetterOrDigit() || s[pos] == '_' || s[pos] == '.')) pos++
                val name = s.substring(start, pos)
                if (peek() == '(') {
                    pos++
                    val args = ArrayList<Expr>()
                    if (peek() != ')') {
                        args += sum()
                        while (peek() == ',') { pos++; args += sum() }
                    }
                    expect(')')
                    Expr.Call(name, args)
                } else Expr.Var(name)
            }
            else -> throw ExpressionException("Неожиданный символ '$c' в «$s»")
        }
    }

    private fun expect(c: Char) {
        if (peek() != c) throw ExpressionException("Ожидалось '$c' в «$s»")
        pos++
    }
}
