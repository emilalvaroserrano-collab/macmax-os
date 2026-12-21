package com.maxos.app.studio

import org.junit.Assert.assertEquals
import org.junit.Test

class FormulaTest {
    private fun book(vararg sheets: Pair<String, Map<String, String>>) = FormulaEvaluator(Workbook(sheets.map { (n, cells) -> n to cells.mapKeys { CellRef.parse(it.key)!! } }))

    private fun eval(formula: String, cells: Map<String, String> = emptyMap()) = book("Sheet1" to cells).evaluate(0, formula)

    private fun num(v: Double) = CellValue.Num(v)

    @Test fun arithmeticFollowsPrecedence() {
        assertEquals(num(14.0), eval("2+3*4"))
        assertEquals(num(20.0), eval("(2+3)*4"))
        assertEquals(num(-1.0), eval("-3+2"))
        assertEquals(num(512.0), eval("2^3^2"))
        assertEquals(num(2.5), eval("5/2"))
        assertEquals(CellValue.Text("ab1"), eval("\"a\"&\"b\"&1"))
        assertEquals(CellValue.Bool(true), eval("1+1=2"))
        assertEquals(CellValue.Bool(true), eval("\"Abc\"=\"aBC\""))
    }

    @Test fun rangesAndFunctions() {
        val cells = mapOf("A1" to "10", "A2" to "20", "A3" to "x", "A4" to "", "B1" to "=SUM(A1:A4)", "B2" to "=AVERAGE(A1:A3)", "B3" to "=COUNT(A1:A4)")
        val f = book("Sheet1" to cells)
        assertEquals(num(30.0), f.value(0, CellRef.parse("B1")!!))
        assertEquals(num(15.0), f.value(0, CellRef.parse("B2")!!))
        assertEquals(num(2.0), f.value(0, CellRef.parse("B3")!!))
        assertEquals(num(10.0), eval("MIN(A1:A2)", cells))
        assertEquals(num(20.0), eval("MAX(A1,A2,5)", cells))
        assertEquals(num(0.0), eval("MAX(A3:A4)", cells))
        assertEquals(CellValue.Text("big"), eval("IF(A2>15,\"big\",\"small\")", cells))
        assertEquals(CellValue.Bool(false), eval("IF(A1>15,\"big\")", cells))
        assertEquals(num(2.35), eval("ROUND(2.345,2)"))
        assertEquals(num(-3.0), eval("ROUND(-2.5)"))
        assertEquals(num(1200.0), eval("ROUND(1234,-2)"))
        assertEquals(num(60.0), eval("SUM(A1:A2)*2", cells))
    }

    @Test fun errorsUseSpreadsheetCodes() {
        assertEquals(CellValue.Err("#DIV/0!"), eval("1/0"))
        assertEquals(CellValue.Err("#DIV/0!"), eval("AVERAGE(A1:A3)"))
        assertEquals(CellValue.Err("#NAME?"), eval("VLOOKUP(1,A1:B2,2)"))
        assertEquals(CellValue.Err("#NAME?"), eval("foo+1"))
        assertEquals(CellValue.Err("#VALUE!"), eval("\"a\"+1"))
        assertEquals(CellValue.Err("#VALUE!"), eval("A1:A2"))
        assertEquals(CellValue.Err("#VALUE!"), eval("1+"))
        assertEquals(CellValue.Err("#REF!"), eval("Nope!A1"))
        assertEquals(CellValue.Err("#DIV/0!"), eval("SUM(A1)+1/0"))
    }

    @Test fun cyclesAndCrossSheetRefs() {
        val f = book("Main" to mapOf("A1" to "=B1", "B1" to "=A1", "C1" to "=Other!A1*2", "D1" to "='Other'!A1+1"), "Other" to mapOf("A1" to "21"))
        assertEquals(CellValue.Err("#REF!"), f.value(0, CellRef.parse("A1")!!))
        assertEquals(num(42.0), f.value(0, CellRef.parse("C1")!!))
        assertEquals(num(22.0), f.value(0, CellRef.parse("D1")!!))
    }

    @Test fun literalsAndDisplay() {
        assertEquals(num(12.5), FormulaEvaluator.literal("12.5"))
        assertEquals(CellValue.Text("12f"), FormulaEvaluator.literal("12f"))
        assertEquals(CellValue.Bool(true), FormulaEvaluator.literal("true"))
        assertEquals(CellValue.Empty, FormulaEvaluator.literal("  "))
        assertEquals("1,234.50", NumberFormats.apply(1234.5, "#,##0.00"))
        assertEquals("₱1,234.50", NumberFormats.apply(1234.5, "₱#,##0.00"))
        assertEquals("-$3.00", NumberFormats.apply(-3.0, "$#,##0.00"))
        assertEquals("13%", NumberFormats.apply(0.125, "0%"))
        assertEquals("2026-12-21", NumberFormats.apply(46377.0, "yyyy-mm-dd"))
        assertEquals("0.1", NumberFormats.plain(0.1))
        assertEquals("3", NumberFormats.plain(3.0))
        assertEquals("0.3333333333", NumberFormats.plain(1.0 / 3))
        assertEquals("\"₱\"#,##0.00", NumberFormats.excelCode("₱#,##0.00"))
    }

    @Test fun cellNames() {
        assertEquals(CellRef(27, 9), CellRef.parse("AB10"))
        assertEquals(CellRef(0, 0), CellRef.parse("\$A\$1"))
        assertEquals(null, CellRef.parse("AY1"))
        assertEquals(null, CellRef.parse("A0"))
        assertEquals("AX", CellRef.column(49))
    }
}
