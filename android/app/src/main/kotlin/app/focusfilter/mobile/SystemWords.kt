package app.focusfilter.mobile

import android.content.Context
import android.content.res.Resources
import app.focusfilter.core.GuardWords

/**
 * The guarded Settings pages' words in the phone's own language (SUITE-SPEC §10). Read from Settings', the package
 * installer's and Android's own string resources by resource name, so a phone set to German is guarded by the German
 * words; the English ones are always kept too. Read again whenever the phone's language changes.
 */
object SystemWords {
    @Volatile private var cached: Pair<String, GuardWords>? = null

    private val installers = listOf("com.google.android.packageinstaller", "com.android.packageinstaller")
    private val settings = listOf("com.android.settings", "com.google.android.settings")

    fun get(ctx: Context): GuardWords {
        val lang = try { ctx.resources.configuration.locales.toLanguageTags() } catch (e: Exception) { "" }
        cached?.let { if (it.first == lang) return it.second }
        val words = try { GuardWords.ENGLISH + GuardWords.of(read(ctx)) } catch (e: Throwable) { GuardWords.ENGLISH }
        cached = lang to words
        return words
    }

    /** How many words were found in the phone's language, for the Protection health check. */
    fun localCount(ctx: Context): Int = try { read(ctx).values.sumOf { it.size } } catch (e: Throwable) { 0 }

    private fun read(ctx: Context): Map<String, List<String>> {
        val pm = ctx.packageManager
        val res = HashMap<String, Resources?>()
        fun resFor(pkg: String): List<Pair<String, Resources>> {
            val names = when (pkg) { GuardWords.I -> installers; GuardWords.S -> settings; else -> listOf(pkg) }
            return names.mapNotNull { n ->
                val r = res.getOrPut(n) {
                    if (n == "android") Resources.getSystem()
                    else try { pm.getResourcesForApplication(n) } catch (e: Exception) { null }
                }
                r?.let { n to it }
            }
        }
        val out = HashMap<String, List<String>>()
        for ((group, refs) in GuardWords.RESOURCES) {
            val found = ArrayList<String>()
            for ((pkg, name) in refs) for ((n, r) in resFor(pkg)) {
                val id = r.getIdentifier(name, "string", n)
                if (id != 0) try { r.getString(id).takeIf { it.isNotBlank() }?.let { found.add(it) } } catch (e: Exception) { }
            }
            out[group] = found
        }
        return out
    }
}
