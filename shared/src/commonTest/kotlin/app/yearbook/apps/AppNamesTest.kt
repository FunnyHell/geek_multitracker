package app.yearbook.apps

import kotlin.test.Test
import kotlin.test.assertEquals

class AppNamesTest {
    @Test fun versionsAndBitnessIgnored() {
        assertEquals(AppNames.key("Audacity 3.7.3"), AppNames.key("Audacity 3.7.4"))
        assertEquals("audacity", AppNames.key("Audacity 3.7.3"))
        assertEquals("7 zip", AppNames.key("7-Zip 24.08 (x64)"))
        assertEquals("cpuid cpu z msi", AppNames.key("CPUID CPU-Z MSI 2.09"))
        assertEquals("apache tomcat tomcat9", AppNames.key("Apache Tomcat 9.0 Tomcat9 (remove only)"))
        assertEquals("ведьмак 3 дикая охота", AppNames.key("Ведьмак 3: Дикая Охота".replace(":", "")))
    }
}
