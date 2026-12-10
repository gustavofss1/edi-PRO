package com.edipro.videoeditor.ai

import java.io.File

fun WhisperBpeTokenizer.Companion.fromVocabFile(file: File): WhisperBpeTokenizer =
    fromVocabJson(file.readText(Charsets.UTF_8))
