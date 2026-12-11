package kr.chatbrief.mobile

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import kotlinx.coroutines.delay

/** All child URIs are derived from the directory the user approved in the system picker. */
internal object DriveFolder {
    const val name = "톡플러그인"
    private const val oldFolderName = "대화노트"
    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)

    suspend fun openFeed(resolver: ContentResolver, tree: Uri, filename: String, currentFileId: String?): Uri {
        require(DocumentsContract.isTreeUri(tree))
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val rootName = resolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            check(it.moveToFirst())
            it.getString(0)
        } ?: error("Drive 폴더를 열지 못했습니다.")
        val folder = if (rootName == name || rootName == oldFolderName) root else {
            val folders = children(resolver, tree, root).filter { it.name == name || it.name == oldFolderName }
            // A previous installation may have selected the parent of its original feed.
            if (currentFileId != null) {
                for (legacy in folders.filter { it.name == oldFolderName && it.mime == Document.MIME_TYPE_DIR }) {
                    val oldFolder = DocumentsContract.buildDocumentUriUsingTree(tree, legacy.id)
                    if (children(resolver, tree, oldFolder).any { it.id == currentFileId && it.mime != Document.MIME_TYPE_DIR })
                        return DocumentsContract.buildDocumentUriUsingTree(tree, currentFileId)
                }
            }
            findOrCreate(resolver, tree, root, folders, name, Document.MIME_TYPE_DIR)
        }
        return findOrCreate(resolver, tree, folder, children(resolver, tree, folder), filename, "application/json", currentFileId)
    }

    private fun findOrCreate(resolver: ContentResolver, tree: Uri, parent: Uri, entries: List<DriveChild>, name: String, type: String, currentFileId: String? = null): Uri {
        val existing = existingDriveChild(entries, name, type, currentFileId)
        if (existing != null) return DocumentsContract.buildDocumentUriUsingTree(tree, existing)
        return DocumentsContract.createDocument(resolver, parent, type, name)
            ?: error("Drive에 항목을 만들지 못했습니다.")
    }

    private suspend fun children(resolver: ContentResolver, tree: Uri, parent: Uri): List<DriveChild> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        repeat(8) { attempt ->
            val matches = mutableListOf<DriveChild>()
            val loading = resolver.query(children, columns, null, null, null)?.use { c ->
                require(c.extras.getString(DocumentsContract.EXTRA_ERROR).isNullOrBlank()) { "Drive 폴더 목록을 읽지 못했습니다." }
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    matches.add(DriveChild(id, c.getString(1), c.getString(2)))
                }
                c.extras.getBoolean(DocumentsContract.EXTRA_LOADING)
            } ?: error("Drive 폴더를 읽지 못했습니다.")
            if (!loading) return matches
            if (attempt < 7) delay(500L)
        }
        throw IllegalArgumentException("Drive가 폴더를 불러오는 중입니다. 잠시 후 다시 연결하세요.")
    }
}

internal data class DriveChild(val id: String, val name: String, val mime: String)

internal fun existingDriveChild(children: List<DriveChild>, name: String, type: String, currentFileId: String?): String? {
    children.firstOrNull { it.id == currentFileId && it.mime != Document.MIME_TYPE_DIR }?.let { return it.id }
    val named = children.filter { it.name == name }
    require(named.size <= 1) { "같은 이름의 항목이 여러 개입니다. 새 파일을 만들거나 다른 폴더를 선택하세요." }
    val existing = named.singleOrNull() ?: return null
    require(existing.mime == type) { "같은 이름의 다른 항목이 있습니다. 새 파일을 만들거나 다른 폴더를 선택하세요." }
    return existing.id
}
