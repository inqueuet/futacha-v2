package com.valoser.futacha.shared.util

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/**
 * The calls of [Os] the app's file system makes, done on the host's own files. Robolectric's do nothing and answer as if
 * they had worked, so a test of a rename or a link over them tried nothing.
 */
@Implements(Os::class)
internal class OsOnTheHost {
    companion object {
        @JvmStatic @Implementation
        fun rename(oldPath: String, newPath: String): Unit = told("rename") {
            val _ = Files.move(Paths.get(oldPath), Paths.get(newPath), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }

        @JvmStatic @Implementation
        fun link(oldPath: String, newPath: String): Unit = told("link") {
            val _ = Files.createLink(Paths.get(newPath), Paths.get(oldPath))
        }

        @JvmStatic @Implementation
        fun remove(path: String): Unit = told("remove") { Files.delete(Paths.get(path)) }

        @JvmStatic @Implementation
        fun stat(path: String): StructStat = told("stat") {
            val of = Files.readAttributes(Paths.get(path), "unix:dev,ino,mode,nlink,uid,gid,size", *emptyArray<LinkOption>())
            fun number(name: String) = (of.getValue(name) as Number).toLong()
            StructStat(number("dev"), number("ino"), number("mode").toInt(), number("nlink"), number("uid").toInt(),
                number("gid").toInt(), 0L, number("size"), 0L, 0L, 0L, 4096L, 0L)
        }

        private fun <T> told(call: String, make: () -> T): T = try {
            make()
        } catch (taken: FileAlreadyExistsException) {
            throw ErrnoException(call, OsConstants.EEXIST, taken)
        } catch (missing: NoSuchFileException) {
            throw ErrnoException(call, OsConstants.ENOENT, missing)
        } catch (other: java.io.IOException) {
            throw ErrnoException(call, OsConstants.EIO, other)
        }
    }
}
