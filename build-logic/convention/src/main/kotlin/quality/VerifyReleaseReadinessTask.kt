package quality

import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

/**
 * Fails unless every required emulator, simulator, and physical-device cell passed for the current commit. Phase 14
 * 11-B4: moved from the root build script into this typed task; git runs through Gradle's ExecOperations instead of
 * a hand-written ProcessBuilder (same rules: a failing git fails the check, only stdout is the result).
 */
abstract class VerifyReleaseReadinessTask : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val matrixFile: RegularFileProperty

    /** -PreleaseEvidenceFile=<results.tsv>, relative to the repository. */
    @get:Input @get:Optional
    abstract val releaseEvidenceFile: Property<String>

    @get:Internal
    abstract val repositoryRootDirectory: DirectoryProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun verify() {
        val resultsPath = releaseEvidenceFile.orNull?.takeIf { it.isNotEmpty() }
        require(resultsPath != null) {
            "Missing -PreleaseEvidenceFile=<results.tsv>; release readiness cannot be inferred from unit tests"
        }
        val repositoryRoot: File = repositoryRootDirectory.get().asFile
        val resultsFile = repositoryRoot.resolve(resultsPath)
        require(resultsFile.isFile) { "Release evidence file does not exist: ${resultsFile.path}" }
        val requiredIds = matrixFile.get().asFile.readLines().drop(1).filter { it.isNotBlank() }
            .map { it.substringBefore('\t') }.toSet()
        val rows = resultsFile.readLines().filter { it.isNotBlank() }
        require(rows.firstOrNull() == "matrix_id\tbuild_sha\tresult\tevidence") {
            "Release evidence header must be: matrix_id\\tbuild_sha\\tresult\\tevidence"
        }
        val parsed = rows.drop(1).associate { line ->
            val columns = line.split('\t')
            require(columns.size == 4) { "Invalid release evidence row: $line" }
            require(columns.none { it.isBlank() }) { "Release evidence row contains a blank field: $line" }
            columns[0] to columns
        }
        require(parsed.size == rows.size - 1) { "Release evidence contains duplicate matrix ids" }
        require(parsed.keys == requiredIds) {
            "Release evidence matrix mismatch; missing=${requiredIds - parsed.keys}, unexpected=${parsed.keys - requiredIds}"
        }
        val dirtyPaths = git(repositoryRoot, "status", "--porcelain")
        require(dirtyPaths.isEmpty()) {
            "Release evidence is only valid for a clean worktree; commit or remove pending changes first"
        }
        val currentSha = git(repositoryRoot, "rev-parse", "HEAD")
        parsed.forEach { (matrixId, columns) ->
            require(columns[1].matches(Regex("[0-9a-f]{40}"))) {
                "$matrixId build_sha must be a full 40-character lowercase Git SHA"
            }
            require(columns[1] == currentSha) { "$matrixId evidence is for ${columns[1]}, expected $currentSha" }
            require(columns[2] == "PASS") { "$matrixId is not PASS: ${columns[2]}" }
            val evidence = columns[3]
            require(evidence.startsWith("https://") || repositoryRoot.resolve(evidence).exists()) {
                "$matrixId evidence must be an existing path or HTTPS artifact URL: $evidence"
            }
        }
    }

    // A failing git command must fail the gate; an empty stdout is not "clean" (K-6). Only stdout is the result: git
    // warnings on stderr must not read as dirty paths or a different SHA; stderr is reported when the command fails.
    private fun git(repositoryRoot: File, vararg args: String): String {
        val output = ByteArrayOutputStream()
        val errors = ByteArrayOutputStream()
        val result = try {
            execOperations.exec {
                commandLine(listOf("git") + args)
                workingDir = repositoryRoot
                standardOutput = output
                errorOutput = errors
                isIgnoreExitValue = true
            }
        } catch (error: Exception) {
            throw GradleException("git ${args.joinToString(" ")} could not be started: ${error.message}", error)
        }
        val stdout = output.toString(Charsets.UTF_8).trim()
        if (result.exitValue != 0) {
            throw GradleException(
                "git ${args.joinToString(" ")} failed with exit code ${result.exitValue}: " +
                    errors.toString(Charsets.UTF_8).trim().ifEmpty { stdout }
            )
        }
        return stdout
    }
}
