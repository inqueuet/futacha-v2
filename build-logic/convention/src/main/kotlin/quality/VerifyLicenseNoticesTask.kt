package quality

import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Phase 14 11-B5: every library the apps package (licensee's artifacts.json) is accounted for in the in-app notices.
 *
 * quality/license-notices.tsv maps `group:artifact` globs to a text the notices source must contain (the entry that
 * covers them). A packaged library no row matches fails (a notice forgotten for a new library), as do a row that
 * matches nothing (a library gone, the row left behind) and a row whose text the notices no longer contain. Rows
 * marked `named=no` are covered only by the general Apache License text and the "individual notices apply" line,
 * not by an entry of their own; the report lists them.
 */
abstract class VerifyLicenseNoticesTask : DefaultTask() {
    /** licensee's artifacts.json of each app's release build. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val artifactReports: ConfigurableFileCollection

    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val noticeTable: RegularFileProperty

    /** The Kotlin source holding the in-app notices (FUTACHA_LICENSE_ASSETS). */
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val noticesSource: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    private class Row(val line: Int, val pattern: String, val notice: String, val named: Boolean) {
        val regex = Regex(pattern.split('*').joinToString(".*") { Regex.escape(it) })
    }

    @TaskAction
    fun verify() {
        val table = noticeTable.get().asFile
        val lines = table.readLines()
        require(lines.firstOrNull() == "pattern\tnotice\tnamed") { "${table.name}: the header must be pattern\\tnotice\\tnamed" }
        val rows = lines.withIndex().drop(1).filter { it.value.isNotBlank() && !it.value.startsWith("# ") }.map { (index, line) ->
            val columns = line.split('\t')
            require(columns.size == 3 && columns.none(String::isBlank)) { "${table.name}:${index + 1} needs 3 tab-separated fields" }
            require(':' in columns[0]) { "${table.name}:${index + 1} pattern must be group:artifact (globs allowed)" }
            require(columns[2] == "yes" || columns[2] == "no") { "${table.name}:${index + 1} named must be yes or no" }
            Row(index + 1, columns[0], columns[1], columns[2] == "yes")
        }
        require(rows.isNotEmpty()) { "${table.name} has no rows" }
        val notices = noticesSource.get().asFile.readText()
        val problems = mutableListOf<String>()
        rows.filter { it.notice !in notices }.forEach {
            problems += "${table.name}:${it.line} the notices do not contain \"${it.notice}\""
        }
        val packaged = artifactReports.files.sortedBy { it.path }.flatMap { file ->
            require(file.isFile) { "Missing licensee report ${file.path}" }
            @Suppress("UNCHECKED_CAST")
            (JsonSlurper().parse(file) as List<Map<String, Any?>>).map { "${it["groupId"]}:${it["artifactId"]}" }
        }.toSortedSet()
        require(packaged.isNotEmpty()) { "The licensee reports list no libraries" }
        val matched = mutableSetOf<Row>()
        val unnamed = sortedSetOf<String>()
        packaged.forEach { coordinate ->
            val row = rows.firstOrNull { it.regex.matches(coordinate) }
            if (row == null) {
                problems += "$coordinate is packaged but no row of ${table.name} covers it: add its notice"
            } else {
                matched += row
                if (!row.named) unnamed += coordinate
            }
        }
        (rows - matched).forEach { problems += "${table.name}:${it.line} ${it.pattern} matches no packaged library" }
        report.get().asFile.apply { parentFile.mkdirs() }.writeText(
            "packaged libraries: ${packaged.size}\nwithout an entry of their own (Apache text only):\n" +
                unnamed.joinToString("") { "  $it\n" }
        )
        if (problems.isNotEmpty()) throw IllegalStateException(problems.joinToString("\n"))
    }
}
