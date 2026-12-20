package com.jingshibang.crawler.util

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

fun ensureParentDir(file: File) {
    val parent = file.parentFile
    if (parent != null && !parent.exists()) {
        parent.mkdirs()
    }
}

fun atomicWriteBytes(target: File, bytes: ByteArray) {
    ensureParentDir(target)
    val tmp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
    try {
        tmp.writeBytes(bytes)
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: IOException) {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    } finally {
        if (tmp.exists()) {
            tmp.delete()
        }
    }
}

fun atomicWriteText(target: File, text: String) {
    atomicWriteBytes(target, text.toByteArray(Charsets.UTF_8))
}
