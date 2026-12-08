package io.kazutoiris.pure.shot.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppDisplayNameTest {

    @Test
    fun resolveKeepsRealLabels() {
        assertEquals("Calendar", AppDisplayName.resolve("com.example.calendar", "Calendar"))
        assertEquals("Calendar", AppDisplayName.resolve("com.example.calendar", "  Calendar  "))
    }

    @Test
    fun resolveDerivesNameForMissingBlankOrPackageLabels() {
        val packageName = "com.namenotprovided.somename"

        assertEquals("Somename", AppDisplayName.resolve(packageName, null))
        assertEquals("Somename", AppDisplayName.resolve(packageName, ""))
        assertEquals("Somename", AppDisplayName.resolve(packageName, "   "))
        assertEquals("Somename", AppDisplayName.resolve(packageName, packageName))
        assertEquals("Somename", AppDisplayName.resolve(packageName, "  $packageName  "))
    }

    @Test
    fun resolveHandlesTrailingDotsAndSingleSegmentPackages() {
        assertEquals("Example", AppDisplayName.resolve("com.example.", null))
        assertEquals("Somename", AppDisplayName.resolve("somename", null))
    }

    @Test
    fun identifierNameUsesTheLastSegment() {
        assertEquals("somename", AppDisplayName.identifierName("com.foo.somename"))
        assertEquals("example", AppDisplayName.identifierName("com.example."))
        assertEquals("somename", AppDisplayName.identifierName("somename"))
    }

    @Test
    fun displayIdentifierTitleCasesTheFirstCharacter() {
        assertEquals("Somename", AppDisplayName.displayIdentifier("com.foo.somename"))
        assertEquals("Example", AppDisplayName.displayIdentifier("com.example."))
        assertEquals("Somename", AppDisplayName.displayIdentifier("somename"))
    }

    @Test
    fun initialUsesTheFirstLetterOrDigitAndSkipsPunctuation() {
        assertEquals("S", AppDisplayName.initial("com.example.somename"))
        assertEquals("2", AppDisplayName.initial("com.example.2app"))
        assertEquals("H", AppDisplayName.initial("com.example._hidden"))
        assertEquals("?", AppDisplayName.initial(""))
        assertEquals("?", AppDisplayName.initial("com.example.___"))
    }
}
