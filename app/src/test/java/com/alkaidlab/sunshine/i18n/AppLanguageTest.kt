package com.alkaidlab.sunshine.i18n

import org.junit.Assert.*
import org.junit.Test

class AppLanguageTest {
    @Test fun parsesRegionalTagsAndUnknownValues() {
        assertEquals(AppLanguage.CHINESE, AppLanguage.fromTag("zh-Hans-CN"))
        assertEquals(AppLanguage.ENGLISH, AppLanguage.fromTag("en-GB"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag(""))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromTag("fr"))
    }
    @Test fun forcedLanguageIgnoresSystemWhileDefaultFollowsChineseOrEnglish() {
        assertFalse(AppLanguage.CHINESE.usesEnglish("en"))
        assertTrue(AppLanguage.ENGLISH.usesEnglish("zh"))
        assertFalse(AppLanguage.SYSTEM.usesEnglish("zh"))
        assertTrue(AppLanguage.SYSTEM.usesEnglish("en"))
        assertTrue(AppLanguage.SYSTEM.usesEnglish("de"))
    }
}
