package com.edipro.videoeditor.platform

/**
 * Multiplatform expect/actual primitives keeping `shared-core/commonMain` 100% free of JVM/Android imports
 * so iOS (Kotlin/Native) and JVM (Android + Zorin OS Linux + macOS) share identical domain code.
 */
expect fun newEdiId(): String
expect fun currentEpochMs(): Long

fun pad5(index: Int): String = index.coerceAtLeast(0).toString().padStart(5, '0')
