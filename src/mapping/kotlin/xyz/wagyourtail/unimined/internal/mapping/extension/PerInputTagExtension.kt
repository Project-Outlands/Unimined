package xyz.wagyourtail.unimined.internal.mapping.extension

import net.fabricmc.tinyremapper.ClassInstance
import net.fabricmc.tinyremapper.InputTag
import net.fabricmc.tinyremapper.TinyRemapper
import net.fabricmc.tinyremapper.api.TrClass
import net.fabricmc.tinyremapper.api.TrEnvironment
import org.objectweb.asm.ClassVisitor
import xyz.wagyourtail.unimined.util.defaultedMapOf
import java.nio.file.FileSystem
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

abstract class PerInputTagExtension<T : PerInputTagExtension.InputTagExtension> : TinyRemapper.Extension {
    object SKIP

    companion object {
        fun getInputTag(cls: TrClass): List<InputTag?> {
            if (cls !is ClassInstance) return listOf(null)
            // InputTag[] getInputTags()
            ClassInstance::class.java.getDeclaredMethod("getInputTags").apply {
                isAccessible = true
                val arr = (invoke(cls) as Array<InputTag?>?) ?: return listOf(null)
                return arr.toList()
            }
        }
    }

    private val inputTagExtensions: MutableMap<Any?, InputTagExtension> = defaultedMapOf(ConcurrentHashMap()) {
        if (it == SKIP) object : InputTagExtension {
            override val inputTag: InputTag? = null
        }
        else register(it as InputTag)
    }

    protected abstract fun register(tag: InputTag): T

    private val analyzeVisitorProvider = object : TinyRemapper.AnalyzeVisitorProvider {
        @Suppress("DEPRECATION")
        override fun insertAnalyzeVisitor(
            mrjVersion: Int,
            className: String,
            next: ClassVisitor,
        ): ClassVisitor {
            // Compatibility with TinyRemapper versions that do not supply input tags.
            return inputTagExtensions.values.toList().reduce(next) { acc ->
                analyzeVisitor(mrjVersion, className, acc)
            }
        }

        override fun insertAnalyzeVisitor(
            isInput: Boolean,
            mrjVersion: Int,
            className: String,
            next: ClassVisitor,
            inputTags: Array<out InputTag>?,
        ): ClassVisitor = analyzeVisitor(
            if (isInput) inputTags else null,
            mrjVersion,
            className,
            next,
        )
    }

    override fun attach(builder: TinyRemapper.Builder) {
        builder.extraAnalyzeVisitor(analyzeVisitorProvider)
        builder.extraStateProcessor(::stateProcessor)
        builder.extraPreApplyVisitor(::preApplyVisitor)
        builder.extraPostApplyVisitor(::postApplyVisitor)
    }

    fun readInput(remapper: TinyRemapper, tag: InputTag?, vararg input: Path): CompletableFuture<*> {
        return inputTagExtensions[tag]!!.readInput(remapper, *input)
    }

    fun readClassPath(remapper: TinyRemapper, vararg classpath: Path): CompletableFuture<*> {
        return remapper.readClassPathAsync(*classpath)
//        return CompletableFuture.completedFuture(null)
    }

    fun <T, U> Iterable<T>.reduce(identity: U, reducer: T.(U) -> U): U {
        var acc = identity
        val iter = iterator()
        while (iter.hasNext()) {
            acc = iter.next().reducer(acc)
        }
        return acc
    }

    private fun analyzeVisitor(
        inputTags: Array<out InputTag>?,
        mrjVersion: Int,
        className: String,
        next: ClassVisitor,
    ): ClassVisitor {
        // TinyRemapper already tells us which input owns this class. Applying every registered
        // extension here creates a class x tag cross-product; with hundreds of mod inputs that
        // retains millions of Mixin visitors and exhausts the Gradle heap before remapping starts.
        val tags = inputTags?.toList() ?: listOf(null)
        return tags.reduce(next) { acc ->
            inputTagExtensions[this ?: SKIP]!!.analyzeVisitor(mrjVersion, className, acc)
        }
    }

    private fun stateProcessor(environment: TrEnvironment) {
        for (extension in inputTagExtensions.values) {
            extension.stateProcessor(environment)
        }
    }

    private fun preApplyVisitor(cls: TrClass, next: ClassVisitor): ClassVisitor {
        val tags = getInputTag(cls)
        return tags.reduce(next) { ni -> inputTagExtensions[this ?: SKIP]!!.preApplyVisitor(cls, ni) }
    }

    private fun postApplyVisitor(cls: TrClass, next: ClassVisitor): ClassVisitor {
        val tags = getInputTag(cls)
        return tags.reduce(next) { ni -> inputTagExtensions[this ?: SKIP]!!.postApplyVisitor(cls, ni) }
    }

    fun insertExtra(tag: InputTag, fs: FileSystem) {
        inputTagExtensions[tag]!!.insertExtra(fs)
    }

    interface InputTagExtension {

        val inputTag: InputTag?

        fun readInput(remapper: TinyRemapper, vararg input: Path): CompletableFuture<*> {
            return remapper.readInputsAsync(inputTag, *input)
        }

        fun analyzeVisitor(mrjVersion: Int, className: String, next: ClassVisitor): ClassVisitor { return next; }
        fun stateProcessor(environment: TrEnvironment) {}
        fun preApplyVisitor(cls: TrClass, next: ClassVisitor): ClassVisitor { return next; }
        fun postApplyVisitor(cls: TrClass, next: ClassVisitor): ClassVisitor { return next; }

        fun insertExtra(fs: FileSystem) {}

    }

}
