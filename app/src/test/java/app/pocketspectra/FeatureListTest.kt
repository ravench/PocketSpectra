// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * docs/FUNKTIONSLISTE.md against the tests: every feature has a test that really exists, and
 * every test (signal test, JUnit class, UI check) belongs to a feature. Keeps existing features
 * covered when new ones are added.
 */
class FeatureListTest {
    private val root = File("..")
    private val list = File(root, "docs/FUNKTIONSLISTE.md").readText()
    private val testDir = File("src/test/java")
    private val ui = File(testDir, "app/pocketspectra/screens/ControlsPresentTest.kt").readText()
    private val gallery = File(testDir, "app/pocketspectra/screens/GalleryTest.kt").readText()
    private val device = File(root, "docs/GERAETETEST.md").readText()

    /** Feature rows: number, check column, manual column. */
    private data class Row(val id: String, val auto: String, val manual: String)

    // the rows above "Entfernt": removed features keep their number there, without checks
    private val rows = list.substringBefore("\n## Entfernt").lines()
        .filter { Regex("""^\| [A-Z]-\d\d \|""").containsMatchIn(it) }
        .map { line ->
            val c = line.split("|").map { it.trim() }
            Row(c[1], c[4], c[5])
        }

    private val tokens = rows.flatMap { r -> Regex("`([a-z]+):([^`]+)`").findAll(r.auto).map { Triple(r.id, it.groupValues[1], it.groupValues[2]) } }

    private val hostTests = Regex("""TESTS=\$\{\*:-([^}]*)}""").find(File(root, "tests/run_all.sh").readText())!!.groupValues[1].split(" ").filter { it.isNotBlank() }
    // src/test and the tests of one distribution only (src/testStore, src/testDirect)
    private val junitClasses = File("src").listFiles { f -> f.name.startsWith("test") }!!.flatMap { File(it, "java").walkTopDown() }
        .filter { it.extension == "kt" }.map { it.nameWithoutExtension }.toSet()
    // tests of the Linux edition (desktop/src/test, run with: cd desktop && ../gradlew -p . test)
    private val linuxClasses = File(root, "desktop/src/test/kotlin").walkTopDown()
        .filter { it.extension == "kt" }.map { it.nameWithoutExtension }.toSet()
    private val uiIds = Regex("""see\("([A-Z]-\d\d)"""").findAll(ui).map { it.groupValues[1] }.toSet()

    /** Numbers of removed features, from the table under "Entfernt". */
    private val removed = list.substringAfter("\n## Entfernt", "").lines()
        .mapNotNull { Regex("""^\| ([A-Z]-\d\d) \|""").find(it)?.groupValues?.get(1) }

    /** A removed feature keeps its number: no live row may use it again. */
    @Test fun removedNumbersAreNotReused() {
        val reused = rows.map { it.id }.filter { it in removed }
        assertTrue("numbers of removed features used again: $reused", reused.isEmpty())
    }

    @Test fun numbersAreUnique() {
        assertTrue("no rows found", rows.size > 50)
        val dup = rows.groupBy { it.id }.filter { it.value.size > 1 }.keys
        assertTrue("numbers used twice: $dup", dup.isEmpty())
    }

    @Test fun everyFeatureIsCheckedOrExplained() {
        val bad = rows.filter { r -> tokens.none { it.first == r.id } && !r.manual.startsWith("nur Gerät:") }.map { it.id }
        assertTrue("features without automatic check (or \"nur Gerät: reason\"): $bad", bad.isEmpty())
    }

    @Test fun namedChecksExist() {
        val wrong = tokens.filter { (_, kind, name) ->
            when (kind) {
                "host" -> name !in hostTests
                "junit" -> name.substringBefore('.') !in junitClasses
                "linux" -> name.substringBefore('.') !in linuxClasses
                "ui" -> name !in uiIds
                "galerie" -> "\"$name\"" !in gallery
                else -> true
            }
        }.map { "${it.first}: ${it.second}:${it.third}" }
        assertTrue("checks named in FUNKTIONSLISTE.md that do not exist:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    /** "ja" in the device test column = a line "- [ ] **Nr** …" in docs/GERAETETEST.md, and back. */
    @Test fun deviceTestMatches() {
        val lines = Regex("""^- \[ ] \*\*([A-Z]-\d\d)\*\*""", RegexOption.MULTILINE).findAll(device).map { it.groupValues[1] }.toList()
        val ja = rows.filter { it.manual == "ja" }.map { it.id }
        val noLine = ja.filter { it !in lines }
        val noRow = lines.filter { it !in ja }
        val twice = lines.groupBy { it }.filter { it.value.size > 1 }.keys
        assertTrue("\"ja\" without a line in GERAETETEST.md: $noLine; lines without \"ja\" here: $noRow; twice: $twice",
            noLine.isEmpty() && noRow.isEmpty() && twice.isEmpty())
    }

    @Test fun everyTestBelongsToAFeature() {
        val named = tokens.map { "${it.second}:${it.third.substringBefore('.')}" }.toSet()
        val loose = hostTests.map { "host:$it" }.filter { it !in named } +
            junitClasses.map { "junit:$it" }.filter { it !in named } +
            linuxClasses.map { "linux:$it" }.filter { it !in named } +
            uiIds.map { "ui:$it" }.filter { it !in named }
        assertTrue("tests without a line in docs/FUNKTIONSLISTE.md:\n" + loose.joinToString("\n"), loose.isEmpty())
    }
}
