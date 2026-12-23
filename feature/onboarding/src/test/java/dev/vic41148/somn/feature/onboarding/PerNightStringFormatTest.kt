package dev.vic41148.somn.feature.onboarding

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class PerNightStringFormatTest {

    @Test
    fun `per night resources accept integer and fractional text in both locales`() {
        listOf("values", "values-ru", "values-ko").forEach { directory ->
            val template = perNightTemplate(directory)

            assertThat(String.format(Locale.ROOT, template, "8")).isNotEmpty()
            assertThat(String.format(Locale.ROOT, template, "7.5")).isNotEmpty()
        }
    }

    private fun perNightTemplate(directory: String): String {
        val dir = File("src/main/res/$directory")
        dir.listFiles { file -> file.extension == "xml" }
            ?.sortedBy { it.name }
            ?.forEach { file ->
                val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                val strings = document.getElementsByTagName("string")
                for (index in 0 until strings.length) {
                    val item = strings.item(index) as org.w3c.dom.Element
                    if (item.getAttribute("name") == "onboarding_per_night") return item.textContent
                }
            }
        error("onboarding_per_night is missing from ${dir.path}")
    }
}
