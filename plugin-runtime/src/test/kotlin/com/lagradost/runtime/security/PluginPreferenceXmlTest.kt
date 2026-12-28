package com.lagradost.runtime.security

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.xml.sax.SAXParseException
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PluginPreferenceXmlTest {
    @TempDir
    lateinit var tempDir: File

    @Test
    fun `normal Android preference XML retains qualified attributes`() {
        val xml = """<PreferenceScreen xmlns:android="http://schemas.android.com/apk/res/android">
            <EditTextPreference android:key="example" android:title="A &amp; B"/>
        </PreferenceScreen>"""
        val doc = PluginPreferenceXml.parse(xml)
        val entry = doc.getElementsByTagName("EditTextPreference").item(0) as org.w3c.dom.Element
        assertEquals("example", entry.getAttribute("android:key"))
        assertEquals("A & B", entry.getAttribute("android:title"))
    }

    @Test
    fun `external and internal entity declarations are rejected`() {
        val sentinel = File(tempDir, "sentinel.txt").apply { writeText("LOCAL_PRIVATE_TEST_SENTINEL") }
        val xml = """<!DOCTYPE PreferenceScreen [<!ENTITY ext SYSTEM "${sentinel.toURI()}">]>
            <PreferenceScreen>&ext;</PreferenceScreen>"""
        assertFailsWith<SAXParseException> { PluginPreferenceXml.parse(xml) }
        assertFailsWith<SAXParseException> {
            PluginPreferenceXml.parse(
                """<!DOCTYPE PreferenceScreen [<!ENTITY a "expanded">]>
                <PreferenceScreen>&a;</PreferenceScreen>""",
            )
        }
    }
}
