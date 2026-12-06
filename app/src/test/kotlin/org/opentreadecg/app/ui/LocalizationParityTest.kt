package org.opentreadecg.app.ui

import java.io.File
import java.lang.reflect.Modifier
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opentreadecg.app.R
import org.opentreadecg.app.model.RecordingWarnings

class LocalizationParityTest {
    private val english = strings("values")
    private val portuguese = strings("values-pt-rBR")

    @Test
    fun `both languages define the same strings once`() {
        assertEquals(english.map { it.first }.sorted(), portuguese.map { it.first }.sorted())
        assertEquals(english.size, english.toMap().size)
    }

    @Test
    fun `no string is empty`() {
        (english + portuguese).forEach { (name, value) -> assertTrue(name, value.isNotBlank()) }
    }

    @Test
    fun `placeholders match`() {
        val translated = portuguese.toMap()
        english.forEach { (name, value) -> assertEquals(name, placeholders(value), placeholders(translated.getValue(name))) }
    }

    @Test
    fun `every recording warning has its own text`() {
        val keys = RecordingWarnings::class.java.declaredFields
            .filter { Modifier.isStatic(it.modifiers) && it.type == String::class.java }
            .map { it.get(null) as String }
        assertTrue(keys.size >= 6)
        val names = keys.map { key ->
            val resource = warningText(key)
            assertNotEquals(key, R.string.warning_unknown, resource)
            R.string::class.java.fields.single { it.getInt(null) == resource }.name
        }
        assertEquals(keys.size, names.toSet().size)
        assertTrue(english.toMap().keys.containsAll(names))
        assertTrue(portuguese.toMap().keys.containsAll(names))
    }

    private fun placeholders(value: String) = Regex("""%\d+\$[a-z]""").findAll(value).map { it.value }.sorted().toList()

    private fun strings(folder: String): List<Pair<String, String>> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/$folder/strings.xml"))
            .getElementsByTagName("string")
        return (0 until nodes.length).map { nodes.item(it) }
            .map { it.attributes.getNamedItem("name").nodeValue to it.textContent }
    }
}
