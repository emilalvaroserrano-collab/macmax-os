package com.maxos.app.coworkers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldFinderTest {
    private fun edit(text: String = "", hint: String? = null, left: Int = 0, top: Int = 0, right: Int = 100, bottom: Int = 40) = UiNode(className = "android.widget.EditText", editable = true, text = text.ifEmpty { null }, hint = hint, left = left, top = top, right = right, bottom = bottom)

    @Test fun kindOfEditableIsText() = assertEquals(FieldKind.TEXT, FieldFinder.kind(edit()))

    @Test fun kindOfCheckableIsToggle() = assertEquals(FieldKind.TOGGLE, FieldFinder.kind(UiNode(className = "android.widget.CheckBox", checkable = true)))

    @Test fun kindOfSpinnerIsChoice() = assertEquals(FieldKind.CHOICE, FieldFinder.kind(UiNode(className = "android.widget.Spinner", hint = "Choose a color")))

    @Test fun kindOfDateSpinnerIsPicker() = assertEquals(
        FieldKind.PICKER,
        FieldFinder.kind(UiNode(className = "android.widget.Spinner", hint = "Pick a date"))
    )

    @Test fun kindOfDateLabelIsPicker() = assertEquals(FieldKind.PICKER, FieldFinder.kind(UiNode(text = "Date")))

    @Test fun kindOfPlainIsOther() = assertEquals(FieldKind.OTHER, FieldFinder.kind(UiNode(text = "Hello")))

    @Test fun resolveById() {
        val a = edit(text = "Email")
        val r = FieldFinder.resolve("n1", mapOf("n1" to a), textOnly = true)
        assertEquals(Resolution.Found("n1", a), r)
    }

    @Test fun resolveByLabel() {
        val a = edit(text = "Email")
        val b = edit(text = "Name")
        val r = FieldFinder.resolve("email", mapOf("n1" to a, "n2" to b), textOnly = true)
        assertEquals(Resolution.Found("n1", a), r)
    }

    @Test fun resolveByHint() {
        val a = edit(hint = "Email address")
        val b = edit(text = "Name")
        val r = FieldFinder.resolve("Email address", mapOf("n1" to a, "n2" to b), textOnly = true)
        assertEquals(Resolution.Found("n1", a), r)
    }

    @Test fun resolveAmbiguousLabel() {
        val a = edit(text = "Kim")
        val b = edit(text = "Kim")
        val r = FieldFinder.resolve("kim", mapOf("n1" to a, "n2" to b), textOnly = true)
        assertTrue(r is Resolution.Ambiguous)
        assertEquals(listOf("n1 \"Kim\"", "n2 \"Kim\""), (r as Resolution.Ambiguous).candidates)
    }

    @Test fun resolveNotFound() {
        assertEquals(Resolution.NotFound, FieldFinder.resolve("nope", mapOf("n1" to edit(text = "Email")), textOnly = true))
    }

    @Test fun resolveTextOnlyRejectsCheckbox() {
        val z = UiNode(className = "android.widget.CheckBox", checkable = true, text = "Wi-Fi")
        val idx = mapOf("n3" to z)
        assertEquals(Resolution.NotFound, FieldFinder.resolve("n3", idx, textOnly = true))
        assertEquals(Resolution.Found("n3", z), FieldFinder.resolve("n3", idx, textOnly = false))
    }

    @Test fun resolveWrapperIdFindsInnerField() {
        val wrapper = UiNode(left = 0, top = 0, right = 1000, bottom = 1000)
        val inner = edit(text = "Email")
        val r = FieldFinder.resolve("w", mapOf("w" to wrapper, "n1" to inner), textOnly = true)
        assertEquals(Resolution.Found("n1", inner), r)
    }

    @Test fun labelForBeside() {
        val field = UiNode(left = 200, top = 100, right = 300, bottom = 200)
        val label = UiNode(text = "Email", left = 0, top = 90, right = 100, bottom = 190)
        assertEquals("Email", FieldFinder.labelFor(field, listOf(field, label)))
    }

    @Test fun labelForAbove() {
        val field = UiNode(left = 200, top = 100, right = 300, bottom = 200)
        val label = UiNode(text = "Name", left = 180, top = 0, right = 220, bottom = 50)
        assertEquals("Name", FieldFinder.labelFor(field, listOf(field, label)))
    }

    @Test fun fromWordsPicksHintedField() {
        val a = edit(hint = "Email address")
        val b = edit(hint = "Name")
        val idx = mapOf("n1" to a, "n2" to b)
        assertEquals("n1", FieldFinder.fromWords("to email please", idx)?.first)
        assertNull(FieldFinder.fromWords("nothing matches here", idx))
    }

    @Test fun textFieldsListsEditables() {
        val idx = mapOf("n1" to edit(text = "Email"), "n2" to UiNode(text = "Hi"))
        assertEquals(listOf("n1 \"Email\""), FieldFinder.textFields(idx))
    }
}
