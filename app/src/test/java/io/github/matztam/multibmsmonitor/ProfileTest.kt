package io.github.matztam.multibmsmonitor

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileTest {
    @Test fun `opens the profile whose batteries are here`() {
        assertEquals(1, chooseProfile(0, listOf(0, 3)))
        assertEquals(2, chooseProfile(0, listOf(0, 1, 2)))
    }

    @Test fun `stays with the current one if any of its batteries is here`() {
        assertEquals(0, chooseProfile(0, listOf(1, 3)))
    }

    @Test fun `stays if nothing is here`() {
        assertEquals(1, chooseProfile(1, listOf(0, 0)))
    }

    @Test fun `profiles survive saving`() {
        val saved = listOf(
            SavedProfile("Boat", listOf(SavedBattery("A", "1", BmsType.JK, "Battery 1"))),
            SavedProfile("Camper", listOf(SavedBattery("B", "2", BmsType.DALY, "Left"), SavedBattery("C", "3", BmsType.JBD, "Right"))),
            SavedProfile("Empty", emptyList()),
        )
        assertEquals(saved, Storage.read(Storage.write(saved), null, "x"))
    }

    @Test fun `takes over the list of version 1_2`() {
        val old = """[{"address":"C8:47:80:00:00:01","serial":"123","name":"Akku 1"}]"""
        assertEquals(
            listOf(SavedProfile("Profil 1", listOf(SavedBattery("C8:47:80:00:00:01", "123", BmsType.JK, "Akku 1")))),
            Storage.read(null, old, "Profil 1"),
        )
        assertEquals(emptyList<SavedProfile>(), Storage.read(null, null, "x"))
    }
}
