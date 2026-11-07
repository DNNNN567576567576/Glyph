package app.glyph.reader.epub

import android.content.Context
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.toUrl
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File

/** Opens an EPUB with Readium; null if it cannot be read. */
suspend fun openEpub(ctx: Context, file: File): Publication? {
    val http = DefaultHttpClient()
    val retriever = AssetRetriever(ctx.contentResolver, http)
    val opener = PublicationOpener(DefaultPublicationParser(ctx, http, retriever, null))
    val asset = retriever.retrieve(file.toUrl(false)).getOrNull() ?: return null
    return opener.open(asset, allowUserInteraction = false).getOrNull()
}
