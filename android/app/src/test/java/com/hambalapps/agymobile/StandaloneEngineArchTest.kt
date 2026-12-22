package com.hambalapps.agymobile

import com.hambalapps.agymobile.data.engine.AgyBinaryMode
import com.hambalapps.agymobile.data.engine.buildAgyWrapperScript
import com.hambalapps.agymobile.data.engine.buildGlibcBashEnvScript
import com.hambalapps.agymobile.data.engine.buildGlibcShellWrapperScript
import com.hambalapps.agymobile.data.engine.detectArchForAbis
import com.hambalapps.agymobile.data.engine.detectBinaryMode
import com.hambalapps.agymobile.data.engine.extractGlibcLibsFromTarStream
import com.hambalapps.agymobile.data.engine.readElfInterpreter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZInputStream
import org.tukaani.xz.XZOutputStream

class StandaloneEngineArchTest {

    @Test
    fun detectArchForAbis_selectsLinuxAmd64GlibcForX86_64AndAndroidArm64Otherwise() {
        val x86Only = detectArchForAbis(listOf("x86_64"))
        assertEquals("x86_64", x86Only.abi)
        assertEquals("linux_amd64", x86Only.agyManifest)
        assertEquals("x86_64", x86Only.termuxBootstrapArch)
        assertFalse(x86Only.isStaticBinary)
        assertTrue(x86Only.requiresGlibc)

        val dualAbi = detectArchForAbis(listOf("arm64-v8a", "x86_64"))
        assertEquals("x86_64", dualAbi.abi)
        assertEquals("linux_amd64", dualAbi.agyManifest)
        assertTrue(dualAbi.requiresGlibc)

        val arm64 = detectArchForAbis(listOf("arm64-v8a"))
        assertEquals("arm64-v8a", arm64.abi)
        assertEquals("android_arm64", arm64.agyManifest)
        assertEquals("aarch64", arm64.termuxBootstrapArch)
        assertFalse(arm64.isStaticBinary)
        assertFalse(arm64.requiresGlibc)
    }

    @Test
    fun readElfInterpreterAndDetectBinaryMode_classifiesGlibcBionicStaticAndNonElf() {
        val tmpDir = Files.createTempDirectory("agy-elf-test").toFile()
        try {
            val x86Arch = detectArchForAbis(listOf("x86_64"))
            val armArch = detectArchForAbis(listOf("arm64-v8a"))

            val glibcBin = File(tmpDir, "agy-glibc")
            writeSyntheticElf64(glibcBin, "/lib64/ld-linux-x86-64.so.2")
            assertEquals("/lib64/ld-linux-x86-64.so.2", readElfInterpreter(glibcBin))
            assertEquals(AgyBinaryMode.GLIBC, detectBinaryMode(glibcBin, x86Arch))

            val bionicBin = File(tmpDir, "agy-bionic")
            writeSyntheticElf64(bionicBin, "/system/bin/linker64")
            assertEquals("/system/bin/linker64", readElfInterpreter(bionicBin))
            assertEquals(AgyBinaryMode.BIONIC, detectBinaryMode(bionicBin, armArch))

            // Old static musl binaries on x86_64 must keep running directly until updated.
            val staticBin = File(tmpDir, "agy-static")
            writeSyntheticElf64(staticBin, interpreter = null)
            assertNull(readElfInterpreter(staticBin))
            assertEquals(AgyBinaryMode.STATIC, detectBinaryMode(staticBin, x86Arch))

            val textFile = File(tmpDir, "not-elf.txt")
            textFile.writeText("/* GNU ld script */\nGROUP ( /lib/libc.so.6 )\n")
            assertNull(readElfInterpreter(textFile))

            val missingFile = File(tmpDir, "missing")
            assertEquals(AgyBinaryMode.GLIBC, detectBinaryMode(missingFile, x86Arch))
            assertEquals(AgyBinaryMode.BIONIC, detectBinaryMode(missingFile, armArch))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun extractGlibcLibsFromTarStream_filtersElfAndSafeSymlinksOverXz() {
        val tmpDir = Files.createTempDirectory("agy-glibc-tar-test").toFile()
        try {
            val elfLibc = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0, 99)
            val elfLinker = byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 2, 1, 1, 0, 42)
            val ldScript = "/* GNU ld script */\nOUTPUT_FORMAT(elf64-x86-64)\n".toByteArray(Charsets.UTF_8)

            val tarXzBytes = ByteArrayOutputStream().use { baos ->
                XZOutputStream(baos, LZMA2Options(LZMA2Options.PRESET_MIN)).use { xzos ->
                    val prefix = "./data/data/com.termux/files/usr/glibc/lib"
                    writeTarEntry(xzos, "$prefix/libc.so.6", '0', elfLibc)
                    writeTarEntry(xzos, "$prefix/ld-linux-x86-64.so.2", '0', elfLinker)
                    writeTarEntry(xzos, "$prefix/libc.so", '0', ldScript)
                    writeTarEntry(xzos, "$prefix/libc.a", '0', elfLibc)
                    writeTarEntry(xzos, "$prefix/gconv/BIG5.so", '0', elfLibc)
                    writeTarEntry(xzos, "$prefix/ld.so", '2', ByteArray(0), linkName = "ld-linux-x86-64.so.2")
                    writeTarEntry(xzos, "$prefix/evil.so", '2', ByteArray(0), linkName = "../evil.so")
                    writeTarEntry(xzos, "$prefix/abs.so", '2', ByteArray(0), linkName = "/tmp/abs.so")
                    // Two 512-byte EOF blocks
                    xzos.write(ByteArray(1024))
                }
                baos.toByteArray()
            }

            val destDir = File(tmpDir, "lib")
            val recordedSymlinks = mutableListOf<Pair<String, String>>()
            XZInputStream(ByteArrayInputStream(tarXzBytes)).use { xzIn ->
                extractGlibcLibsFromTarStream(xzIn, destDir) { target, link ->
                    recordedSymlinks.add(link.name to target)
                }
            }

            assertArrayEquals(elfLibc, File(destDir, "libc.so.6").readBytes())
            assertArrayEquals(elfLinker, File(destDir, "ld-linux-x86-64.so.2").readBytes())
            assertFalse("GNU ld text script should be skipped", File(destDir, "libc.so").exists())
            assertFalse("Static archive should be skipped", File(destDir, "libc.a").exists())
            assertFalse("Subdirectory .so should be skipped", File(destDir, "gconv/BIG5.so").exists())
            assertEquals(listOf("ld.so" to "ld-linux-x86-64.so.2"), recordedSymlinks)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun wrapperScripts_isolateBionicPreloadAndRestoreForChildShells() {
        val glibcWrapper = buildAgyWrapperScript(
            mode = AgyBinaryMode.GLIBC,
            agyRealPath = "/data/files/usr/libexec/agy.bin",
            glibcLinkerPath = "/data/files/usr/glibc/lib/ld-linux-x86-64.so.2",
            glibcLibPath = "/data/files/usr/glibc/lib",
            shellWrapperPath = "/data/files/usr/libexec/agy-sh/sh",
            bashEnvPath = "/data/files/usr/libexec/agy-sh/bash_env.sh",
            hasSystemLinker = true
        )
        assertTrue(glibcWrapper.contains("export AGY_BIONIC_LD_PRELOAD=\"\$LD_PRELOAD\""))
        assertTrue(glibcWrapper.contains("unset LD_PRELOAD"))
        assertTrue(glibcWrapper.contains("export SHELL=\"/data/files/usr/libexec/agy-sh/sh\""))
        assertTrue(glibcWrapper.contains("export BASH_ENV=\"/data/files/usr/libexec/agy-sh/bash_env.sh\""))
        assertTrue(glibcWrapper.contains("--inhibit-cache"))
        assertTrue(glibcWrapper.contains("--library-path \"/data/files/usr/glibc/lib\""))
        assertTrue(glibcWrapper.contains("--argv0 agy \"/data/files/usr/libexec/agy.bin\" \"\$@\""))

        val bionicWrapper = buildAgyWrapperScript(
            mode = AgyBinaryMode.BIONIC,
            agyRealPath = "/data/files/usr/libexec/agy.bin",
            glibcLinkerPath = "/data/files/usr/glibc/lib/ld-linux-x86-64.so.2",
            glibcLibPath = "/data/files/usr/glibc/lib",
            shellWrapperPath = "/data/files/usr/libexec/agy-sh/sh",
            bashEnvPath = "/data/files/usr/libexec/agy-sh/bash_env.sh",
            hasSystemLinker = true
        )
        assertEquals("#!/system/bin/sh\nexec /system/bin/linker64 \"/data/files/usr/libexec/agy.bin\" \"\$@\"\n", bionicWrapper)

        val bionicDirect = buildAgyWrapperScript(
            mode = AgyBinaryMode.BIONIC,
            agyRealPath = "/data/files/usr/libexec/agy.bin",
            glibcLinkerPath = "/unused",
            glibcLibPath = "/unused",
            shellWrapperPath = "/unused",
            bashEnvPath = "/unused",
            hasSystemLinker = false
        )
        assertEquals("#!/system/bin/sh\nexec \"/data/files/usr/libexec/agy.bin\" \"\$@\"\n", bionicDirect)

        val staticWrapper = buildAgyWrapperScript(
            mode = AgyBinaryMode.STATIC,
            agyRealPath = "/data/files/usr/libexec/agy.bin",
            glibcLinkerPath = "/unused",
            glibcLibPath = "/unused",
            shellWrapperPath = "/unused",
            bashEnvPath = "/unused",
            hasSystemLinker = true
        )
        assertEquals("#!/system/bin/sh\nexec \"/data/files/usr/libexec/agy.bin\" \"\$@\"\n", staticWrapper)

        val shellWrapper = buildGlibcShellWrapperScript()
        assertTrue(shellWrapper.contains("export LD_PRELOAD=\"\$AGY_BIONIC_LD_PRELOAD\""))
        assertTrue(shellWrapper.contains("exec /system/bin/sh \"\$@\""))

        val bashEnv = buildGlibcBashEnvScript()
        assertTrue(bashEnv.contains("export LD_PRELOAD=\"\$AGY_BIONIC_LD_PRELOAD\""))
        assertFalse(bashEnv.contains("exec /system/bin/sh"))
    }

    private fun writeSyntheticElf64(file: File, interpreter: String?) {
        val ehdrSize = 64
        val phdrSize = 56
        val interpBytes = interpreter?.let { (it + "\u0000").toByteArray(Charsets.UTF_8) } ?: ByteArray(0)
        val total = ByteArray(ehdrSize + phdrSize + interpBytes.size)
        val buf = ByteBuffer.wrap(total).order(ByteOrder.LITTLE_ENDIAN)

        // ELF64 little-endian header
        total[0] = 0x7F
        total[1] = 'E'.code.toByte()
        total[2] = 'L'.code.toByte()
        total[3] = 'F'.code.toByte()
        total[4] = 2 // ELFCLASS64
        total[5] = 1 // ELFDATA2LSB
        total[6] = 1 // EV_CURRENT
        buf.putLong(32, ehdrSize.toLong()) // e_phoff
        buf.putShort(52, ehdrSize.toShort()) // e_ehsize
        buf.putShort(54, phdrSize.toShort()) // e_phentsize
        buf.putShort(56, 1) // e_phnum

        // Program header
        if (interpreter != null) {
            buf.putInt(ehdrSize + 0, 3) // PT_INTERP
            buf.putLong(ehdrSize + 8, (ehdrSize + phdrSize).toLong()) // p_offset
            buf.putLong(ehdrSize + 32, interpBytes.size.toLong()) // p_filesz
            System.arraycopy(interpBytes, 0, total, ehdrSize + phdrSize, interpBytes.size)
        } else {
            buf.putInt(ehdrSize + 0, 1) // PT_LOAD
        }
        file.writeBytes(total)
    }

    private fun writeTarEntry(
        out: OutputStream,
        name: String,
        typeFlag: Char,
        data: ByteArray,
        linkName: String = ""
    ) {
        val header = ByteArray(512)
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size <= 100) { "Entry name exceeds 100 bytes: $name" }
        System.arraycopy(nameBytes, 0, header, 0, nameBytes.size)

        val sizeOctal = data.size.toString(8).padStart(11, '0') + "\u0000"
        System.arraycopy(sizeOctal.toByteArray(Charsets.US_ASCII), 0, header, 124, 12)

        header[156] = typeFlag.code.toByte()

        if (linkName.isNotEmpty()) {
            val linkBytes = linkName.toByteArray(Charsets.UTF_8)
            System.arraycopy(linkBytes, 0, header, 157, minOf(linkBytes.size, 100))
        }

        System.arraycopy("ustar\u0000".toByteArray(Charsets.US_ASCII), 0, header, 257, 6)
        System.arraycopy("00".toByteArray(Charsets.US_ASCII), 0, header, 263, 2)

        out.write(header)
        if (data.isNotEmpty()) {
            out.write(data)
            val pad = (512 - (data.size % 512)) % 512
            if (pad > 0) out.write(ByteArray(pad))
        }
    }
}
