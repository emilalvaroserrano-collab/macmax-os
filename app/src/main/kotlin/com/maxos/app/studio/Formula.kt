package com.maxos.app.studio

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.util.Locale

/** A computed cell value. Errors use the spreadsheet codes (#DIV/0!, #NAME?, #REF!, #VALUE!, #NUM!). */
sealed interface CellValue {
    data class Num(val v: Double) : CellValue

    data class Text(val s: String) : CellValue

    data class Bool(val b: Boolean) : CellValue

    data class Err(val code: String) : CellValue

    data object Empty : CellValue
}

/** Raw cell input per sheet, by name. */
class Workbook(val sheets: List<Pair<String, Map<CellRef, String>>>) {
    fun index(name: String): Int = sheets.indexOfFirst { it.first.equals(name, ignoreCase = true) }
}

/**
 * The built-in evaluator: + - * / ^ &, comparisons, cell refs and ranges (also Sheet2!A1),
 * SUM, AVERAGE, MIN, MAX, COUNT, IF and ROUND. Unknown functions are #NAME? here and are kept
 * as written in the XLSX, so Excel or Sheets compute them on open.
 */
class FormulaEvaluator(private val book: Workbook) {
    private val cache = HashMap<Pair<Int, CellRef>, CellValue>()
    private val busy = HashSet<Pair<Int, CellRef>>()

    fun value(sheet: Int, ref: CellRef): CellValue {
        val key = sheet to ref
        cache[key]?.let { return it }
        if (!busy.add(key)) return CellValue.Err(REF)
        val raw = book.sheets.getOrNull(sheet)?.second?.get(ref)
        val v = try {
            when {
                raw == null -> CellValue.Empty
                raw.startsWith("=") && raw.length > 1 -> evaluate(sheet, raw.substring(1))
                else -> literal(raw)
            }
        } finally {
            busy.remove(key)
        }
        cache[key] = v
        return v
    }

    /** Evaluates a formula body (without "="), in the context of [sheet]. */
    fun evaluate(sheet: Int, formula: String): CellValue {
        val node = try {
            Parser(Lexer(formula).tokens()).parse()
        } catch (e: FormulaSyntax) {
            return CellValue.Err(if (e.message == NAME) NAME else VALUE)
        }
        return when (val v = eval(sheet, node)) {
            is Range -> CellValue.Err(VALUE)
            is Scalar -> if (v.value == CellValue.Empty) CellValue.Num(0.0) else v.value
        }
    }

    private sealed interface Result

    private data class Scalar(val value: CellValue) : Result

    private data class Range(val values: List<CellValue>) : Result

    private fun eval(sheet: Int, n: Node): Result = when (n) {
        is Node.Literal -> Scalar(n.value)

        is Node.Ref -> {
            val s = n.sheet?.let(book::index) ?: sheet
            if (s < 0) Scalar(CellValue.Err(REF)) else Scalar(value(s, n.ref))
        }

        is Node.Area -> {
            val s = n.sheet?.let(book::index) ?: sheet
            if (s < 0) {
                Scalar(CellValue.Err(REF))
            } else {
                val cells = ArrayList<CellValue>()
                for (r in minOf(n.from.row, n.to.row)..maxOf(n.from.row, n.to.row)) {
                    for (c in minOf(n.from.col, n.to.col)..maxOf(n.from.col, n.to.col)) cells += value(s, CellRef(c, r))
                }
                Range(cells)
            }
        }

        is Node.Unary -> Scalar(number(scalar(sheet, n.arg)).map { CellValue.Num(if (n.op == '-') -it else it) })

        is Node.Binary -> Scalar(binary(n.op, scalar(sheet, n.left), scalar(sheet, n.right)))

        is Node.Call -> Scalar(call(sheet, n))
    }

    private fun scalar(sheet: Int, n: Node): CellValue = when (val r = eval(sheet, n)) {
        is Scalar -> r.value
        is Range -> CellValue.Err(VALUE)
    }

    private fun binary(op: String, a: CellValue, b: CellValue): CellValue {
        (a as? CellValue.Err)?.let { return it }
        (b as? CellValue.Err)?.let { return it }
        return when (op) {
            "&" -> CellValue.Text(text(a) + text(b))

            "=", "<>", "<", ">", "<=", ">=" -> {
                val c = compare(a, b)
                CellValue.Bool(
                    when (op) {
                        "=" -> c == 0
                        "<>" -> c != 0
                        "<" -> c < 0
                        ">" -> c > 0
                        "<=" -> c <= 0
                        else -> c >= 0
                    }
                )
            }

            else -> {
                val x = number(a)
                val y = number(b)
                if (x is CellValue.Err) return x
                if (y is CellValue.Err) return y
                val l = (x as CellValue.Num).v
                val r = (y as CellValue.Num).v
                val v = when (op) {
                    "+" -> l + r
                    "-" -> l - r
                    "*" -> l * r
                    "/" -> if (r == 0.0) return CellValue.Err(DIV0) else l / r
                    "^" -> Math.pow(l, r)
                    else -> return CellValue.Err(VALUE)
                }
                if (v.isNaN() || v.isInfinite()) CellValue.Err(NUM) else CellValue.Num(v)
            }
        }
    }

    private fun call(sheet: Int, n: Node.Call): CellValue {
        val name = n.name.uppercase(Locale.ROOT)
        return when (name) {
            "SUM", "AVERAGE", "MIN", "MAX", "COUNT" -> aggregate(sheet, name, n.args)

            "IF" -> {
                if (n.args.size !in 2..3) return CellValue.Err(VALUE)
                val c = scalar(sheet, n.args[0])
                val truth = when (c) {
                    is CellValue.Err -> return c
                    is CellValue.Bool -> c.b
                    is CellValue.Num -> c.v != 0.0
                    CellValue.Empty -> false
                    is CellValue.Text -> return CellValue.Err(VALUE)
                }
                if (truth) {
                    scalar(sheet, n.args[1]).orZero()
                } else if (n.args.size == 3) {
                    scalar(sheet, n.args[2]).orZero()
                } else {
                    CellValue.Bool(false)
                }
            }

            "ROUND" -> {
                if (n.args.size !in 1..2) return CellValue.Err(VALUE)
                val x = number(scalar(sheet, n.args[0]))
                val d = if (n.args.size == 2) number(scalar(sheet, n.args[1])) else CellValue.Num(0.0)
                if (x is CellValue.Err) return x
                if (d is CellValue.Err) return d
                val digits = (d as CellValue.Num).v.toInt()
                CellValue.Num(BigDecimal((x as CellValue.Num).v.toString()).setScale(digits, RoundingMode.HALF_UP).toDouble())
            }

            else -> CellValue.Err(NAME)
        }
    }

    private fun aggregate(sheet: Int, name: String, args: List<Node>): CellValue {
        val nums = ArrayList<Double>()
        for (a in args) {
            when (val r = eval(sheet, a)) {
                is Range -> r.values.forEach { v ->
                    when (v) {
                        is CellValue.Num -> nums += v.v
                        is CellValue.Err -> if (name != "COUNT") return v
                        else -> Unit
                    }
                }

                is Scalar -> when (val v = r.value) {
                    is CellValue.Err -> if (name != "COUNT") return v

                    is CellValue.Num -> nums += v.v

                    is CellValue.Bool -> nums += if (v.b) 1.0 else 0.0

                    CellValue.Empty -> Unit

                    is CellValue.Text -> {
                        val parsed = v.s.trim().toDoubleOrNull()
                        if (parsed != null) {
                            nums += parsed
                        } else if (name != "COUNT") {
                            return CellValue.Err(VALUE)
                        }
                    }
                }
            }
        }
        return when (name) {
            "SUM" -> CellValue.Num(nums.sum())
            "COUNT" -> CellValue.Num(nums.size.toDouble())
            "AVERAGE" -> if (nums.isEmpty()) CellValue.Err(DIV0) else CellValue.Num(nums.sum() / nums.size)
            "MIN" -> CellValue.Num(nums.minOrNull() ?: 0.0)
            else -> CellValue.Num(nums.maxOrNull() ?: 0.0)
        }
    }

    private fun CellValue.orZero(): CellValue = if (this == CellValue.Empty) CellValue.Num(0.0) else this

    private fun CellValue.map(f: (Double) -> CellValue): CellValue = if (this is CellValue.Num) f(v) else this

    private fun number(v: CellValue): CellValue = when (v) {
        is CellValue.Num -> v
        is CellValue.Err -> v
        is CellValue.Bool -> CellValue.Num(if (v.b) 1.0 else 0.0)
        CellValue.Empty -> CellValue.Num(0.0)
        is CellValue.Text -> v.s.trim().toDoubleOrNull()?.let { CellValue.Num(it) } ?: CellValue.Err(VALUE)
    }

    private fun compare(a: CellValue, b: CellValue): Int {
        fun rank(v: CellValue) = when (v) {
            is CellValue.Num, CellValue.Empty -> 0
            is CellValue.Text -> 1
            is CellValue.Bool -> 2
            is CellValue.Err -> 3
        }
        val ra = rank(a)
        val rb = rank(b)
        if (a == CellValue.Empty && b is CellValue.Text) return if (b.s.isEmpty()) 0 else -1
        if (b == CellValue.Empty && a is CellValue.Text) return if (a.s.isEmpty()) 0 else 1
        if (ra != rb) return ra.compareTo(rb)
        return when (a) {
            is CellValue.Text -> a.s.lowercase(Locale.ROOT).compareTo((b as CellValue.Text).s.lowercase(Locale.ROOT))
            is CellValue.Bool -> a.b.compareTo((b as CellValue.Bool).b)
            else -> ((number(a) as? CellValue.Num)?.v ?: 0.0).compareTo((number(b) as? CellValue.Num)?.v ?: 0.0)
        }
    }

    private fun text(v: CellValue): String = when (v) {
        is CellValue.Num -> NumberFormats.plain(v.v)
        is CellValue.Text -> v.s
        is CellValue.Bool -> if (v.b) "TRUE" else "FALSE"
        is CellValue.Err -> v.code
        CellValue.Empty -> ""
    }

    // ---------- parsing ----------

    private class FormulaSyntax(message: String) : Exception(message)

    private sealed interface Node {
        data class Literal(val value: CellValue) : Node

        data class Ref(val sheet: String?, val ref: CellRef) : Node

        data class Area(val sheet: String?, val from: CellRef, val to: CellRef) : Node

        data class Unary(val op: Char, val arg: Node) : Node

        data class Binary(val op: String, val left: Node, val right: Node) : Node

        data class Call(val name: String, val args: List<Node>) : Node
    }

    private data class Token(val kind: Char, val text: String)

    /** Token kinds: n number, s string, r reference (maybe with sheet), f function name, b boolean, o operator, ( ) , */
    private class Lexer(private val src: String) {
        private var i = 0

        fun tokens(): List<Token> {
            val out = ArrayList<Token>()
            while (i < src.length) {
                val c = src[i]
                when {
                    c.isWhitespace() -> i++

                    c.isDigit() || (c == '.' && i + 1 < src.length && src[i + 1].isDigit()) -> out += Token('n', number())

                    c == '"' -> out += Token('s', string())

                    c == '\'' -> out += Token('r', quotedSheetRef())

                    c.isLetter() || c == '$' || c == '_' -> out += word()

                    c == '(' || c == ')' || c == ',' -> {
                        out += Token(c, c.toString())
                        i++
                    }

                    c == '<' || c == '>' -> {
                        val two = src.substring(i, minOf(src.length, i + 2))
                        if (two == "<=" || two == ">=" || two == "<>") {
                            out += Token('o', two)
                            i += 2
                        } else {
                            out += Token('o', c.toString())
                            i++
                        }
                    }

                    c in "+-*/^&=:" -> {
                        out += Token('o', c.toString())
                        i++
                    }

                    else -> syntax("bad character")
                }
                if (out.size > MAX_TOKENS) syntax("too long")
            }
            return out
        }

        private fun number(): String {
            val start = i
            while (i < src.length && (src[i].isDigit() || src[i] == '.')) i++
            if (i < src.length && (src[i] == 'e' || src[i] == 'E')) {
                val save = i
                i++
                if (i < src.length && (src[i] == '+' || src[i] == '-')) i++
                if (i < src.length && src[i].isDigit()) {
                    while (i < src.length && src[i].isDigit()) i++
                } else {
                    i = save
                }
            }
            return src.substring(start, i)
        }

        private fun string(): String {
            val sb = StringBuilder()
            i++
            while (i < src.length) {
                val c = src[i]
                if (c == '"') {
                    if (i + 1 < src.length && src[i + 1] == '"') {
                        sb.append('"')
                        i += 2
                        continue
                    }
                    i++
                    return sb.toString()
                }
                sb.append(c)
                i++
            }
            syntax("unclosed string")
        }

        private fun quotedSheetRef(): String {
            val sb = StringBuilder()
            i++
            while (i < src.length && src[i] != '\'') sb.append(src[i++])
            if (i >= src.length || i + 1 >= src.length || src[i + 1] != '!') syntax("bad sheet")
            i += 2
            val start = i
            while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '$')) i++
            return sb.toString() + "!" + src.substring(start, i)
        }

        private fun word(): Token {
            val start = i
            while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '$' || src[i] == '_' || src[i] == '.')) i++
            val w = src.substring(start, i)
            if (i < src.length && src[i] == '!') {
                i++
                val s2 = i
                while (i < src.length && (src[i].isLetterOrDigit() || src[i] == '$')) i++
                return Token('r', w + "!" + src.substring(s2, i))
            }
            var j = i
            while (j < src.length && src[j].isWhitespace()) j++
            if (j < src.length && src[j] == '(') return Token('f', w)
            val upper = w.uppercase(Locale.ROOT)
            if (upper == "TRUE" || upper == "FALSE") return Token('b', upper)
            if (CellRef.parse(w) != null) return Token('r', w)
            syntax(NAME)
        }
    }

    private class Parser(private val t: List<Token>) {
        private var p = 0

        fun parse(): Node {
            val n = comparison()
            if (p != t.size) syntax("trailing")
            return n
        }

        private fun peek(): Token? = t.getOrNull(p)

        private fun op(vararg ops: String): String? {
            val k = peek() ?: return null
            if (k.kind == 'o' && k.text in ops) {
                p++
                return k.text
            }
            return null
        }

        private fun comparison(): Node {
            var left = concat()
            while (true) {
                val o = op("=", "<>", "<", ">", "<=", ">=") ?: return left
                left = Node.Binary(o, left, concat())
            }
        }

        private fun concat(): Node {
            var left = additive()
            while (true) {
                val o = op("&") ?: return left
                left = Node.Binary(o, left, additive())
            }
        }

        private fun additive(): Node {
            var left = multiplicative()
            while (true) {
                val o = op("+", "-") ?: return left
                left = Node.Binary(o, left, multiplicative())
            }
        }

        private fun multiplicative(): Node {
            var left = power()
            while (true) {
                val o = op("*", "/") ?: return left
                left = Node.Binary(o, left, power())
            }
        }

        private fun power(): Node {
            val base = unary()
            val o = op("^") ?: return base
            return Node.Binary(o, base, power())
        }

        private fun unary(): Node {
            val o = op("-", "+") ?: return primary()
            val arg = unary()
            return if (o == "-") Node.Unary('-', arg) else arg
        }

        private fun primary(): Node {
            val k = peek() ?: syntax("end")
            p++
            return when (k.kind) {
                'n' -> Node.Literal(CellValue.Num(k.text.toDoubleOrNull() ?: syntax("number")))

                's' -> Node.Literal(CellValue.Text(k.text))

                'b' -> Node.Literal(CellValue.Bool(k.text == "TRUE"))

                'r' -> reference(k.text)

                'f' -> call(k.text)

                '(' -> {
                    val inner = comparison()
                    if (peek()?.kind != ')') syntax("paren")
                    p++
                    inner
                }

                else -> syntax("unexpected")
            }
        }

        private fun reference(text: String): Node {
            val sheet = text.substringBeforeLast('!', "").ifEmpty { null }
            val from = CellRef.parse(text.substringAfterLast('!')) ?: syntax("ref")
            if (op(":") == null) return Node.Ref(sheet, from)
            val next = peek()?.takeIf { it.kind == 'r' } ?: syntax("range")
            p++
            val to = CellRef.parse(next.text.substringAfterLast('!')) ?: syntax("ref")
            return Node.Area(sheet, from, to)
        }

        private fun call(name: String): Node {
            if (peek()?.kind != '(') syntax("call")
            p++
            val args = ArrayList<Node>()
            if (peek()?.kind == ')') {
                p++
                return Node.Call(name, args)
            }
            while (true) {
                args += comparison()
                val k = peek() ?: syntax("call")
                p++
                if (k.kind == ')') return Node.Call(name, args)
                if (k.kind != ',') syntax("call")
            }
        }
    }

    companion object {
        const val DIV0 = "#DIV/0!"
        const val NAME = "#NAME?"
        const val REF = "#REF!"
        const val VALUE = "#VALUE!"
        const val NUM = "#NUM!"
        private const val MAX_TOKENS = 400

        private fun syntax(why: String): Nothing = throw FormulaSyntax(why)

        /** A typed value: numbers, TRUE/FALSE, otherwise text. */
        fun literal(raw: String): CellValue {
            val t = raw.trim()
            if (t.isEmpty()) return CellValue.Empty
            t.toDoubleOrNull()?.takeIf { it.isFinite() && !t.endsWith("f", true) && !t.endsWith("d", true) }?.let { return CellValue.Num(it) }
            if (t.equals("TRUE", true)) return CellValue.Bool(true)
            if (t.equals("FALSE", true)) return CellValue.Bool(false)
            return CellValue.Text(raw)
        }
    }
}

/** The number formats a sheet may use, how they show in Studio and their XLSX codes. */
object NumberFormats {
    val ALLOWED = listOf("0", "0.00", "#,##0", "#,##0.00", "0%", "0.00%", "₱#,##0.00", "$#,##0.00", "yyyy-mm-dd")

    /** Built-in Excel ids; the rest are written as custom formats. */
    val BUILT_IN = mapOf("0" to 1, "0.00" to 2, "#,##0" to 3, "#,##0.00" to 4, "0%" to 9, "0.00%" to 10)

    fun excelCode(format: String): String = when (format) {
        "₱#,##0.00" -> "\"₱\"#,##0.00"
        "$#,##0.00" -> "\"$\"#,##0.00"
        else -> format
    }

    fun show(v: CellValue, format: String?): String = when (v) {
        is CellValue.Num -> if (format == null) plain(v.v) else apply(v.v, format)
        is CellValue.Text -> v.s
        is CellValue.Bool -> if (v.b) "TRUE" else "FALSE"
        is CellValue.Err -> v.code
        CellValue.Empty -> ""
    }

    fun apply(v: Double, format: String): String {
        val symbols = DecimalFormatSymbols(Locale.US)
        return when (format) {
            "0" -> DecimalFormat("0", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
            "0.00" -> DecimalFormat("0.00", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
            "#,##0" -> DecimalFormat("#,##0", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
            "#,##0.00" -> DecimalFormat("#,##0.00", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
            "0%" -> DecimalFormat("0%", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
            "0.00%" -> DecimalFormat("0.00%", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(v)
            "₱#,##0.00" -> money("₱", v, symbols)
            "$#,##0.00" -> money("$", v, symbols)
            "yyyy-mm-dd" -> runCatching { LocalDate.of(1899, 12, 30).plusDays(Math.floor(v).toLong()).toString() }.getOrDefault(plain(v))
            else -> plain(v)
        }
    }

    private fun money(sign: String, v: Double, symbols: DecimalFormatSymbols): String {
        val body = DecimalFormat("#,##0.00", symbols).apply { roundingMode = RoundingMode.HALF_UP }.format(kotlin.math.abs(v))
        return (if (v < 0) "-" else "") + sign + body
    }

    /** Plain number text: no exponent, at most 10 decimals, no trailing zeros. */
    fun plain(v: Double): String {
        if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) return v.toLong().toString()
        return BigDecimal(v).setScale(10, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}
