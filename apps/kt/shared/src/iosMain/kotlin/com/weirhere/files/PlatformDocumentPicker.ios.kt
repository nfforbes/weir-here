package com.weirhere.files

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.weirhere.model.PickedFilePayload
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIModalPresentationFormSheet
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UniformTypeIdentifiers.UTType
import platform.darwin.NSObject
import platform.posix.memcpy

private val RESUME_CONTENT_TYPES =
    listOf(
        "com.adobe.pdf",
        "com.microsoft.word.doc",
        "org.openxmlformats.wordprocessingml.document",
        "public.plain-text",
        "public.rtf",
        "public.data",
    )

@Composable
actual fun rememberDocumentPicker(
    onPicked: (PickedFilePayload) -> Unit,
    onCancelled: () -> Unit,
    onError: (String) -> Unit,
): () -> Unit {
    val pickedState = rememberUpdatedState(onPicked)
    val cancelledState = rememberUpdatedState(onCancelled)
    val errorState = rememberUpdatedState(onError)
    val host = remember { IosDocumentPickerHost() }
    return remember(host) {
        {
            host.present(
                onPicked = { pickedState.value(it) },
                onCancelled = { cancelledState.value() },
                onError = { errorState.value(it) },
            )
        }
    }
}

private class IosDocumentPickerHost {
    private var delegate: DocumentPickerDelegate? = null

    fun present(
        onPicked: (PickedFilePayload) -> Unit,
        onCancelled: () -> Unit,
        onError: (String) -> Unit,
    ) {
        val presenter = topViewController()
        if (presenter == null) {
            onError("Unable to open the Files picker. Try again.")
            return
        }

        val types = RESUME_CONTENT_TYPES.mapNotNull { UTType.typeWithIdentifier(it) }
        if (types.isEmpty()) {
            onError("This device cannot open a document picker.")
            return
        }

        val picker =
            UIDocumentPickerViewController(
                forOpeningContentTypes = types,
                asCopy = true,
            )
        picker.allowsMultipleSelection = false
        picker.modalPresentationStyle = UIModalPresentationFormSheet

        val nextDelegate =
            DocumentPickerDelegate(
                onPicked = onPicked,
                onCancelled = onCancelled,
                onError = onError,
                onFinished = { delegate = null },
            )
        delegate = nextDelegate
        picker.delegate = nextDelegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }
}

private class DocumentPickerDelegate(
    private val onPicked: (PickedFilePayload) -> Unit,
    private val onCancelled: () -> Unit,
    private val onError: (String) -> Unit,
    private val onFinished: () -> Unit,
) : NSObject(), UIDocumentPickerDelegateProtocol {
    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>,
    ) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL
        if (url == null) {
            onError("No file was selected.")
            onFinished()
            return
        }
        runCatching { readPickedFile(url) }
            .onSuccess(onPicked)
            .onFailure { e -> onError(e.message ?: "Could not read the selected file.") }
        onFinished()
    }

    override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) {
        onCancelled()
        onFinished()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun readPickedFile(url: NSURL): PickedFilePayload {
    val accessing = url.startAccessingSecurityScopedResource()
    try {
        val path = url.path ?: throw IllegalStateException("Could not read the selected file.")
        val data =
            NSFileManager.defaultManager.contentsAtPath(path)
                ?: NSData.create(contentsOfFile = path)
                ?: throw IllegalStateException("Could not read the selected file.")
        val fileName = path.substringAfterLast('/').takeIf { it.isNotBlank() } ?: "resume.pdf"
        return PickedFilePayload(
            fileName = fileName,
            bytes = data.toByteArray(),
            contentType = mimeForFileName(fileName),
        )
    } finally {
        if (accessing) url.stopAccessingSecurityScopedResource()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size == 0) return ByteArray(0)
    return ByteArray(size).also { bytes ->
        bytes.usePinned { pinned ->
            memcpy(pinned.addressOf(0), this.bytes, this.length)
        }
    }
}

private fun mimeForFileName(fileName: String): String {
    return when (fileName.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "txt" -> "text/plain"
        "rtf" -> "application/rtf"
        else -> "application/octet-stream"
    }
}

private fun topViewController(): UIViewController? {
    val window = keyWindow() ?: return null
    var current = window.rootViewController ?: return null
    while (true) {
        val presented = current.presentedViewController ?: break
        current = presented
    }
    return current
}

private fun keyWindow(): UIWindow? {
    val scenes = UIApplication.sharedApplication.connectedScenes
    for (scene in scenes) {
        val windowScene = scene as? UIWindowScene ?: continue
        val windows = windowScene.windows
        for (window in windows) {
            val uiWindow = window as? UIWindow ?: continue
            if (uiWindow.isKeyWindow()) return uiWindow
        }
        val first = windows.firstOrNull() as? UIWindow
        if (first != null) return first
    }
    @Suppress("DEPRECATION")
    return UIApplication.sharedApplication.keyWindow
}
