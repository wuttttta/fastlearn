package io.github.wuttttta.fastlearn

import java.security.MessageDigest

/**
 * Brings the subjects on the phone and on the website to the same state. The phone always takes over
 * the website's changes first and then sends its own, so a repeat after a lost answer does no harm.
 */
class Sync(private val subjects: Subjects, private val site: Site) {

    /** All subjects: new ones on either side appear on the other. */
    fun everything() {
        synchronized(turn) {
            val doomed = subjects.deleted()
            val (doomedThere, left) = site.subjects().partition { it.id in doomed }
            for (remote in doomedThere) ignoringGone { site.delete(remote.id) }
            for (remote in doomed) subjects.deletionSent(remote)
            for (subject in subjects.all()) {
                val remote = subjects.link(subject.id)?.remote ?: continue
                // Deleted on the website. The phone keeps its copy, but doesn't bring it back there by itself.
                if (left.none { it.id == remote }) subjects.unlink(subject.id, apart = true)
            }
            val joined = subjects.all().mapNotNull { subjects.link(it.id)?.remote }
            for (remote in left.filter { it.id !in joined }) {
                val same = subjects.all().firstOrNull {
                    subjects.link(it.id) == null && !it.apart && it.name.trim().equals(remote.name.trim(), ignoreCase = true)
                }
                subjects.join(same?.id ?: subjects.create(remote.name), remote.id)
            }
            for (subject in subjects.all()) if (!subject.apart) exchange(subject.id)
        }
    }

    /** One subject, both ways. */
    fun exchange(id: String) {
        synchronized(turn) {
            val subject = subjects.get(id) ?: return
            if (subject.apart) return
            if (subjects.link(id) == null) {
                subjects.join(id, site.create(subject.name, subjects.creationKey(id)).id)
            }
            repeat(ROUNDS) {
                pull(id, 0)
                if (!push(id)) return
            }
            pull(id, 0)
        }
    }

    /** Takes over what changed on the website, waiting up to [wait] seconds for it. True if there was something. */
    fun pull(id: String, wait: Int): Boolean {
        val link = subjects.link(id) ?: return false
        val got = try {
            site.subject(link.remote, link.rev, wait)
        } catch (e: SiteTrouble) {
            // Asking for the list tells a deleted subject from a website that has its notes turned off.
            if (e.why == SiteTrouble.Why.GONE && site.subjects().none { it.id == link.remote }) subjects.unlink(id, apart = true)
            throw e
        }
        if (got == null) return false
        subjects.receive(id, got)
        return true
    }

    /** Sends what changed on the phone. False when there was nothing to send. */
    private fun push(id: String): Boolean {
        val remote = subjects.link(id)?.remote ?: return false
        var sent = false
        subjects.newName(id)?.let {
            site.rename(remote, it)
            subjects.nameSent(id, it)
            sent = true
        }
        for (page in subjects.removedPages(id)) {
            ignoringGone { site.removePage(remote, page) }
            subjects.removalSent(id, page)
            sent = true
        }
        for (kind in Page.entries) {
            val page = subjects.state(id, kind) ?: continue
            if (page.text == page.site) continue
            sent = true
            val start = page.site + "\n\n"
            if (page.site.isNotBlank() && page.text.startsWith(start)) {
                // Goes in even while someone is typing on the website.
                val more = page.text.removePrefix(start)
                site.append(remote, page.id, more, digest("$remote ${page.id} ${page.rev} $more"))
            } else {
                when (val result = site.write(remote, page.id, page.rev, page.text)) {
                    is Written.Saved -> subjects.sent(id, kind, page.text, result.rev)
                    is Written.Newer -> subjects.receivePage(id, kind, result.page)
                }
            }
        }
        // Last, because they may turn out to be too long for the website.
        for (new in subjects.newMaterials(id)) {
            val page = site.addPage(remote, new.name, new.text, new.key)
            subjects.materialSent(id, new.id, page.id, page.rev)
            sent = true
        }
        return sent
    }

    private fun ignoringGone(action: () -> Unit) = try {
        action()
    } catch (e: SiteTrouble) {
        if (e.why != SiteTrouble.Why.GONE) throw e else Unit
    }

    private fun digest(text: String) =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)

    private companion object {
        const val ROUNDS = 4
        /** One exchange at a time in the whole app. */
        val turn = Any()
    }
}
