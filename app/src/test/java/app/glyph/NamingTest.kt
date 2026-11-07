package app.glyph

import app.glyph.library.nameFromFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NamingTest {
    @Test fun plain() = assertEquals("All Tomorrows", nameFromFile("All Tomorrows.pdf").title)
    @Test fun camelCase() = assertEquals("Crime And Punishment Russian", nameFromFile("CrimeAndPunishmentRussian.epub").title)
    @Test fun cyrillicUnderscores() = assertEquals("Преступление и наказание", nameFromFile("Преступление_и_наказание.pdf").title)
    @Test fun cyrillicCamel() = assertEquals("Преступление И Наказание", nameFromFile("ПреступлениеИНаказание.pdf").title)
    @Test fun dotsAndUnderscores() = assertEquals("some book v2 final", nameFromFile("some_book.v2.final.pdf").title)
    @Test fun authorTitle() {
        val n = nameFromFile("Author Name - Book Title.pdf")
        assertEquals("Book Title", n.title); assertEquals("Author Name", n.author)
    }
    @Test fun authorTitleUnderscores() {
        val n = nameFromFile("Fyodor_Dostoevsky_-_Crime_and_Punishment.epub")
        assertEquals("Crime and Punishment", n.title); assertEquals("Fyodor Dostoevsky", n.author)
    }
    @Test fun twoSeparatorsIsNotAuthorTitle() {
        val n = nameFromFile("A - B - C.pdf"); assertEquals("A - B - C", n.title); assertNull(n.author)
    }
    @Test fun digits() { assertEquals("Fahrenheit451", nameFromFile("Fahrenheit451.pdf").title); assertEquals("Catch-22", nameFromFile("Catch-22.pdf").title) }
    @Test fun acronym() = assertEquals("PDF Reader", nameFromFile("PDFReader.pdf").title)
    @Test fun emptyBase() { assertEquals("Untitled", nameFromFile(".pdf").title); assertEquals("Untitled", nameFromFile("").title) }
}
