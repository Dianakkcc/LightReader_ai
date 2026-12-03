package com.lightreader

import android.content.Intent
import android.net.Uri

/** 从系统打开/分享提取文件；兼容只填 ClipData 的文件管理器，忽略网页和纯文本分享。 */
internal object IncomingFiles {
    @Suppress("DEPRECATION")
    fun from(intent: Intent): List<Uri> {
        if (intent.action !in listOf(Intent.ACTION_VIEW, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) return emptyList()
        val candidates = mutableListOf<Uri>()
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let(candidates::add)
        if (intent.action == Intent.ACTION_SEND) {
            (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.let(candidates::add)
        }
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            candidates.addAll(intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty())
        }
        intent.clipData?.let { clip ->
            repeat(clip.itemCount) { clip.getItemAt(it).uri?.let(candidates::add) }
        }
        return candidates.filter { it.scheme == "content" || it.scheme == "file" }.distinct()
    }
}
