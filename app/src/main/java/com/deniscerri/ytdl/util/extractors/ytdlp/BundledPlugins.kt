package com.deniscerri.ytdl.util.extractors.ytdlp

import android.content.Context
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.util.FileUtil

/**
 * The yt-dlp options that load the plugins bundled with the app and turn on the one every run needs:
 * RemoveCutoffYoutubeFormats (youtubecutoff.py) drops the YouTube links that stop after about a minute,
 * before yt-dlp picks formats, so neither a download nor the list of formats offers them.
 * Extractor plugins need no option of their own: --plugin-dirs is enough for yt-dlp to use them, as with
 * youtubevisitor.py, which answers YouTube's "Sign in to confirm you're not a bot" by trying again as a new visitor
 */
fun bundledPluginOptions(context: Context): List<Pair<String, String>> = listOf(
    "--plugin-dirs" to FileUtil.getBundledYTDLPPluginsPath(context),
    "--use-postprocessor" to "RemoveCutoffYoutubeFormats:when=pre_process",
)

fun YTDLRequest.addBundledPlugins(context: Context): YTDLRequest = apply {
    bundledPluginOptions(context).forEach { (option, argument) -> addOption(option, argument) }
}
