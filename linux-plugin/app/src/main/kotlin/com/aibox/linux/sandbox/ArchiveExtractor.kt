package com.aibox.linux.sandbox

import org.apache.commons.compress.archivers.ar.ArArchiveEntry
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * 解包器：deb（ar + data.tar.xz）与 Debian rootfs（tar.xz）。
 *
 * commons-compress 1.21 纯 Java 实现，arm64 无原生依赖；Android 自带 toybox tar
 * 对 xz/ar 支持不齐，所以统一走这里。
 */
object ArchiveExtractor {

    /**
     * 解 Termux .deb：将 `data/data/com.termux/files/usr/` 前缀剥离，
     * 其中 `bin/` `libexec/` 映射到 [dest]/bin，`lib/` 映射到 [dest]/lib。
     */
    fun extractDeb(deb: File, dest: File) {
        dest.mkdirs()
        ArArchiveInputStream(deb.inputStream()).use { ar ->
            var entry: ArArchiveEntry?
            while (ar.nextArEntry.also { entry = it } != null) {
                val name = entry!!.name.trimEnd('/')
                if (!name.startsWith("data.tar")) continue
                XZCompressorInputStream(ar).use { xz ->
                    extractTar(xz, dest) { path ->
                        val stripped = path
                            .removePrefix("./")
                            .removePrefix("data/data/com.termux/files/usr/")
                        when {
                            stripped.startsWith("lib/") -> "lib/" + stripped.removePrefix("lib/")
                            stripped.startsWith("bin/") ||
                                stripped.startsWith("libexec/") -> stripped
                            else -> null // 忽略 man/doc
                        }
                    }
                }
                return
            }
        }
        throw IllegalStateException("deb 中未找到 data.tar: ${deb.name}")
    }

    /** 解 Debian rootfs.tar.xz 到 [dest]，保持可执行文件权限与符号链接。 */
    fun extractRootfs(tarXz: File, dest: File) {
        dest.mkdirs()
        XZCompressorInputStream(tarXz.inputStream()).use { xz ->
            extractTar(xz, dest) { it.removePrefix("./") }
        }
    }

    private fun extractTar(
        input: InputStream,
        dest: File,
        mapPath: (String) -> String?
    ) {
        val root = dest.canonicalFile
        TarArchiveInputStream(input).use { tar ->
            var entry: TarArchiveEntry?
            while (tar.nextTarEntry.also { entry = it } != null) {
                val e = entry ?: continue
                val mapped = mapPath(e.name) ?: continue
                if (mapped.isBlank() || mapped == ".") continue
                val target = File(root, mapped)
                // 防 tar 路径穿越
                if (!target.canonicalFile.path.startsWith(root.path + File.separator) &&
                    target.canonicalFile != root
                ) continue

                when {
                    e.isDirectory -> target.mkdirs()
                    e.isSymbolicLink -> {
                        target.parentFile?.mkdirs()
                        if (target.exists() || java.nio.file.Files.isSymbolicLink(target.toPath())) target.delete()
                        runCatching { java.nio.file.Files.createSymbolicLink(
                            target.toPath(), java.nio.file.Paths.get(e.linkName)
                        ) }
                    }
                    // 硬链接（tar 常见去重）：尝试硬链接，失败则忽略（不致命）
                    e.isLink -> {
                        target.parentFile?.mkdirs()
                        val linkTarget = File(root, mapPath(e.linkName) ?: e.linkName.removePrefix("./"))
                        runCatching {
                            if (target.exists()) target.delete()
                            java.nio.file.Files.createLink(target.toPath(), linkTarget.toPath())
                        }
                    }
                    e.isFile -> {
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { out -> tar.copyTo(out) }
                        // 0755 / 0711 等可执行位
                        val executable = (e.mode and 0b001_001_001) != 0
                        if (executable) target.setExecutable(true, false)
                        target.setReadable(true, false)
                        target.setWritable(true, false)
                    }
                }
            }
        }
    }
}
