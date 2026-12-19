package quality

import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations

/**
 * The commit a release bundle is built from, and whether the files that go into it were all committed, written into the
 * bundle's own metadata (`BUNDLE-METADATA/com.valoser.futacha.build/build-source.txt`, which no device receives).
 * tools/dev/release-record.sh records a bundle only when this says the commit it is told and a clean tree: the version
 * number alone did not tell two builds of the same version apart, nor a build with a changed root build file.
 */
abstract class StampBuildSourceTask : DefaultTask() {
    /** The full commit, or "unknown" where git could not say (a source snapshot without its history). */
    @get:Input
    abstract val commit: Property<String>

    /** "true" when no file outside docs/ differs from the commit (untracked ones too: a new source file is built). */
    @get:Input
    abstract val clean: Property<String>

    @get:OutputFile
    abstract val outputFile: RegularFileProperty

    @TaskAction
    fun write() {
        outputFile.get().asFile.writeText("commit=${commit.get()}\nclean=${clean.get()}\n")
    }

    companion object {
        const val METADATA_DIRECTORY = "com.valoser.futacha.build"
    }
}

/** What a git command prints, trimmed; "unknown" when it cannot run or fails (never a guess). */
abstract class GitOutputSource : ValueSource<String, GitOutputSource.Parameters> {
    interface Parameters : ValueSourceParameters {
        val directory: Property<String>
        val arguments: ListProperty<String>
    }

    @get:Inject
    abstract val execOperations: ExecOperations

    @Suppress("TooGenericExceptionCaught") // git missing or failing is "unknown", which the release record refuses.
    override fun obtain(): String {
        val output = ByteArrayOutputStream()
        return try {
            val result = execOperations.exec {
                commandLine(listOf("git") + parameters.arguments.get())
                workingDir(parameters.directory.get())
                standardOutput = output
                errorOutput = ByteArrayOutputStream()
                isIgnoreExitValue = true
            }
            if (result.exitValue == 0) output.toString(Charsets.UTF_8).trim() else UNKNOWN
        } catch (_: Exception) {
            UNKNOWN
        }
    }

    companion object {
        const val UNKNOWN = "unknown"
    }
}
