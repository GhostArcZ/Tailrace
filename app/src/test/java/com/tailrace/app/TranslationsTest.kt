package com.tailrace.app

import com.tailrace.app.util.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Every language has every text, with the same blanks to fill in: a missing one would show in English, a wrong one crash. */
class TranslationsTest {
    private val english = texts("values")
    private val folders = mapOf("ar" to "values-ar", "de" to "values-de", "es" to "values-es", "fr" to "values-fr", "pt-BR" to "values-pt-rBR")

    /** The forms of a counted text each language needs (CLDR). */
    private val forms = mapOf(
        "ar" to setOf("zero", "one", "two", "few", "many", "other"),
        "de" to setOf("one", "other"),
        "es" to setOf("one", "many", "other"),
        "fr" to setOf("one", "many", "other"),
        "pt-BR" to setOf("one", "many", "other"),
    )

    @Test
    fun theSettingOffersWhatThereIs() {
        val there = File(RES).list().orEmpty().filter { File("$RES/$it/strings.xml").exists() } - "values"
        assertEquals(folders.values.toSet(), there.toSet())
        assertEquals(folders.keys + "en", AppLanguage.tags.toSet())
    }

    @Test
    fun everyTextIsTranslated() = folders.forEach { (tag, folder) ->
        assertEquals(tag, english.keys, texts(folder).keys)
    }

    @Test
    fun theBlanksAreTheSame() = folders.forEach { (tag, folder) ->
        texts(folder).forEach { (name, theirs) ->
            val wanted = blanks(english.getValue(name).getValue("other"))
            theirs.forEach { (form, text) ->
                val has = blanks(text)
                // "One file" and "two files" can do without the number; the rest can't.
                val ok = if (tag == "ar" && (form == "one" || form == "two")) wanted.containsAll(has) else has == wanted
                assertEquals("$tag $name $form: $text", true, ok)
            }
        }
    }

    @Test
    fun countedTextsHaveTheFormsOfTheirLanguage() = folders.forEach { (tag, folder) ->
        texts(folder).filterValues { it.size > 1 }.forEach { (name, theirs) -> assertEquals("$tag $name", forms[tag], theirs.keys) }
    }

    private fun blanks(text: String): List<String> = Regex("%(\\d\\$)?[ds]").findAll(text).map { it.value }.sorted().toList()

    /** Name to its forms; a plain text has only "other". Those marked not to be translated are left out. */
    private fun texts(folder: String): Map<String, Map<String, String>> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("$RES/$folder/strings.xml")).documentElement
        return (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { element ->
                val items = element.getElementsByTagName("item")
                element.getAttribute("name") to if (element.tagName == "string") {
                    mapOf("other" to element.textContent)
                } else {
                    (0 until items.length).map { items.item(it) as Element }.associate { it.getAttribute("quantity") to it.textContent }
                }
            }
    }

    private companion object {
        const val RES = "src/main/res"
    }
}
