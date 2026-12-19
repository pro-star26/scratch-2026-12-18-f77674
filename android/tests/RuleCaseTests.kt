import app.focusfilter.core.*
import java.io.File

/**
 * One rule language (SUITE-SPEC §9): the Pixel grammar is the reference, and every tool's tests run every file in
 * suite-tests/rules/ ([{"line": "...", "ok": true, "means": "..."}]). A line with ok true must load here; ok false
 * must be refused (only for lines that are wrong on every device, like a rule with no target). "Load" means what
 * the Mac and the extension mean: run here, or kept and shown as "Not on this device" (a website line, say).
 */
fun ruleCaseDir(): File? = listOf("suite-tests/rules", "../suite-tests/rules").map { File(it) }.firstOrNull { it.isDirectory }

/** The editor takes it (what ok: false is checked against). */
fun ruleCaseLoads(line: String): Boolean = RuleText.parseAll(listOf(line)).last().parsed !is RuleText.Parsed.Error

/** A synced rules file keeps it: run here, or kept as "Not on this device" (what ok: true is checked against). */
fun ruleCaseKept(line: String): Boolean = RulesMerge.kind(line) != RulesMerge.Kind.BAD

/** Lines wrong on every device: each tool must refuse them. */
val badRuleLines = listOf(
    "block" to "a block with nothing to block",
    "limit instagram" to "a limit with no time",
    "lock 25:00-07:00" to "a time that doesn't exist",
    "session" to "a focus session with no name or length",
    "block instagram when" to "a condition with nothing after when"
)

/** Writes suite-tests/rules/android.json from the manual's examples. Run with WRITE_RULE_CASES=1. */
fun writeAndroidRuleCases() {
    val dir = ruleCaseDir() ?: File("suite-tests/rules").also { it.mkdirs() }
    val good = RuleManual.examples.filter { ruleCaseLoads(it) }.distinct()
    val cases = good.map { line ->
        val means = (if (line.startsWith("#")) "a paused rule: kept, does nothing" else if (line.startsWith("define ")) "names a condition for other rules to use" else null) ?: Plain.describe(line) ?: RuleManual.text.lines().map { it.trim() }.firstOrNull { it.startsWith(line) && it.length > line.length + 3 }
            ?.removePrefix(line)?.trim()?.trimStart('-', '—', ':', ' ')?.takeIf { it.isNotBlank() } ?: "an example from the manual"
        linkedMapOf("line" to line, "ok" to true, "means" to means)
    } + badRuleLines.map { (line, why) -> linkedMapOf("line" to line, "ok" to false, "means" to why) }
    val text = "[\n" + cases.joinToString(",\n") { "  " + Json.stringify(it) } + "\n]\n"
    File(dir, "android.json").writeText(text)
    println("wrote ${cases.size} cases to ${File(dir, "android.json").path}")
}

fun ruleCaseTests() {
    if (System.getenv("WRITE_RULE_CASES") == "1") writeAndroidRuleCases()
    for ((line, _) in badRuleLines) check("rule cases: refused everywhere: $line", !ruleCaseLoads(line))
    check("rule cases: every Pixel example runs here, none only kept", RuleManual.examples.all { RulesMerge.kind(it, RuleManual.examples) == RulesMerge.Kind.HERE || it.startsWith("#") })
    val dir = ruleCaseDir()
    check("rule cases: suite-tests/rules exists", dir != null)
    val files = dir?.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
    check("rule cases: android.json is there", files.any { it.name == "android.json" })
    for (f in files) {
        val list = try { Json.parse(f.readText()) as? List<*> } catch (e: Exception) { null }
        check("rule cases: ${f.name} is a list of cases", list != null)
        var n = 0
        for (c in list.orEmpty()) {
            val m = c as? Map<*, *>
            val line = m?.get("line") as? String
            val ok = m?.get("ok") as? Boolean
            if (m == null || line == null || ok == null) { check("rule cases: ${f.name} case ${n + 1} has line and ok", false); continue }
            n++
            check("rule cases: ${f.name}: " + (if (ok) "kept" else "refused") + ": $line", if (ok) ruleCaseKept(line) else !ruleCaseLoads(line))
        }
        check("rule cases: ${f.name} has cases", n > 0)
    }
}
