package io.github.wuttttta.fastlearn

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** The text of a file, in pages so that a long one can be used in part. [unit] is "page" or "part". */
class Draft(val name: String, val pages: List<String>, val unit: String) {

    /** The text of pages [from] to [to], counted from 1. */
    fun text(from: Int = 1, to: Int = pages.size): String {
        val chosen = (from.coerceAtLeast(1)..to.coerceAtMost(pages.size))
        return if (unit == "page") {
            chosen.joinToString("\n\n") { "[page $it]\n${pages[it - 1]}" }
        } else {
            chosen.joinToString("") { pages[it - 1] }
        }
    }

    /** The last page that still fits into [room] when starting at [from]; 0 if not even that one does. */
    fun lastThatFits(from: Int, room: Int): Int {
        var last = 0
        var used = 0
        for (page in from.coerceAtLeast(1)..pages.size) {
            used += text(page, page).length + 2
            if (used > room) break
            last = page
        }
        return last
    }

    companion object {
        /** Cuts plain text into parts of about a page, at line ends where possible. */
        fun ofText(name: String, text: String): Draft {
            val parts = mutableListOf<String>()
            var at = 0
            while (at < text.length) {
                val limit = minOf(at + PART, text.length)
                val end = if (limit == text.length) limit else text.lastIndexOf('\n', limit).takeIf { it > at }?.plus(1) ?: limit
                parts += text.substring(at, end)
                at = end
            }
            return Draft(name, parts, "part")
        }

        private const val PART = 3000
    }
}

/** The reason in words for the user. */
class Unreadable(message: String) : Exception(message)

/** Gets the text out of PDF, Word and text files, on the phone itself. */
object MaterialReader {

    /** Slow: not for the main thread. [progress] is told the page being read and how many there are. */
    fun read(context: Context, uri: Uri, progress: (Int, Int) -> Unit = { _, _ -> }): Draft {
        val copy = File.createTempFile("material", null, context.cacheDir) // a PDF has to be a real file to be opened
        try {
            val name = nameOf(context, uri)
            try {
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("no stream")
                input.use { from ->
                    copy.outputStream().use { to ->
                        val chunk = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = from.read(chunk)
                            if (n < 0) break
                            total += n
                            if (total > LARGEST) throw Unreadable("This file is larger than ${LARGEST shr 20} MB, which is too big for Fastlearn.")
                            to.write(chunk, 0, n)
                        }
                    }
                }
            } catch (e: IOException) {
                throw Unreadable("The file could not be opened.")
            } catch (e: SecurityException) {
                throw Unreadable("Android did not let Fastlearn open this file.")
            }
            return when (kindOf(copy)) {
                Kind.PDF -> pdf(name, copy, progress)
                Kind.WORD -> Draft.ofText(name, wordText(copy))
                Kind.TEXT -> Draft.ofText(name, decode(copy.readBytes()))
                Kind.OTHER -> throw Unreadable("Fastlearn can read PDF, Word (.docx) and text files, but not this one.")
            }.also {
                if (it.pages.all(String::isBlank)) throw Unreadable("There is no text in this file.")
            }
        } finally {
            copy.delete()
        }
    }

    private fun nameOf(context: Context, uri: Uri): String {
        val named = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
        return named ?: uri.lastPathSegment ?: "File"
    }

    private fun pdf(name: String, file: File, progress: (Int, Int) -> Unit): Draft {
        if (Build.VERSION.SDK_INT < 35) throw Unreadable("Reading PDFs needs Android 15 or later. You can still paste text.")
        val pages = try {
            PdfRenderer(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
                List(pdf.pageCount) { number ->
                    progress(number + 1, pdf.pageCount)
                    pdf.openPage(number).use { page -> page.textContents.joinToString("\n") { it.text }.trim() }
                }
            }
        } catch (e: SecurityException) {
            throw Unreadable("This PDF is protected with a password.")
        } catch (e: IOException) {
            throw Unreadable("This PDF is damaged or not a real PDF.")
        }
        if (pages.sumOf { it.length } < pages.size * FEWEST_PER_PAGE) {
            throw Unreadable("This PDF holds only pictures of pages, no text, so Fastlearn can't read it. Claude can still see the pages while they are on your screen.")
        }
        return Draft(name, pages, "page")
    }

    enum class Kind { PDF, WORD, TEXT, OTHER }

    /** Goes by the content: names and types given by other apps are often wrong. */
    fun kindOf(file: File): Kind {
        val start = file.inputStream().use { it.readNBytes(4096) }
        val head = String(start, Charsets.ISO_8859_1)
        return when {
            "%PDF-" in head.take(1024) -> Kind.PDF
            head.startsWith("PK") -> try {
                ZipFile(file).use { if (it.getEntry(WORD_TEXT) != null) Kind.WORD else Kind.OTHER }
            } catch (e: IOException) {
                Kind.OTHER
            }
            start.any { it == 0.toByte() } -> Kind.OTHER
            else -> Kind.TEXT
        }
    }

    fun wordText(file: File): String {
        val xml = ZipFile(file).use { zip ->
            zip.getInputStream(zip.getEntry(WORD_TEXT)).use { String(it.readNBytes(LARGEST_XML), Charsets.UTF_8) }
        }
        val out = StringBuilder()
        for (m in Regex("""<w:t(?:\s[^>]*)?>([^<]*)</w:t>|<w:(tab|br|cr)\b[^>]*/>|(</w:p>)""").findAll(xml)) {
            when {
                m.groupValues[3].isNotEmpty() -> out.append('\n')
                m.groupValues[2] == "tab" -> out.append('\t')
                m.groupValues[2].isNotEmpty() -> out.append('\n')
                else -> out.append(m.groupValues[1])
            }
        }
        return out.toString().replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
    }

    fun decode(bytes: ByteArray): String {
        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        return if ('\uFFFD' in text) String(bytes, charset("windows-1252")) else text
    }

    private const val LARGEST = 100L shl 20
    private const val LARGEST_XML = 40 shl 20
    private const val FEWEST_PER_PAGE = 25
    private const val WORD_TEXT = "word/document.xml"
}
