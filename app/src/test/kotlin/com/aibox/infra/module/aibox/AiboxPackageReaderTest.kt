package com.aibox.infra.module.aibox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AiboxPackageReaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val reader = AiboxPackageReader()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    private fun makePackage(
        manifest: String,
        files: Map<String, ByteArray> = emptyMap(),
        extra: Map<String, ByteArray> = emptyMap()
    ): File {
        val file = tmp.newFile("test.aibox")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write(manifest.toByteArray())
            zip.closeEntry()
            (files + extra).forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun `valid model bundle inspects and extracts`() {
        val payload = "model".toByteArray()
        val hash = sha256(payload)
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.sd.model",
          "type": "model-bundle",
          "version": "1.0.0",
          "payload": [
            {"role": "diffusion", "path": "payload/model.gguf", "sha256": "$hash"}
          ]
        }
        """.trimIndent()
        val pkg = makePackage(manifest, mapOf("payload/model.gguf" to payload))

        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Ok)
        val inspected = (result as AiboxResult.Ok).value
        assertEquals("com.example.sd.model", inspected.manifest.id)
        assertEquals(AiboxPackageType.MODEL_BUNDLE, inspected.manifest.type)
        assertTrue(!inspected.signaturePresent)

        val dest = tmp.newFolder("out")
        val extracted = reader.extract(pkg, dest)
        assertTrue(extracted is AiboxResult.Ok)
        val root = (extracted as AiboxResult.Ok).value.rootDir
        assertEquals("model", File(root, "payload/model.gguf").readText())
    }

    @Test
    fun `zip slip path rejected`() {
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.evil",
          "type": "model-bundle",
          "version": "1.0.0"
        }
        """.trimIndent()
        val pkg = makePackage(manifest, extra = mapOf("../evil.so" to "x".toByteArray()))
        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Err)
        assertEquals(AiboxErrorCode.UNSAFE_PATH, (result as AiboxResult.Err).code)
    }

    @Test
    fun `checksum mismatch rejected`() {
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.bad",
          "type": "model-bundle",
          "version": "1.0.0",
          "payload": [
            {"role": "model", "path": "payload/model.gguf", "sha256": "${"0".repeat(64)}"}
          ]
        }
        """.trimIndent()
        val pkg = makePackage(manifest, mapOf("payload/model.gguf" to "model".toByteArray()))
        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Err)
        assertEquals(AiboxErrorCode.CHECKSUM_MISMATCH, (result as AiboxResult.Err).code)
    }

    @Test
    fun `native payload requires signature`() {
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.native",
          "type": "native-payload",
          "version": "1.0.0"
        }
        """.trimIndent()
        val pkg = makePackage(manifest)
        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Err)
        assertEquals(AiboxErrorCode.SIGNATURE_REQUIRED, (result as AiboxResult.Err).code)
    }

    @Test
    fun `external assets and qnn runtime parse`() {
        val tokenizer = "{}".toByteArray()
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.qwen35vl.qnn",
          "type": "model-bundle",
          "version": "1.0.0",
          "runtime": {
            "backend": "qairt",
            "qnn_version": "2.51",
            "htp_arch": "v75",
            "soc": "SM8650",
            "graphs": {
              "prefill": "payload/prefill.bin",
              "decode": "payload/decode.bin"
            }
          },
          "assets": [
            {
              "role": "qnn_context_prefill",
              "kind": "external",
              "asset_id": "qwen35vl-prefill-v75",
              "sha256": "${"a".repeat(64)}"
            },
            {
              "role": "tokenizer",
              "kind": "embedded",
              "path": "payload/tokenizer.json",
              "sha256": "${sha256(tokenizer)}"
            }
          ]
        }
        """.trimIndent()
        val pkg = makePackage(manifest, mapOf("payload/tokenizer.json" to tokenizer))
        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Ok)
        val inspected = (result as AiboxResult.Ok).value
        assertEquals("qairt", inspected.manifest.runtime?.backend)
        assertEquals("v75", inspected.manifest.runtime?.htpArch)
        assertEquals(2, inspected.manifest.assets.size)
    }

    @Test
    fun `external asset without sha rejected`() {
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.badasset",
          "type": "model-bundle",
          "version": "1.0.0",
          "assets": [
            {"role": "model", "kind": "external", "asset_id": "x"}
          ]
        }
        """.trimIndent()
        val pkg = makePackage(manifest)
        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Err)
        assertEquals(AiboxErrorCode.MANIFEST_INVALID, (result as AiboxResult.Err).code)
    }

    @Test
    fun `missing payload file rejected`() {
        val manifest = """
        {
          "schema_version": 1,
          "id": "com.example.missing",
          "type": "model-bundle",
          "version": "1.0.0",
          "payload": [
            {"role": "model", "path": "payload/model.gguf", "sha256": "${"0".repeat(64)}"}
          ]
        }
        """.trimIndent()
        val pkg = makePackage(manifest)
        val result = reader.inspect(pkg)
        assertTrue(result is AiboxResult.Err)
        assertEquals(AiboxErrorCode.PAYLOAD_MISSING, (result as AiboxResult.Err).code)
    }
}
