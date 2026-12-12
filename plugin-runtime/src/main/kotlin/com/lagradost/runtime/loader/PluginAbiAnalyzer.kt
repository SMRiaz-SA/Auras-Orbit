package com.lagradost.runtime.loader

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.Handle
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.ClassNode
import java.io.File
import java.util.zip.ZipFile

/**
 * Non-executing, advisory analysis of direct Android and CloudStream binary references.
 * It reads class metadata, never loads or initializes plugin classes. A resolved
 * symbol does not imply that its host implementation has Android semantics.
 */
object PluginAbiAnalyzer {
    enum class Kind { MISSING_CLASS, MISSING_METHOD, MISSING_FIELD, STATIC_MISMATCH, INCOMPLETE_HIERARCHY }
    data class Issue(val kind: Kind, val symbol: String, val caller: String)
    data class Report(val classesScanned: Int, val issues: List<Issue>)

    private fun isHostApi(name: String) =
        name.startsWith("android/") || name.startsWith("androidx/") ||
            name.startsWith("com/lagradost/cloudstream3/")

    fun scan(
        archive: File,
        hostLoader: ClassLoader = PluginAbiAnalyzer::class.java.classLoader,
    ): Report = ZipFile(archive).use { zip ->
        val issues = linkedMapOf<Pair<Kind, String>, Issue>()
        val classes = HashMap<String, ClassNode?>()
        var count = 0
        fun report(kind: Kind, symbol: String, caller: String) {
            issues.putIfAbsent(kind to symbol, Issue(kind, symbol, caller))
        }
        fun readClass(name: String): ClassNode? {
            if (classes.containsKey(name)) return classes[name]
            // Parent-first host resources mirror the ordinary plugin class-loading order.
            val node = (
                hostLoader.getResourceAsStream("$name.class")
                    ?: zip.getEntry("$name.class")?.let(zip::getInputStream)
                )?.use {
                ClassNode().also { node ->
                    ClassReader(it).accept(node, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
                }
            }
            classes[name] = node
            return node
        }
        fun checkType(type: Type, caller: String) {
            when (type.sort) {
                Type.ARRAY -> checkType(type.elementType, caller)
                Type.METHOD -> {
                    type.argumentTypes.forEach { checkType(it, caller) }
                    checkType(type.returnType, caller)
                }
                Type.OBJECT -> if (isHostApi(type.internalName) && readClass(type.internalName) == null) {
                    report(Kind.MISSING_CLASS, type.internalName, caller)
                }
            }
        }
        fun checkName(name: String, caller: String) {
            if (name.startsWith("[")) {
                checkType(Type.getType(name), caller)
            } else {
                checkType(Type.getObjectType(name), caller)
            }
        }
        fun checkMember(owner: String, name: String, descriptor: String, method: Boolean, static: Boolean, caller: String) {
            checkName(owner, caller)
            checkType(Type.getType(descriptor), caller)
            if (!isHostApi(owner) || readClass(owner) == null) return
            var incomplete = false
            val seen = hashSetOf<String>()
            fun find(current: String): Int? {
                if (!seen.add(current)) return null
                val node = readClass(current)
                if (node == null) {
                    incomplete = true
                    return null
                }
                val access = if (method) {
                    node.methods.firstOrNull { it.name == name && it.desc == descriptor }?.access
                } else {
                    node.fields.firstOrNull { it.name == name && it.desc == descriptor }?.access
                }
                if (access != null) return access
                if (method && name == "<init>") return null
                if (method) {
                    node.superName?.let { find(it)?.let { found -> return found } }
                    for (parent in node.interfaces) {
                        find(parent)?.let { return it }
                    }
                } else {
                    for (parent in node.interfaces) {
                        find(parent)?.let { return it }
                    }
                    node.superName?.let { find(it)?.let { found -> return found } }
                }
                return null
            }
            val symbol = "$owner.$name$descriptor"
            val access = find(owner)
            when {
                access == null -> report(
                    if (incomplete) {
                        Kind.INCOMPLETE_HIERARCHY
                    } else if (method) {
                        Kind.MISSING_METHOD
                    } else {
                        Kind.MISSING_FIELD
                    },
                    symbol,
                    caller,
                )
                (access and Opcodes.ACC_STATIC != 0) != static -> report(Kind.STATIC_MISMATCH, symbol, caller)
            }
        }
        fun checkHandle(handle: Handle, caller: String) {
            val field = handle.tag in Opcodes.H_GETFIELD..Opcodes.H_PUTSTATIC
            val static = handle.tag == Opcodes.H_GETSTATIC || handle.tag == Opcodes.H_PUTSTATIC || handle.tag == Opcodes.H_INVOKESTATIC
            checkMember(handle.owner, handle.name, handle.desc, !field, static, caller)
        }
        fun checkConstant(value: Any?, caller: String) {
            when (value) {
                is Type -> checkType(value, caller)
                is Handle -> checkHandle(value, caller)
                is org.objectweb.asm.ConstantDynamic -> {
                    checkType(Type.getType(value.descriptor), caller)
                    checkHandle(value.bootstrapMethod, caller)
                    repeat(value.bootstrapMethodArgumentCount) { checkConstant(value.getBootstrapMethodArgument(it), caller) }
                }
            }
        }

        zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".class") }.forEach { entry ->
            count++
            zip.getInputStream(entry).use { input ->
                ClassReader(input).accept(
                    object : ClassVisitor(Opcodes.ASM9) {
                        private lateinit var current: String
                        override fun visit(version: Int, access: Int, name: String, signature: String?, superName: String?, interfaces: Array<out String>?) {
                            current = name
                            superName?.let { checkName(it, current) }
                            interfaces?.forEach { checkName(it, current) }
                        }
                        override fun visitField(access: Int, name: String, descriptor: String, signature: String?, value: Any?): org.objectweb.asm.FieldVisitor? {
                            checkType(Type.getType(descriptor), "$current.$name")
                            checkConstant(value, "$current.$name")
                            return null
                        }
                        override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor {
                            val caller = "$current.$name$descriptor"
                            checkType(Type.getMethodType(descriptor), caller)
                            exceptions?.forEach { checkName(it, caller) }
                            return object : MethodVisitor(Opcodes.ASM9) {
                                override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                                    checkMember(owner, name, descriptor, true, opcode == Opcodes.INVOKESTATIC, caller)
                                }
                                override fun visitFieldInsn(opcode: Int, owner: String, name: String, descriptor: String) {
                                    checkMember(owner, name, descriptor, false, opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC, caller)
                                }
                                override fun visitTypeInsn(opcode: Int, type: String) = checkName(type, caller)
                                override fun visitMultiANewArrayInsn(descriptor: String, dimensions: Int) = checkType(Type.getType(descriptor), caller)
                                override fun visitLdcInsn(value: Any?) = checkConstant(value, caller)
                                override fun visitInvokeDynamicInsn(name: String, descriptor: String, bootstrapMethodHandle: Handle, vararg bootstrapMethodArguments: Any) {
                                    checkType(Type.getMethodType(descriptor), caller)
                                    checkHandle(bootstrapMethodHandle, caller)
                                    bootstrapMethodArguments.forEach { checkConstant(it, caller) }
                                }
                                override fun visitTryCatchBlock(start: org.objectweb.asm.Label, end: org.objectweb.asm.Label, handler: org.objectweb.asm.Label, type: String?) {
                                    type?.let { checkName(it, caller) }
                                }
                            }
                        }
                    },
                    ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
                )
            }
        }
        Report(count, issues.values.sortedWith(compareBy({ it.kind.name }, { it.symbol })))
    }
}
