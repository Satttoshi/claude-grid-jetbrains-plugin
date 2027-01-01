package dev.claudegrid.compat

import com.intellij.openapi.util.SystemInfo
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.ui.jcef.JBCefAppRequiredArgumentsProvider

class JcefCompatTest : BasePlatformTestCase() {
    fun `test only a Mac is told to decode films without its hardware`() {
        val told = JBCefAppRequiredArgumentsProvider.getProviders().filterIsInstance<FilmsWithoutHardware>().flatMap { it.options }
        assertEquals(if (SystemInfo.isMac) listOf("--disable-accelerated-video-decode") else emptyList<String>(), told)
    }
}
