package com.edipro.videoeditor.platform

import java.util.UUID

actual fun newEdiId(): String = UUID.randomUUID().toString()
actual fun currentEpochMs(): Long = System.currentTimeMillis()
