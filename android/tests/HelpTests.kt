import app.focusfilter.core.*
import java.io.File

/** The screens' source, read so the tests can check what the info icons and More links use. */
fun uiSources(): List<File> {
    val dirs = listOf("android/app/src/main/kotlin/app/focusfilter/mobile", "app/src/main/kotlin/app/focusfilter/mobile")
    val d = dirs.map { File(it) }.firstOrNull { it.isDirectory } ?: return emptyList()
    return d.listFiles { f -> f.name.endsWith(".kt") }?.toList().orEmpty()
}

fun helpKeyTests() {
    check("help keys: some exist", HelpTexts.all.isNotEmpty())
    for ((k, e) in HelpTexts.all) {
        check("help key $k: has a title", e.title.isNotBlank())
        check("help key $k: has text", e.text.isNotBlank())
        check("help key $k: one sentence of at most ${HelpTexts.FIRST_MAX} characters, then More", HelpTexts.fits(e.text), HelpText.split(e.text).first.length.toString())
    }
    check("help: an unknown key has no text (so it gets no icon)", HelpTexts.entry("no-such-key") == null && HelpTexts.text("no-such-key") == "")

    val src = uiSources()
    check("help: the screens' source is found", src.isNotEmpty())
    val used = HashSet<String>()
    val keyUse = Regex("""\bhelp\(\s*"([^"]+)"\s*\)|\bhelp\s*=\s*"([^"]+)"""")
    for (f in src) for (m in keyUse.findAll(f.readText())) used.add(m.groupValues[1].ifEmpty { m.groupValues[2] })
    check("help: the screens use some keys", used.size >= 10, used.toString())
    for (k in used.sorted()) check("help: key \"$k\" used by an info icon or More link has text", HelpTexts.text(k).isNotBlank())
    for (k in HelpTexts.all.keys) check("help: key \"$k\" is used somewhere", k in used)

    // Every literal footer note follows the same rule: a first sentence of at most 140 characters (the rest goes behind More).
    val footerLit = Regex("""footer\(\s*"((?:[^"\\]|\\.)*)"""")
    for (f in src) for (m in footerLit.findAll(f.readText())) {
        val text = m.groupValues[1]
        if (text.contains("\${") || text.contains('$')) continue
        check("help: note in ${f.name} starts with a short sentence: " + text.take(40), HelpText.split(text).first.length <= HelpTexts.FIRST_MAX, HelpText.split(text).first.length.toString())
    }
}
