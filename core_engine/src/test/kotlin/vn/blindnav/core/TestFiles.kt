package vn.blindnav.core

import java.io.File

/** Tìm file trong repo (đi ngược lên từ thư mục chạy test) để test đọc đúng file thật của nhóm. */
object TestFiles {
    fun repoFile(relative: String): File? {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, relative)
            if (f.isFile) return f
            dir = dir.parentFile
        }
        return null
    }

    fun read(relative: String): String =
        repoFile(relative)?.readText(Charsets.UTF_8) ?: error("Không tìm thấy $relative trong repo")

    val registry: ClassRegistry by lazy { ClassRegistry.fromYaml(read("ai_pipeline/classes.yaml")) }
}
