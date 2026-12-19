package xyz.wagyourtail.unimined.internal.mapping.extension

import net.fabricmc.tinyremapper.IMappingProvider
import net.fabricmc.tinyremapper.InputTag
import net.fabricmc.tinyremapper.TinyRemapper
import net.fabricmc.tinyremapper.api.TrLogger
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals

class PerInputTagExtensionTest {

    @TempDir
    lateinit var dir: Path

    @Test
    fun `analyze visitors only see classes owned by their input tag`() {
        val first = classFile("first", "example/First")
        val second = classFile("second", "example/Second")

        withRemapper { extension, remapper ->
            val firstTag = remapper.createInputTag()
            extension.readInput(remapper, firstTag, first).join()

            val secondTag = remapper.createInputTag()
            extension.readInput(remapper, secondTag, second).join()

            assertEquals(listOf("example/First"), extension.targets[0].analyzed)
            assertEquals(listOf("example/Second"), extension.targets[1].analyzed)
        }
    }

    @Test
    fun `many input tags do not cross analyze classes`() {
        withRemapper { extension, remapper ->
            repeat(100) { index ->
                val tag = remapper.createInputTag()
                val input = classFile("input$index", "example/Input$index")
                extension.readInput(remapper, tag, input).join()
            }

            assertEquals(100, extension.targets.size)
            extension.targets.forEachIndexed { index, target ->
                assertEquals(listOf("example/Input$index"), target.analyzed)
            }
        }
    }

    @Test
    fun `classpath classes are not sent to input tag extensions`() {
        val input = classFile("input", "example/Input")
        val classpath = classFile("classpath", "example/Classpath")

        withRemapper { extension, remapper ->
            val tag = remapper.createInputTag()
            extension.readInput(remapper, tag, input).join()
            extension.readClassPath(remapper, classpath).join()

            assertEquals(listOf("example/Input"), extension.targets.single().analyzed)
        }
    }

    @Test
    fun `a duplicate class is analyzed once for each owning tag`() {
        val duplicate = classFile("duplicate", "example/Duplicate")

        withRemapper { extension, remapper ->
            val firstTag = remapper.createInputTag()
            extension.readInput(remapper, firstTag, duplicate).join()

            val secondTag = remapper.createInputTag()
            extension.readInput(remapper, secondTag, duplicate).join()

            assertEquals(listOf("example/Duplicate"), extension.targets[0].analyzed)
            assertEquals(listOf("example/Duplicate"), extension.targets[1].analyzed)
        }
    }

    private fun withRemapper(action: (RecordingExtension, TinyRemapper) -> Unit) {
        val extension = RecordingExtension()
        val builder = TinyRemapper.newRemapper(SILENT_LOGGER)
            .withMappings(IMappingProvider { })
            .threads(1)
        extension.attach(builder)
        val remapper = builder.build()
        try {
            action(extension, remapper)
        } finally {
            remapper.finish()
        }
    }

    private fun classFile(fileName: String, className: String): Path {
        val writer = ClassWriter(0)
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, className, null, "java/lang/Object", null)
        writer.visitEnd()
        return dir.resolve("$fileName.class").also { Files.write(it, writer.toByteArray()) }
    }

    private class RecordingExtension : PerInputTagExtension<RecordingTarget>() {
        val targets = mutableListOf<RecordingTarget>()

        override fun register(tag: InputTag): RecordingTarget =
            RecordingTarget(tag).also { targets += it }
    }

    private class RecordingTarget(override val inputTag: InputTag) : PerInputTagExtension.InputTagExtension {
        val analyzed = mutableListOf<String>()

        override fun analyzeVisitor(
            mrjVersion: Int,
            className: String,
            next: ClassVisitor,
        ): ClassVisitor {
            analyzed += className
            return next
        }
    }

    private companion object {
        val SILENT_LOGGER = object : TrLogger {
            override fun log(level: TrLogger.Level, message: String) = Unit
        }
    }
}
