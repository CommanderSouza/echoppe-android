package local.echoppe.android

import org.junit.Test
import kotlin.test.assertEquals

class HelperTest {
    @Test
    fun saysWhatWentWrong() {
        assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected", Helper.complaint("Failure [INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected]\n"))
        assertEquals("Unknown package: x", Helper.complaint("\nException occurred while executing 'uninstall':\njava.lang.IllegalArgumentException: Unknown package: x\n\tat a.b"))
        assertEquals("Success", Helper.complaint("Success"))
    }

    @Test
    fun handsOverAFile() {
        assertEquals(0 to "apk", Helper.output("cat", input = "apk".byteInputStream()))
        assertEquals(3, Helper.output("sh", "-c", "exit 3", input = ByteArray(1 shl 20).inputStream()).first)
    }
}
