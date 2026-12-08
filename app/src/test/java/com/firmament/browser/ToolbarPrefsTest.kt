package com.firmament.browser

import org.junit.Assert.assertEquals
import org.junit.Test

class ToolbarPrefsTest {
    private val known = setOf("back", "forward", "home", "keys", "screen", "bookmarks")

    @Test fun defaultsPutTheAddressBarFirstWhenNothingIsSaved() {
        assertEquals(listOf("@", "back", "forward"),
            ToolbarPrefs.navLayout(null, "back,forward", "@", known, emptySet()))
    }

    @Test fun extraBarButtonsStayOffTheNavBar() {
        assertEquals(listOf("back", "@", "forward"),
            ToolbarPrefs.navLayout("back,keys,@,forward", "back", "@", known, setOf("keys")))
    }

    @Test fun unknownAndDuplicateIdsAreDropped() {
        assertEquals(listOf("@", "back"),
            ToolbarPrefs.navLayout("back,nope,back", "", "@", known, emptySet()))
    }

    @Test fun extraLayoutUsesTheDefaultOnlyWhenNothingIsSaved() {
        assertEquals(listOf("keys", "screen"), ToolbarPrefs.extraLayout(null, "keys,screen", known))
        assertEquals(emptyList<String>(), ToolbarPrefs.extraLayout("", "keys,screen", known))
    }

    @Test fun extraLayoutKeepsOrderAndDropsJunk() {
        assertEquals(listOf("screen", "keys"), ToolbarPrefs.extraLayout("screen,bogus,keys,screen", "", known))
    }
}
