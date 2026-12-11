package kr.chatbrief.mobile

import android.provider.DocumentsContract.Document
import org.junit.Assert.*
import org.junit.Test

class DriveFolderTest {
    private val directory = Document.MIME_TYPE_DIR
    private val folder = DriveChild("folder-1", "톡플러그인", directory)

    @Test fun newlyCreatedDriveItemsUseTheProductName() {
        assertEquals("톡플러그인", DriveFolder.name)
        assertEquals("톡플러그인-0123456789ab.json", DriveLink.filename("0123456789abcdef"))
        val body = driveDocument(emptyList(), 0L, "fixture", null).bytes.toString(Charsets.UTF_8)
        assertEquals("톡플러그인 · 받은 카톡", body.lineSequence().first())
    }

    @Test fun createsMissingFolderAndReusesUniqueFolder() {
        assertNull(existingDriveChild(emptyList(), folder.name, directory, null))
        assertEquals(folder.id, existingDriveChild(listOf(folder), folder.name, directory, null))
    }

    @Test fun keepsExistingFeedByDocumentIdWhenSelectingItsFolder() {
        val previous = DriveChild("existing-feed", "이전 이름.json", "application/json")
        assertEquals(previous.id, existingDriveChild(listOf(previous), "새 파일.json", previous.mime, previous.id))
        assertNull(existingDriveChild(listOf(previous), "새 파일.json", previous.mime, "different-file"))
    }

    @Test fun refusesDuplicateFoldersAndNameCollisions() {
        assertThrows(IllegalArgumentException::class.java) {
            existingDriveChild(listOf(folder, folder.copy(id = "other")), folder.name, directory, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            existingDriveChild(listOf(folder.copy(mime = "text/plain")), folder.name, directory, null)
        }
    }
}
