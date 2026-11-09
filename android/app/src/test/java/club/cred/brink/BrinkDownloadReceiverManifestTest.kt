package club.cred.brink

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test

class BrinkDownloadReceiverManifestTest {
    @Test fun completionReceiverAcceptsTheExternalSystemProviderButRequiresItsSignaturePermission() {
        val manifest = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .flatMap { root -> sequenceOf(File(root, "src/main/AndroidManifest.xml"), File(root, "app/src/main/AndroidManifest.xml"),
                File(root, "android/app/src/main/AndroidManifest.xml")) }.first { it.isFile }
        val document = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(manifest)
        val namespace = "http://schemas.android.com/apk/res/android"
        val receivers = document.getElementsByTagName("receiver")
        val receiver = (0 until receivers.length).map { receivers.item(it) as org.w3c.dom.Element }
            .single { it.getAttributeNS(namespace, "name") == ".BrinkDownloadCompletionReceiver" }
        assertEquals("true", receiver.getAttributeNS(namespace, "exported"))
        assertEquals("android.permission.SEND_DOWNLOAD_COMPLETED_INTENTS", receiver.getAttributeNS(namespace, "permission"))
        val actions = receiver.getElementsByTagName("action")
        assertEquals(listOf("android.intent.action.DOWNLOAD_COMPLETE"), (0 until actions.length).map {
            (actions.item(it) as org.w3c.dom.Element).getAttributeNS(namespace, "name")
        })
        val uses = document.getElementsByTagName("uses-permission")
        assertFalse((0 until uses.length).any { (uses.item(it) as org.w3c.dom.Element)
            .getAttributeNS(namespace, "name") == "android.permission.SEND_DOWNLOAD_COMPLETED_INTENTS" })
    }
}
