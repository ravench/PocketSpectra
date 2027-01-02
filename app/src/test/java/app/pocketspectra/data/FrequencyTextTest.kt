// SPDX-License-Identifier: GPL-2.0-or-later
package app.pocketspectra.data

import app.pocketspectra.sdr.MAX_FREQ_HZ
import app.pocketspectra.sdr.MIN_FREQ_HZ
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Frequencies as text for the clipboard: what a long press copies and how pasted text is read. */
class FrequencyTextTest {
    private val stick = MIN_FREQ_HZ..MAX_FREQ_HZ

    @Test fun copiedTextHasItsUnitAndAPoint() {
        assertEquals("145.500 MHz", frequencyClipText(145_500_000))
        // PMR446 channel 1: every digit of a 6.25 kHz channel
        assertEquals("446.00625 MHz", frequencyClipText(446_006_250))
        assertEquals("100.300 MHz", frequencyClipText(100_300_000))
        assertEquals("1090.000 MHz", frequencyClipText(1_090_000_000))
        assertEquals("145.612345 MHz", frequencyClipText(145_612_345))
        // kHz below 30 MHz, as the lists show them
        assertEquals("77.5 kHz", frequencyClipText(77_500))
        assertEquals("7100 kHz", frequencyClipText(7_100_000))
        assertEquals("4209.5 kHz", frequencyClipText(4_209_500))
    }

    @Test fun copiedTextReadsBackToTheSameFrequency() {
        listOf(77_500L, 518_000L, 4_209_500L, 7_030_010L, 29_999_990L, 30_000_000L, 145_500_000L, 446_006_250L, 1_766_000_000L).forEach {
            assertEquals(frequencyClipText(it), it, parsePastedFrequency(frequencyClipText(it), 6, stick))
            assertEquals(frequencyClipText(it), it, parsePastedFrequency(frequencyClipText(it), 3, stick))
            assertEquals(frequencyClipText(it), it, parsePastedFrequency(frequencyClipText(it)))
        }
    }

    @Test fun unitsAreRead() {
        assertEquals(145_500_000L, parsePastedFrequency("145.500 MHz"))
        assertEquals(145_500_000L, parsePastedFrequency("145,500 MHz"))
        assertEquals(145_500_000L, parsePastedFrequency("145500 kHz"))
        assertEquals(145_500_000L, parsePastedFrequency("145500000 Hz"))
        assertEquals(77_500L, parsePastedFrequency("77.5 kHz"))
        assertEquals(77_500L, parsePastedFrequency("77,5 kHz"))
        assertEquals(1_200_000_000L, parsePastedFrequency("1.2 GHz"))
        // any case, no space, a non-breaking space
        assertEquals(145_500_000L, parsePastedFrequency("145.5mhz"))
        assertEquals(145_500_000L, parsePastedFrequency("145.5MHZ"))
        assertEquals(145_500_000L, parsePastedFrequency("145.5\u00A0MHz"))
        // the unit wins over the field's unit
        assertEquals(77_500L, parsePastedFrequency("77.5 kHz", 6))
        assertEquals(145_500_000L, parsePastedFrequency("145.5 MHz", 3))
    }

    @Test fun numberWithoutUnitIsInTheFieldsUnit() {
        assertEquals(145_500_000L, parsePastedFrequency("145.5"))
        assertEquals(145_500_000L, parsePastedFrequency("145,5"))
        assertEquals(446_006_250L, parsePastedFrequency("446.00625"))
        assertEquals(446_006_250L, parsePastedFrequency("446,00625"))
        assertEquals(145_000_000L, parsePastedFrequency("145"))
        // a kHz field
        assertEquals(77_500L, parsePastedFrequency("77.5", 3))
        assertEquals(518_000L, parsePastedFrequency("518", 3, stick))
        // exact, not through a Double ("1.005" MHz was 1 004 999 Hz once)
        assertEquals(1_005_000L, parsePastedFrequency("1.005", 6))
    }

    @Test fun wholeNumberThatCannotBeMeantInTheFieldsUnitIsTriedAsKhzAndHz() {
        assertEquals(145_500_000L, parsePastedFrequency("145500000", 6, stick))
        assertEquals(145_500_000L, parsePastedFrequency("145500", 6, stick))
        assertEquals(145_500_000L, parsePastedFrequency("145500000", 3, stick))
        // without a range there is nothing to judge by: the field's unit
        assertEquals(145_500_000_000_000L, parsePastedFrequency("145500000", 6))
    }

    @Test fun thousandsSeparators() {
        assertEquals(145_500_000L, parsePastedFrequency("145 500 000 Hz"))
        assertEquals(145_500_000L, parsePastedFrequency("145 500 000", 6, stick))
        assertEquals(145_500_000L, parsePastedFrequency("145\u202F500\u202F000 Hz"))
        assertEquals(145_500_000L, parsePastedFrequency("145'500'000 Hz"))
        assertEquals(145_500_000L, parsePastedFrequency("145.500.000 Hz"))
        assertEquals(145_500_000L, parsePastedFrequency("145,500,000 Hz"))
        assertEquals(145_500_000L, parsePastedFrequency("145.500.000", 6, stick))
        // both marks: the last one is the decimal mark
        assertEquals(1_234_500L, parsePastedFrequency("1,234.5 kHz"))
        assertEquals(1_234_500L, parsePastedFrequency("1.234,5 kHz"))
        // one mark with three digits behind is a decimal mark first; grouping only when that is outside the range
        assertEquals(145_500L, parsePastedFrequency("145,500 kHz", 3, stick))
        // neither inside: the first reading, the field says it is outside
        assertEquals(145_500L, parsePastedFrequency("145,500 kHz", 3, 400_000_000L..406_000_000L))
        assertEquals(145_500_000L, parsePastedFrequency("145,500 kHz", 3, 100_000_000L..200_000_000L))
    }

    @Test fun surroundingTextIsSkipped() {
        assertEquals(145_500_000L, parsePastedFrequency("Freq: 145.500 MHz"))
        assertEquals(145_500_000L, parsePastedFrequency("2 m calling 145.500 MHz FM"))
        // the first number with a unit, not a channel number before it
        assertEquals(446_006_250L, parsePastedFrequency("PMR446 Kanal 1: 446.00625 MHz"))
        assertEquals(446_006_250L, parsePastedFrequency("Kanal 1 446,00625 MHz"))
        // names with digits are no numbers
        assertEquals(77_500L, parsePastedFrequency("DCF77 auf 77,5 kHz"))
        assertEquals(446_006_250L, parsePastedFrequency("PMR446: 446.00625"))
        // the first of several frequencies
        assertEquals(144_000_000L, parsePastedFrequency("144.000 MHz – 146.000 MHz"))
        // without any unit, the first number with a decimal part
        assertEquals(145_500_000L, parsePastedFrequency("Freq 145.5, Ton 88.5"))
        // line breaks and tabs from a table
        assertEquals(145_500_000L, parsePastedFrequency("Name\tFrequenz\nAnruf\t145.500 MHz\n"))
    }

    @Test fun noFrequencyGivesNull() {
        assertNull(parsePastedFrequency(""))
        assertNull(parsePastedFrequency("   "))
        assertNull(parsePastedFrequency("MHz"))
        assertNull(parsePastedFrequency("Kein Signal"))
        assertNull(parsePastedFrequency("PMR446"))
        // marks that group nothing
        assertNull(parsePastedFrequency("1.2.3"))
        assertNull(parsePastedFrequency("1,234,56 kHz"))
        // too large for Hz in a Long
        assertNull(parsePastedFrequency("99999999999999999999 GHz"))
    }

    @Test fun outOfRangeIsReturnedSoTheFieldShowsItsError() {
        // the keypad and the fields check the range themselves and say what it is
        assertEquals(3_000_000_000L, parsePastedFrequency("3 GHz", 6, stick))
        assertEquals(5_000L, parsePastedFrequency("5 kHz", 6, stick))
    }

    @Test fun fieldTextInTheFieldsUnitAndMark() {
        assertEquals("145,5", frequencyFieldText(145_500_000))
        assertEquals("145.5", frequencyFieldText(145_500_000, 6, '.'))
        assertEquals("446,00625", frequencyFieldText(446_006_250))
        assertEquals("145", frequencyFieldText(145_000_000))
        assertEquals("77,5", frequencyFieldText(77_500, 3))
        assertEquals("0,0775", frequencyFieldText(77_500, 6))
        assertEquals("1766", frequencyFieldText(1_766_000_000))
    }

    // Review cases: each case of the review's list with the result in the stick's range (MHz field)
    private fun stick(text: String) = parsePastedFrequency(text, 6, stick)

    @Test fun groupedNumbersKeepTheirDecimals() {
        // Swiss: apostrophes
        assertEquals(1_090_000_000L, stick("1'090.000 MHz"))
        assertEquals(14_074_500L, stick("14'074.5 kHz"))
        assertEquals(14_074_500L, stick("14’074,5 kHz"))
        // French: spaces, narrow no-break spaces, no-break spaces
        assertEquals(14_074_500L, stick("14 074,5 kHz"))
        assertEquals(14_074_500L, stick("14\u202F074,5 kHz"))
        assertEquals(14_074_500L, stick("14\u00A0074,5 kHz"))
        assertEquals(1_234_500L, stick("1 234,5 kHz"))
        assertEquals(145_500_000L, stick("145 500,000 kHz"))
        assertEquals(1_090_000_000L, stick("1 090,000 MHz"))
        // decimals grouped as well
        assertEquals(446_006_250L, stick("446,006 25"))
        assertEquals(446_006_250L, stick("446,006 25 MHz"))
        // without a range too
        assertEquals(1_090_000_000L, parsePastedFrequency("1 090,000 MHz"))
        assertEquals(14_074_500L, parsePastedFrequency("14'074.5 kHz"))
    }

    @Test fun channelBandAndTimeNumbersAreNoFrequency() {
        assertEquals(446_006_250L, stick("Kanal 1: 446,00625"))
        assertEquals(446_006_250L, stick("Kanal 1: 446,00625 MHz"))
        assertEquals(145_500_000L, stick("2 m 145.500"))
        assertEquals(28_500_000L, stick("10m 28.500"))
        assertEquals(433_500_000L, stick("70cm 433.500"))
        assertEquals(145_500_000L, stick("12:30 145.500"))
        // a channel word: the number after it does not group what follows
        assertEquals(446_031_250L, stick("CH 3 446.03125 MHz"))
        assertEquals(446_000_000L, stick("CH 3 446 MHz"))
        assertEquals(446_000_000L, stick("Kanal 12 446 MHz"))
        // without one: a group that leads outside the range was two numbers, the decimal one wins
        assertEquals(446_500_000L, stick("4 446.5"))
        // without any range the group is read as written
        assertEquals(4_446_500_000L, parsePastedFrequency("4 446.5"))
    }

    @Test fun unitsAboveHzComeFirst() {
        assertEquals(145_500_000L, stick("CTCSS 88.5 Hz 145.500 MHz"))
        assertEquals(145_500_000L, parsePastedFrequency("CTCSS 88.5 Hz 145.500 MHz"))
        assertEquals(145_000_000L, stick("145 MHz 2 kHz"))
        assertEquals(1_447_100_000L, stick("1447100 kHz"))
    }

    @Test fun rangeGivesItsStart() {
        assertEquals(87_500_000L, stick("87,5–108 MHz"))
        assertEquals(144_000_000L, stick("144-146 MHz"))
        assertEquals(7_000_000L, stick("7.000-7.200 MHz"))
        assertEquals(430_000_000L, stick("430 bis 440 MHz"))
        assertEquals(144_000_000L, stick("144 – 146 MHz"))
    }

    @Test fun pointsAndCommasByContext() {
        assertEquals(1_200_000L, stick("1.200 MHz"))
        assertEquals(1_200_000L, stick("1.200.000 Hz"))
        assertEquals(145_500_000L, stick("145,500"))
        assertEquals(1_200_000L, stick("1,200,000"))
        assertEquals(446_006_250L, stick("446.00625"))
        // 7.1 kHz is below the stick: 7100 kHz
        assertEquals(7_100_000L, stick("7.100 kHz"))
        assertEquals(7_100L, parsePastedFrequency("7.100 kHz"))
        assertEquals(77_500L, stick("0.0775 MHz"))
        assertEquals(145_500_000L, stick("145.500.000"))
        assertEquals(118_008_330L, stick("118.00833"))
        // a leading zero never groups thousands
        assertEquals(500_000L, stick("0.500"))
        assertEquals(500_000L, stick("0,500 MHz"))
        assertEquals(500_000L, parsePastedFrequency("0.500 MHz", 6, 400_000_000L..406_000_000L))
    }

    @Test fun wholeNumberWithoutUnitBySize() {
        // from 1 000 000 Hz, from 1 000 kHz, once the field's own unit is outside
        assertEquals(1_200_000L, stick("1200000"))
        assertEquals(531_000_000L, stick("531000"))
        assertEquals(145_500_000L, stick("145500"))
        assertEquals(145_000_000L, stick("145"))
    }

    @Test fun signsExponentsAndGluedLettersAreRejected() {
        assertNull(stick("-145.5"))
        assertNull(stick("−145.5"))
        assertNull(stick("Ablage -0.600 MHz"))
        assertEquals(145_500_000L, stick("145.500 MHz Ablage -0.600 MHz"))
        assertEquals(145_500_000L, stick("Ablage -0.600 MHz, 145.500 MHz"))
        assertNull(stick("1e6"))
        assertNull(stick("1.2e8"))
        assertNull(stick("145.5abc"))
        assertNull(stick("145.5MHzX"))
        assertNull(stick("144.000145.500 MHz"))
        assertNull(stick("123 456 789 012 345 678 901 MHz"))
    }

    @Test fun otherScriptsAndSpacing() {
        assertEquals(145_500_000L, stick("145.500 MHz\u00A0"))
        assertEquals(446_000_000L, stick("٤٤٦"))
        assertEquals(145_500_000L, stick("１４５．５ MHz"))
        assertEquals(145_500_000L, stick("145.5 Mhz."))
        assertEquals(433_920_000L, stick("433.92MHz"))
        assertEquals(145_500_000L, stick("Freq 145.5, Ton 88.5"))
    }

    @Test fun hzStayExact() {
        // the kHz keypad: decimals that are no whole Hz in kHz are MHz, never rounded
        assertEquals(446_006_250L, parsePastedFrequency("446.00625", 3, stick))
        assertEquals(446_006_250L, parsePastedFrequency("446.00625", 3))
        assertEquals(446_006_250L, parsePastedFrequency("446006.25 kHz", 3, stick))
        assertNull(parsePastedFrequency("145.5000005 MHz", 6, stick))
        assertEquals(77_500L, parsePastedFrequency("77.5", 3, stick))
    }

    @Test fun pasteOverTheWholeFieldIsRead() {
        // empty field
        assertEquals("145,5", pastedFieldText("", 0, 0, "145.500 MHz", 6, stick, ','))
        assertEquals("145.5", pastedFieldText("", 0, 0, "145.500 MHz", 6, stick, '.'))
        assertEquals("145,5", pastedFieldText("", 0, 0, "Freq: 145.500 MHz", 6, stick, ','))
        assertEquals("145,5", pastedFieldText("", 0, 0, "145500 kHz", 6, stick, ','))
        assertEquals("145,5", pastedFieldText("", 0, 0, "145 500 000 Hz", 6, stick, ','))
        assertEquals("446,00625", pastedFieldText("", 0, 0, " 446.00625 ", 6, stick, ','))
        assertEquals("0,0775", pastedFieldText("", 0, 0, "77.5 kHz", 6, stick, ','))
        // everything selected (either direction)
        assertEquals("145,5", pastedFieldText("144.000", 0, 7, "145500000", 6, stick, ','))
        assertEquals("7,1", pastedFieldText("144.000", 7, 0, "7100 kHz", 6, stick, ','))
    }

    @Test fun everythingElseStaysAsTyped() {
        // typing one character, also a space
        assertNull(pastedFieldText("", 0, 0, "1", 6, stick, ','))
        assertNull(pastedFieldText("145.5", 5, 5, "145.5 ", 6, stick, ','))
        assertNull(pastedFieldText("7100", 4, 4, "7100 ", 6, stick, ','))
        assertNull(pastedFieldText("1766", 4, 4, "17660", 6, stick, ','))
        // inserting behind or into what is there
        assertNull(pastedFieldText("145", 3, 3, "1457100 kHz", 6, stick, ','))
        assertNull(pastedFieldText("144.000", 0, 3, "145.500 MHz.000", 6, stick, ','))
        // deleting, also a selection
        assertNull(pastedFieldText("145.500", 7, 7, "145.50", 6, stick, ','))
        assertNull(pastedFieldText("145.500", 3, 7, "145", 6, stick, ','))
        assertNull(pastedFieldText("145.500", 0, 7, "", 6, stick, ','))
        // a pasted number the field reads by itself inside its range
        assertNull(pastedFieldText("144.000", 0, 7, "145.500", 6, stick, ','))
        assertNull(pastedFieldText("", 0, 0, "145.5", 6, stick, ','))
        // no frequency: the field shows its own error
        assertNull(pastedFieldText("", 0, 0, "Kein Signal", 6, stick, ','))
        assertNull(pastedFieldText("", 0, 0, "1.2.3", 6, stick, ','))
    }

    @Test fun pasteUsesTheFieldsRange() {
        // radiosondes 400-406 MHz: "405500" is kHz there
        val sonde = 400_000_000L..406_100_000L
        assertEquals("405,5", pastedFieldText("", 0, 0, "405500", 6, sonde, ','))
        // outside: the first reading, the field says it is outside
        assertEquals("145,5", pastedFieldText("", 0, 0, "145.500 MHz", 6, sonde, ','))
    }

    @Test fun aGroupWithAUnitIsNeverSplit() {
        // French notation above the stick: the range error, not a frequency in range
        assertEquals(2_400_000_000L, stick("2 400 MHz"))
        assertEquals(1_800_000_000L, stick("1 800 MHz"))
        assertEquals(2_400_000_000L, stick("2 400,000 MHz"))
        assertEquals(145_500_000_000L, stick("145 500 MHz"))
        assertEquals(12_446_000_000L, stick("12 446 MHz"))
        // without a unit a group outside the range may still be two numbers
        assertEquals(446_500_000L, stick("4 446.5"))
    }

    @Test fun channelNumberAfterAChannelWordIsNoCandidate() {
        assertEquals(446_000_000L, stick("Kanal 1 446"))
        assertEquals(446_000_000L, stick("Kanal 3 446"))
        assertEquals(156_000_000L, stick("CH 16 156"))
        assertEquals(156_800_000L, stick("Ch. 16 156.800"))
        assertEquals(156_800_000L, stick("Channel 16: 156.800 MHz"))
        // a frequency right after the word is still one
        assertEquals(446_006_250L, stick("Kanal 446.00625"))
    }

    @Test fun bandNamesBareMAndRangesFromZero() {
        assertEquals(7_100_000L, stick("7 MHz-Band 7.100"))
        assertEquals(7_100_000L, stick("7 MHz band 7.100"))
        // only a whole number names a band: one with decimals is a frequency in it
        assertNull(stick("the 433 MHz band"))
        assertEquals(433_920_000L, stick("433.92 MHz band"))
        assertEquals(145_500_000L, stick("145.5 MHz Band 2m"))
        // "Bandbreite" is no band name
        assertEquals(145_500_000L, stick("145.5 MHz Bandbreite 12.5 kHz"))
        // a capital M after decimals is MHz; m/cm mean a band only after a whole number
        assertEquals(145_500_000L, stick("145.5 M"))
        assertEquals(145_500_000L, stick("145.5M"))
        assertEquals(145_500_000L, stick("145.5 m"))
        assertNull(stick("2 m"))
        // a range from 0: the end, never 0 Hz
        assertEquals(30_000_000L, stick("0-30 MHz"))
        assertEquals(30_000_000L, parsePastedFrequency("0-30 MHz"))
        assertNull(stick("0 MHz"))
        // a start outside the range leaves the end (radiosondes 400-406 MHz)
        assertEquals(405_000_000L, parsePastedFrequency("300-405 MHz", 6, 400_000_000L..406_100_000L))
    }

    @Test fun aircraftChannelNameIsReadLiterally() {
        // "118.005" names the 8.33 kHz channel on 118.000 MHz; the text is taken as written
        assertEquals(118_005_000L, stick("118.005"))
        assertEquals(118_005_000L, stick("118.005 MHz"))
    }

    @Test fun longPastesStayFast() {
        stick("145.500 MHz")  // warm-up: regexes and classes loaded
        val texts = listOf(
            (1..34_000).joinToString(" ") { "12" },
            (1..2_600).joinToString("\n") { "2024-01-01 12:30:45 sig 145.5 dB -$it" },
            (1..7_000).joinToString("\n") { "$it;145.500;NFM" },
        )
        for (text in texts) {
            assertTrue("test text of ${text.length} characters", text.length >= 100_000)
            // the best of five: a busy machine can hold up a single run
            val ms = (1..5).minOf {
                val t0 = System.nanoTime()
                stick(text)
                (System.nanoTime() - t0) / 1_000_000
            }
            assertTrue("${text.length} characters took $ms ms", ms < 100)
        }
        // only the start of a long paste is read
        assertEquals(145_500_000L, stick("145.500 MHz " + "x".repeat(100_000)))
        assertNull(stick("x".repeat(3_000) + " 145.500 MHz"))
    }
}
